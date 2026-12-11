#if os(iOS)
import NavigatorKit
import SwiftUI

/// What the screen under Ask Navigator shows. "Play this" and "who is in
/// it?" mean this title.
struct AskContext: Equatable {
    /// The provider's title, for facts.
    var title: CatalogTitle?
    /// The library item, for playback. Nil when the title is not in the
    /// library or nobody is signed in.
    var libraryItem: MediaItem?

    static let none = AskContext()

    var name: String? { title?.name ?? libraryItem?.name }

    /// "Severance (2022 show)", for the model's instructions.
    var label: String? {
        if let title { return AskTitleFacts.choiceLabel(title) }
        guard let item = libraryItem else { return nil }
        let kind = item.kind == .movie ? "movie" : "show"
        return item.year.map { "\(item.name) (\($0) \(kind))" } ?? "\(item.name) (\(kind))"
    }
}

/// Where a finished request takes the person. The sheet closes first, then
/// the app goes there: the player is a full-screen cover on the root view,
/// and it cannot open while this sheet is still on screen.
enum AskDestination: Equatable {
    case route(Route, artwork: TitleArtwork?)
}

/// A request that matched several titles. The sheet shows them as result
/// rows, and a tap runs the request with that title.
struct AskChoice: Equatable {
    enum Intent: Equatable {
        case play(season: Int?, episode: Int?, episodeTitle: String?)
        case open
        case facts
    }

    let intent: Intent
    let options: [CatalogEntry]
}

/// The app side of each tool. Tools run off the main actor and call in here
/// for search, playback and navigation. Every reply is short plain text for
/// the model.
@MainActor
final class AskNavigatorActions {
    private let app: AppModel
    private let settings: AppSettings
    let context: AskContext
    /// Shows a status line, such as "Finding “Dune”", while a tool works.
    var onActivity: (String?) -> Void = { _ in }
    /// Closes the sheet and goes to the destination.
    var onDestination: (AskDestination) -> Void = { _ in }
    /// The last ambiguous request. The conversation attaches it to the
    /// reply that asks which one.
    private(set) var pendingChoice: AskChoice?

    init(app: AppModel, settings: AppSettings, context: AskContext) {
        self.app = app
        self.settings = settings
        self.context = context
    }

    private var metadata: MetadataClient { app.metadataSettings.client }

    func takeChoice() -> AskChoice? {
        defer { pendingChoice = nil }
        return pendingChoice
    }

    // MARK: Tools

    func play(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?) async -> String {
        let intent = AskChoice.Intent.play(season: season, episode: episode, episodeTitle: episodeTitle)
        guard app.service != nil else { return "notSignedIn: Playback needs a Jellyfin server. Say they can sign in from Settings." }
        guard let title = title?.trimmed, !isOnScreen(title, year: year) else {
            if let item = context.libraryItem { return await play(item: item, catalog: context.title, intent: intent) }
            if let name = context.name { return "notInLibrary: \(name) is not in the library, so it cannot play." }
            return "noTitle: Nothing is on screen. Ask which title to play."
        }
        switch await find(title, year: year, preferLibrary: true) {
        case let .found(entry):
            return await play(entry, intent: intent)
        case let .choose(options):
            return offer(options, intent: intent)
        case .missing:
            return "notFound: No title matches \"\(title)\"."
        case .failed:
            return "searchFailed: Search is not available right now."
        }
    }

    func open(title: String?, year: Int?) async -> String {
        guard let title = title?.trimmed, !isOnScreen(title, year: year) else {
            return context.name.map { "alreadyOpen: \($0) is already on screen." } ?? "noTitle: Ask which title to open."
        }
        switch await find(title, year: year, preferLibrary: false) {
        case let .found(entry):
            open(entry)
            return "opened: \(entry.title.name)"
        case let .choose(options):
            return offer(options, intent: .open)
        case .missing:
            return "notFound: No title matches \"\(title)\"."
        case .failed:
            return "searchFailed: Search is not available right now."
        }
    }

    func facts(title: String?, year: Int?) async -> String {
        guard let title = title?.trimmed, !isOnScreen(title, year: year) else {
            guard let shown = context.title else { return "noTitle: Ask which title they mean." }
            onActivity("Reading about \(shown.name)")
            return AskTitleFacts.sheet(await details(shown))
        }
        switch await find(title, year: year, preferLibrary: false) {
        case let .found(entry):
            onActivity("Reading about \(entry.title.name)")
            return AskTitleFacts.sheet(await details(entry.title))
        case let .choose(options):
            return offer(options, intent: .facts)
        case .missing:
            return "notFound: No title matches \"\(title)\"."
        case .failed:
            return "searchFailed: Search is not available right now."
        }
    }

    func setAppearance(_ mode: String) -> String {
        guard let appearance = AppearancePreference(rawValue: mode) else { return "unknownMode" }
        settings.appearance = appearance
        return "changed: The app now uses the \(appearance.title.lowercased()) appearance."
    }

    /// Runs a request with the title the person tapped in a result row.
    func resolve(_ choice: AskChoice, with entry: CatalogEntry) async -> String {
        switch choice.intent {
        case let .play(season, episode, episodeTitle):
            return await play(entry, intent: .play(season: season, episode: episode, episodeTitle: episodeTitle))
        case .open:
            open(entry)
            return "Opening \(entry.title.name)."
        case .facts:
            return AskTitleFacts.sheet(await details(entry.title))
        }
    }

