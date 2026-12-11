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

/// Where a finished request takes the person. The overlay closes first, then
/// the app goes there: the player is a full-screen cover on the root view,
/// and it cannot open while the overlay is still on screen.
enum AskDestination: Equatable {
    case route(Route, artwork: TitleArtwork?)
}

/// Which part of a title to play. All nil plays a movie, or continues a
/// show where the person is.
struct AskPlayRequest {
    var season: Int?
    var episode: Int?
    var episodeTitle: String?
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
    /// Shows a title as soon as a tool picks it, so its card lands while
    /// the model is still working, before the reply text below it.
    var onPicked: (CatalogEntry) -> Void = { _ in }
    /// Closes the overlay and goes to the destination.
    var onDestination: (AskDestination) -> Void = { _ in }
    /// Titles the tools picked during one reply. The reply shows them as
    /// result rows, as the web shows its search results.
    private(set) var picked: [CatalogEntry] = []

    init(app: AppModel, settings: AppSettings, context: AskContext) {
        self.app = app
        self.settings = settings
        self.context = context
    }

    private var metadata: MetadataClient { app.metadataSettings.client }

    func takePicked() -> [CatalogEntry] {
        defer { picked = [] }
        return picked
    }

    // MARK: Tools

    func play(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?) async -> String {
        let intent = AskPlayRequest(season: season, episode: episode, episodeTitle: episodeTitle)
        guard app.service != nil else { return "notSignedIn: Playback needs a Jellyfin server. Say they can sign in from Settings." }
        guard let title = title?.trimmed, !isOnScreen(title, year: year) else {
            if let item = context.libraryItem { return await play(item: item, catalog: context.title, intent: intent) }
            if let name = context.name { return "notInLibrary: \(name) is not in the library, so it cannot play." }
            return "noTitle: Nothing is on screen. Ask which title to play."
        }
        switch await find(title, year: year, preferLibrary: true) {
        case let .found(entry):
            return await play(entry, intent: intent)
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

    // MARK: Search

    /// True when the model named the title on screen instead of leaving
    /// the title empty for "it". It often copies the name from the
    /// instructions, and a search could then pick another title of that name.
    private func isOnScreen(_ raw: String, year: Int?) -> Bool {
        guard let name = context.name else { return false }
        let query = AskTitleQuery.parse(raw, year: year)
        let shownYear = context.title?.year ?? context.libraryItem?.year
        if let year = query.year, let shownYear, abs(year - shownYear) > 1 { return false }
        return AskTitleMatcher.normalized(query.name) == AskTitleMatcher.normalized(name)
    }

    private enum Lookup {
        case found(CatalogEntry)
        case missing
        case failed
    }

    private func find(_ raw: String, year: Int?, preferLibrary: Bool) async -> Lookup {
        let query = AskTitleQuery.parse(raw, year: year)
        onActivity("Finding “\(query.name)”")
        do {
            let results = try await metadata.searchTitles(query: query.name, library: app.service)
            var tied = AskTitleMatcher.contenders(query, in: results.all, preferLibrary: preferLibrary)
            if tied.count > 1 {
                // search lists movies before shows and has no ratings; the
                // ratings pick "severance" the show over a 2006 film
                tied = await rated(Array(tied.prefix(4)))
            }
            guard let entry = AskTitleMatcher.match(query, in: tied, preferLibrary: preferLibrary) else { return .missing }
            if !picked.contains(where: { $0.id == entry.id }) {
                picked.append(entry)
                onPicked(entry)
            }
            return .found(entry)
        } catch {
            return .failed
        }
    }

    /// The entries with their full titles, loaded in parallel, in order.
    private func rated(_ entries: [CatalogEntry]) async -> [CatalogEntry] {
        await withTaskGroup(of: (Int, CatalogTitle).self) { group in
            for (index, entry) in entries.enumerated() {
                group.addTask { [metadata] in
                    let full = try? await metadata.title(kind: entry.title.kind, imdbID: entry.title.id)
                    return (index, CatalogTitle.merge(entry.title, full) ?? entry.title)
                }
            }
            var rated = entries
            for await (index, title) in group { rated[index].title = title }
            return rated
        }
    }

    /// The provider's full title, with credits and runtime. Search results
    /// carry only a summary.
    private func details(_ title: CatalogTitle) async -> CatalogTitle {
        let full = try? await metadata.title(kind: title.kind, imdbID: title.id)
        return CatalogTitle.merge(title, full) ?? title
    }

    // MARK: Destinations

    func open(_ entry: CatalogEntry) {
        // the catalog page swaps itself for the library page when the
        // server has the title, as a Search result does
        onDestination(.route(.catalogTitle(entry), artwork: .catalog(entry.title)))
    }

    private func play(_ entry: CatalogEntry, intent: AskPlayRequest) async -> String {
        guard let itemID = await libraryItemID(for: entry) else {
            return "notInLibrary: \(entry.title.name) is not in the library, so it cannot play. Offer to open its page."
        }
        let item = MediaItem(id: itemID, kind: entry.title.kind == .movie ? .movie : .series, name: entry.title.name,
                             overview: entry.title.overview, year: entry.title.year)
        return await play(item: item, catalog: entry.title, intent: intent)
    }

    private func play(item: MediaItem, catalog: CatalogTitle?, intent: AskPlayRequest) async -> String {
        guard let service = app.service else { return "notSignedIn" }
        let (season, episode, episodeTitle) = (intent.season, intent.episode, intent.episodeTitle)
        onActivity("Starting \(item.name)")
        do {
            let target: MediaItem
            var label = item.name
            if item.kind == .series, season != nil || episode != nil || episodeTitle?.trimmed != nil {
                // a show is a series id; the player needs the episode's own id
                let series = seriesID(of: item)
                var found: SeriesEpisode?
                if let name = episodeTitle?.trimmed {
                    let episodes = try await service.loadEpisodes(seriesID: series, season: season)
                    found = AskEpisodeMatcher.match(name, in: episodes.filter(\.isPlayable)) { $0.item.name }
                }
                // the model often repeats the number as a name ("third",
                // "3") beside episode 3; when no episode has that name, the
                // numbers decide
                if found == nil, season != nil || episode != nil {
                    let episodes = try await service.loadEpisodes(seriesID: series, season: season ?? 1)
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

    /// The library copy of a search result. The cached library index can
    /// miss a title the server has (some servers list only part of their
    /// library there), so a miss asks the server by IMDb id, as the title
    /// page does before it shows Play.
    private func libraryItemID(for entry: CatalogEntry) async -> String? {
        if let id = entry.libraryItemID { return id }
        guard let service = app.service,
              case let .available(id) = try? await service.libraryAvailability(for: entry.title) else { return nil }
        return id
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