    // MARK: Search

    /// True when the model named the title on screen instead of leaving
    /// the title empty for "it". It often copies the name from the
    /// instructions, and a search would then offer every title of that name.
    private func isOnScreen(_ raw: String, year: Int?) -> Bool {
        guard let name = context.name else { return false }
        let query = AskTitleQuery.parse(raw, year: year)
        let shownYear = context.title?.year ?? context.libraryItem?.year
        if let year = query.year, let shownYear, abs(year - shownYear) > 1 { return false }
        return AskTitleMatcher.normalized(query.name) == AskTitleMatcher.normalized(name)
    }

    private enum Lookup {
        case found(CatalogEntry)
        case choose([CatalogEntry])
        case missing
        case failed
    }

    private func find(_ raw: String, year: Int?, preferLibrary: Bool) async -> Lookup {
        let query = AskTitleQuery.parse(raw, year: year)
        onActivity("Finding “\(query.name)”")
        do {
            let results = try await metadata.searchTitles(query: query.name, library: app.service)
            switch AskTitleMatcher.match(query, in: results.all, preferLibrary: preferLibrary) {
            case let .found(entry): return .found(entry)
            case let .choose(options): return .choose(options)
            case .missing: return .missing
            }
        } catch {
            return .failed
        }
    }

    private func offer(_ options: [CatalogEntry], intent: AskChoice.Intent) -> String {
        pendingChoice = AskChoice(intent: intent, options: options)
        let list = options.map { AskTitleFacts.choiceLabel($0.title) }.joined(separator: "; ")
        return "needsChoice: Several titles match: \(list). Do nothing else. Ask which one in one short question. The app shows them as buttons."
    }

    /// The provider's full title, with credits and runtime. Search results
    /// carry only a summary.
    private func details(_ title: CatalogTitle) async -> CatalogTitle {
        let full = try? await metadata.title(kind: title.kind, imdbID: title.id)
        return CatalogTitle.merge(title, full) ?? title
    }

    // MARK: Destinations

    private func open(_ entry: CatalogEntry) {
        // the catalog page swaps itself for the library page when the
        // server has the title, as a Search result does
        onDestination(.route(.catalogTitle(entry), artwork: .catalog(entry.title)))
    }

    private func play(_ entry: CatalogEntry, intent: AskChoice.Intent) async -> String {
        guard let itemID = entry.libraryItemID else {
            return "notInLibrary: \(entry.title.name) is not in the library, so it cannot play. Offer to open its page."
        }
        let item = MediaItem(id: itemID, kind: entry.title.kind == .movie ? .movie : .series, name: entry.title.name,
                             overview: entry.title.overview, year: entry.title.year)
        return await play(item: item, catalog: entry.title, intent: intent)
    }

    private func play(item: MediaItem, catalog: CatalogTitle?, intent: AskChoice.Intent) async -> String {
        guard let service = app.service else { return "notSignedIn" }
        guard case let .play(season, episode, episodeTitle) = intent else { return "unsupported" }
        onActivity("Starting \(item.name)")
        do {
            let target: MediaItem
            var label = item.name
            if item.kind == .series, season != nil || episode != nil || episodeTitle?.trimmed != nil {
                // a show is a series id; the player needs the episode's own id
                let episodes = try await service.loadEpisodes(seriesID: seriesID(of: item), season: episodeTitle?.trimmed == nil ? (season ?? 1) : season)
                let found: SeriesEpisode?
                if let name = episodeTitle?.trimmed {
                    found = AskEpisodeMatcher.match(name, in: episodes.filter(\.isPlayable)) { $0.item.name }
                } else {
                    // "season 2" alone means its first episode
                    let wanted = episode ?? 1
                    found = episodes.first { $0.isPlayable && $0.coordinates.episode <= wanted && wanted <= $0.lastEpisodeNumber }
                }
                guard let found else {
                    let asked = episodeTitle?.trimmed.map { "\"\($0)\"" } ?? "season \(season ?? 1) episode \(episode ?? 1)"
                    return "episodeNotFound: \(item.name) has no playable episode \(asked) in the library."
                }
                target = found.item
                label = "\(item.name) S\(found.coordinates.season) E\(found.coordinates.episode) “\(found.item.name)”"
            } else {
                // a show without an episode continues where the person is
                target = try await service.playTarget(for: item)
                if item.kind == .series, let s = target.seasonNumber, let e = target.episodeNumber { label = "\(item.name) S\(s) E\(e)" }
            }
            let artwork = catalog.map { PlayerArtwork(backdrop: ArtworkURL.hero($0).first, logo: $0.logo) }
            onDestination(.route(.player(target, artwork: artwork), artwork: nil))
            return "playing: \(label)"
        } catch {
            return "playFailed: \(item.name) could not start. \(error.localizedDescription)"
        }
    }

    private func seriesID(of item: MediaItem) -> String {
        item.kind == .episode ? item.seriesID ?? item.id : item.id
    }
}

extension String {
    /// The text without surrounding spaces, or nil when nothing is left.
    fileprivate var trimmed: String? {
        let value = trimmingCharacters(in: .whitespacesAndNewlines)
        return value.isEmpty ? nil : value
    }
}
#endif
