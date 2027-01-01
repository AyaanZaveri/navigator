import Foundation
import Observation

/// Live TV for one signed-in user: whether the server has it, its channel
/// groups, the favorites, and the guide of the chosen group.
@MainActor
@Observable
public final class LiveTVModel {
    /// The server has live TV, so the app shows its tab.
    public private(set) var isAvailable: Bool
    /// The provider's groups or the kinds of program: those of the last launch
    /// until the server answers, and nil while the first answer loads.
    public private(set) var groups: [LiveChannelGroup]?
    public private(set) var selected: LiveChannelGroup
    /// The names of the provider's groups the viewer does not want to see.
    /// Their channels leave the guide and Search. Favorites always stay.
    public private(set) var hiddenGroups: Set<String>
    public private(set) var guide: LiveGuideStore
    /// The favorite channels, each with what is on now.
    public private(set) var favorites: [LiveChannel] = []

    /// Channels and programs in Search.
    public let finder: LiveSearchStore
    /// The guide with only what the viewer looks for in this tab. Nil without a search.
    public private(set) var found: LiveGuideStore?
    /// Its own answer, so that a search here leaves the one in Search as it was.
    @ObservationIgnored private let guideFinder: LiveSearchStore
    @ObservationIgnored private var foundTerm = ""

    public let source: any LiveTVSource
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let accountKey: String
    @ObservationIgnored private var origins: [String: LiveOrigin] = [:]
    private var pictures: [String: PlayerVideoFacts]
    /// The versions whose pictures are being read now, one for each provider at most.
    public private(set) var measuringIDs: Set<String> = []
    /// A check the viewer asked for is running.
    public private(set) var isChecking = false
    /// When a version last gave no stream.
    private var misses: [String: Date] = [:]
    /// The versions that gave no picture, so they are not asked again and again.
    @ObservationIgnored private var unmeasured: Set<String> = []
    @ObservationIgnored private var measuring: Task<Void, Never>?
    @ObservationIgnored private var measurements = 0
    @ObservationIgnored private let closingTime: Duration
    /// Streams read at once. More would take the bandwidth of the channel that plays.
    private static let measuringLimit = 3
    /// What the guide on screen leaves out.
    @ObservationIgnored private var guideHides: Set<String>
    /// The guides of other groups, the last one first, so going back to one shows it at once.
    @ObservationIgnored private var kept: [LiveGuideStore] = []
    private static let keptLimit = 4

    /// Enough for a Home rail and for channel up and down.
    static let favoriteLimit = 100

    /// The waits before the groups are asked for again after a failure.
    @ObservationIgnored private let groupRetries: [Duration]
    /// A guide that comes back after this long reads its list again.
    @ObservationIgnored private let guideLife: Duration
    /// The server has not named its groups since the app started.
    @ObservationIgnored private var needsGroups = true

    public init(source: any LiveTVSource, accountKey: String, defaults: UserDefaults = .standard,
                groupRetries: [Duration] = [.seconds(2), .seconds(6), .seconds(15)], closingTime: Duration = .seconds(2),
                guideLife: Duration = .seconds(600), index: LiveSearchIndex? = nil) {
        self.source = source
        finder = LiveSearchStore(source: source, index: index ?? LiveSearchIndex(source: source))
        guideFinder = LiveSearchStore(source: source, index: finder.index)
        self.closingTime = closingTime
        self.guideLife = guideLife
        pictures = defaults.data(forKey: "livetv.pictures.\(accountKey)").flatMap { try? JSONDecoder().decode([String: PlayerVideoFacts].self, from: $0) } ?? [:]
        self.groupRetries = groupRetries
        self.defaults = defaults
        self.accountKey = accountKey
        // the last answer, so the tab does not pop into the bar on every launch.
        isAvailable = defaults.bool(forKey: "livetv.available.\(accountKey)")
        groups = defaults.stringArray(forKey: "livetv.groups.\(accountKey)")?.map(Self.savedGroup)
        let group = Self.savedGroup(defaults.string(forKey: "livetv.group.\(accountKey)"))
        selected = group
        let hidden = Set(defaults.stringArray(forKey: "livetv.hidden.\(accountKey)") ?? [])
        hiddenGroups = hidden
        guideHides = hidden
        guide = LiveGuideStore(group: group, source: source, hidden: group == .all ? hidden : [])
    }

    /// Every group the guide offers, in order.
    public var choices: [LiveChannelGroup] { [.all, .favorites] + (groups ?? []).filter { !isHidden($0) } }

    /// The groups the viewer can hide.
    public var providerGroups: [LiveChannelGroup] {
        (groups ?? []).filter { if case .named = $0 { true } else { false } }
    }

    public func isHidden(_ group: LiveChannelGroup) -> Bool {
        if case let .named(name) = group { hiddenGroups.contains(name) } else { false }
    }

    /// Hides or shows groups. The guide follows with `applyHidden()`, so
    /// that a viewer who hides ten groups loads the list once.
    public func setHidden(_ hidden: Bool, _ groups: [LiveChannelGroup]) {
        let names = groups.compactMap { if case let .named(name) = $0 { name } else { nil } }
        if hidden { hiddenGroups.formUnion(names) } else { hiddenGroups.subtract(names) }
        defaults.set(hiddenGroups.sorted(), forKey: "livetv.hidden.\(accountKey)")
    }

    /// Loads the guide again without the groups hidden since the last time.
    public func applyHidden() {
        if isHidden(selected) { return select(.all) }
        guard selected == .all, guideHides != hiddenGroups else { return }
        openGuide(.all)
    }

    @ObservationIgnored var prepareTennis: (() -> Void)?

    // parity: search.tennis-flags
    /// Recheck the daily roster deadline when a running app comes back into view.
    public func prepareTennisArtwork() {
        if isAvailable { prepareTennis?() }
    }

    /// Asks whether the server has live TV. A failure keeps the last answer.
    public func checkAvailability() async {
        guard let available = try? await source.hasLiveTV() else { return }
        isAvailable = available
        defaults.set(available, forKey: "livetv.available.\(accountKey)")
        if available {
            prepareTennis?()
            await refreshFavorites()
        }
    }

    /// Loads the groups once, and the first channels.
    public func start() async {
        async let channels: Void = guide.start()
        await loadGroups()
        await channels
    }

    /// An empty answer is asked for again the next time the tab opens: a
    /// server that has just started can have its channels before its groups.
    private func loadGroups() async {
        guard needsGroups else { return }
        // one failed request must not hide the groups until the app starts again.
        for wait in [.zero] + groupRetries {
            if wait > .zero { try? await Task.sleep(for: wait) }
            guard !Task.isCancelled else { return }
            guard let found = try? await source.liveGroups() else { continue }
            take(found)
            // a saved group the provider no longer has.
            if !choices.contains(selected) { select(.all) }
            return
        }
    }

    private func take(_ found: [LiveChannelGroup]) {
        needsGroups = found.isEmpty
        guard groups != found else { return }
        groups = found
        defaults.set(found.map(\.id), forKey: "livetv.groups.\(accountKey)")
    }

    public func select(_ group: LiveChannelGroup) {
        guard group != selected else { return }
        selected = group
        openGuide(group)
        defaults.set(group.id, forKey: "livetv.group.\(accountKey)")
    }

    private func openGuide(_ group: LiveChannelGroup) {
        guideHides = hiddenGroups
        // a group on its own has nothing to leave out, and favorites always show.
        let hides = group == .all ? hiddenGroups : []
        let last = guide
        guide = kept.first { $0.group == group && $0.hidden == hides }
            ?? LiveGuideStore(group: group, source: source, hidden: hides, after: last)
        kept.removeAll { $0.group == group || $0.group == last.group }
        last.setAside()
        if last.group != group, last.phase != .failed { kept.insert(last, at: 0) }
        // the list of every channel can take a minute to read, so it stays the longest.
        if kept.count > Self.keptLimit, let oldest = kept.lastIndex(where: { $0.group != .all }) { kept.remove(at: oldest) }
        let guide = guide, isOld = guide.isOld(after: guideLife)
        // the old rows stay until the new ones are here.
        Task { if isOld { await guide.reload() } else { await guide.start() } }
    }

    /// Reads everything again. It goes on when the page that asked leaves.
    // "Try again" and a pull on its page do: the guide's rows take the page's place at once.
    public func refresh() async {
        await Task {
            kept = []
            async let favorites: Void = refreshFavorites()
            if needsGroups, let found = try? await source.liveGroups() { take(found) }
            await guide.reload()
            await favorites
        }.value
    }

    /// Reads the favorites and what is on them now.
    public func refreshFavorites(now: Date = .now) async {
        guard let page = try? await source.liveChannels(in: .favorites, startIndex: 0, limit: Self.favoriteLimit) else { return }
        // a server that ignores the filter returns every channel.
        let named = await source.named(page.channels.filter(\.isFavorite))
        let found = await withCurrentPrograms(LiveChannelMerger(named).rows, now: now)
        guard !Task.isCancelled else { return }
        favorites = found
    }

    /// The channels with what is on now. Without a schedule they come back as they are.
    public func withCurrentPrograms(_ channels: [LiveChannel], now: Date = .now) async -> [LiveChannel] {
        guard !channels.isEmpty,
              let programs = try? await source.livePrograms(for: channels, from: now, to: now) else { return channels }
        let airing = Dictionary(programs.filter { $0.isAiring(at: now) }.map { ($0.channelID, $0) }, uniquingKeysWith: { first, _ in first })
        return channels.map { channel in
            var channel = channel
            channel.current = airing[channel.id]
            return channel
        }
    }

    // MARK: Search and versions

    /// Finds channels and programs for as long as its task runs. `leagues` puts the games of a league apart.
    public func search(_ term: String, leagues: Bool = false) async {
        await finder.search(term, hidden: hiddenGroups, favorites: Set(favorites.map(\.identity)), leagues: leagues)
    }

    /// Search gets its own visible rows and clock, even when the guide also shows All.
    @ObservationIgnored private var browsing: LiveGuideStore?

    public func channelsForSearch() -> LiveGuideStore {
        if let browsing, browsing.hidden == hiddenGroups, !browsing.isOld(after: guideLife) { return browsing }
        let channels = LiveGuideStore(group: .all, source: source, hidden: hiddenGroups, after: guide)
        channels.browseIndex = finder.index
        browsing = channels
        return channels
    }

    /// Keeps Sports up to date while the viewer browses games.
    public func searchSports() async {
        await finder.searchSports(hidden: hiddenGroups, favorites: Set(favorites.map(\.identity)))
    }

    /// Leaves in the guide only what fits, for as long as its task runs. An
    /// empty search gives the whole guide back.
    public func filterGuide(_ term: String) async {
        guideFinder.changed = { [weak self] in self?.showFound() }
        await guideFinder.search(term, hidden: hiddenGroups, favorites: Set(favorites.map(\.identity)))
    }

    private func showFound() {
        let results = guideFinder.found, isWaiting = guideFinder.isWaiting
        guard !results.term.isEmpty else { return found = nil }
        if let found, foundTerm == results.term { return found.add(results, isWaiting: isWaiting) }
        foundTerm = results.term
        found = LiveGuideStore(found: results, isWaiting: isWaiting, source: source, after: found ?? guide)
    }

    /// Gets the search ready: all of it when the viewer is about to use it,
    /// and only what is old when nobody waits.
    public func prepareSearch(opened: Bool) async {
        if opened { prepareTennis?() }
        await finder.index.prepare(forSearch: opened)
    }

    /// Ends the work for a user who signs out, and removes what it saved.
    public func close() async { await finder.index.close() }

    /// Every one of the server's channels that shows the same as this one,
    /// the ones to try first at the start.
    // a rail or a group can have one copy of a channel while the server has more.
    public func versions(of channel: LiveChannel) async -> [LiveChannel] {
        var merged = LiveChannelMerger([channel])
        if let row = guide.row(like: channel.identity) { merged.add(row) }
        if let found = try? await LiveSearchStore.find(Self.clues(to: merged.rows[0].versions), in: source) {
            for copy in found where copy.identity == channel.identity && !copy.isIn(hiddenGroups) { merged.add(copy) }
        }
        return merged.rows[0].bestFirst
    }

    /// What to search for to find every copy of a channel.
    // the server compares letters: "ZUM (EAST)" does not find "ZUM EAST", and "LA OLITA" does not find "LAOLITA".
    static func clues(to versions: [LiveChannel]) -> [String] {
        var clues: [String] = []
        for version in versions {
            // every copy of a local station has its call sign.
            if let sign = version.identity.firstMatch(of: #/^us/=([a-z]+)/#)?.1 { return [String(sign)] }
            let words = version.plainName.split { !$0.isLetter && !$0.isNumber && $0 != "&" && $0 != "+" }.map(String.init)
            let bare = words.joined(separator: " ")
            clues += spellings(of: version.plainName) + [bare, words.joined()]
            if version.identity.hasPrefix("us/") {
                // "CBS" alone finds a thousand local stations, more than one answer holds.
                let coast = version.identity.hasSuffix("-west") ? "West" : "East"
                clues += ["\(bare) \(coast)", "\(bare) (\(coast))"]
            }
            // the guide's name for it can be the one another provider uses.
            if version.name != version.serverName { clues += spellings(of: version.name) }
            if let long = words.max(by: { $0.count < $1.count }), long.count > 4 { clues.append(long) }
        }
        var seen = Set<String>()
        return Array(clues.filter { !$0.isEmpty && seen.insert($0.lowercased()).inserted }.prefix(8))
    }

    /// A name with and without a space before each number.
    static func spellings(of name: String) -> [String] {
        let apart = name.replacing(/(\p{L})(\d)/) { "\($0.1) \($0.2)" }, joined = name.replacing(/(\p{L})\s+(\d)/) { "\($0.1)\($0.2)" }
        return [name, apart, joined].reduce(into: []) { if !$0.contains($1) { $0.append($1) } }
    }

    /// The version the viewer chose for a channel the last time.
    public func chosenVersion(of channel: LiveChannel) -> String? { choices(of: "livetv.versions")[channel.identity] }

    public func choose(_ versionID: String, of channel: LiveChannel) {
        var all = choices(of: "livetv.versions")
        all[channel.identity] = versionID
        defaults.set(all, forKey: "livetv.versions.\(accountKey)")
    }

    /// The picture of a version, when this device has seen it.
    // the server does not know it before something opens the stream.
    public func picture(of versionID: String) -> PlayerVideoFacts? { pictures[versionID] }

    public func remember(picture: PlayerVideoFacts, of versionID: String) {
        let facts = pictures[versionID]?.updated(with: picture) ?? picture
        guard pictures[versionID] != facts else { return }
        pictures[versionID] = facts
        defaults.set(try? JSONEncoder().encode(pictures), forKey: "livetv.pictures.\(accountKey)")
    }

    /// Whether no stream came the last time this device tried the version.
    // a provider's bad moment passes, so the note does too.
    public func didNotOpen(_ versionID: String) -> Bool {
        misses[versionID].map { Date.now.timeIntervalSince($0) < 3600 } ?? false
    }

    public func note(opened: Bool, _ versionID: String) {
        if !opened { misses[versionID] = .now } else if misses[versionID] != nil { misses[versionID] = nil }
    }

    /// Learns the pictures of a channel's versions, one at a time for each
    /// provider and several providers at once, while `own` plays or after it closed. Nil means that nothing plays, so
    /// every provider is free. `again` names versions to look at even when
    /// their picture is known. `measure` throws when no stream comes.
    // most providers allow one stream at a time and cut off the older one. so
    // while a version plays only other providers get asked, and after it only its own.
    public func measurePictures(of versions: [LiveChannel], besides own: LiveChannel?, playing: Bool, again: Set<String> = [],
                                with measure: @escaping @Sendable (LiveChannel) async throws -> PlayerVideoFacts?) {
        let before = measuring
        before?.cancel()
        measurements += 1
        let mine = measurements
        isChecking = !again.isEmpty
        measuring = Task { [weak self] in
            await before?.value
            await self?.look(at: versions, besides: own, playing: playing, again: again, with: measure)
            guard let self, measurements == mine else { return }
            isChecking = false
        }
    }

    private func look(at versions: [LiveChannel], besides own: LiveChannel?, playing: Bool, again: Set<String>,
                      with measure: @escaping @Sendable (LiveChannel) async throws -> PlayerVideoFacts?) async {
        var provider: String?
        if let own {
            // the provider needs a moment to see that its stream closed.
            if !playing { try? await Task.sleep(for: closingTime) }
            guard let name = try? await self.provider(of: own) else { return }
            provider = name
        }
        let wanted = versions.filter { version in
            again.contains(version.id) || (pictures[version.id]?.isMeasured != true && !unmeasured.contains(version.id))
        }
        var answered: Set<String> = []
        _ = await loadProviders(for: wanted) { id, _ in answered.insert(id) }
        var lanes: [[LiveChannel]] = [], places: [String: Int] = [:]
        for version in wanted {
            guard !Task.isCancelled else { return }
            let known = answered.contains(version.id) ? name(of: origins[version.id]) : nil
            if let provider {
                guard let known, playing ? !provider.isEmpty && !known.isEmpty && known != provider : known == provider else { continue }
            }
            let lane = known ?? ""
            if let place = places[lane] { lanes[place].append(version) } else {
                places[lane] = lanes.count
                lanes.append([version])
            }
        }
        // versions without a provider can be from any of them, so they wait until the others are done.
        let unnamed = places[""].map { lanes.remove(at: $0) } ?? []
        await withTaskGroup(of: Void.self) { group in
            var waiting = lanes[...]
            func next() {
                guard !Task.isCancelled, let lane = waiting.popFirst() else { return }
                group.addTask { await self.look(along: lane, with: measure) }
            }
            for _ in 0..<Self.measuringLimit { next() }
            for await _ in group { next() }
        }
        await look(along: unnamed, with: measure)
    }

    /// Reads the versions of one provider, one after the other.
    private func look(along lane: [LiveChannel], with measure: @Sendable (LiveChannel) async throws -> PlayerVideoFacts?) async {
        var justClosed = false
        for version in lane {
            guard !Task.isCancelled else { return }
            measuringIDs.insert(version.id)
            defer { measuringIDs.remove(version.id) }
            do {
                let facts: PlayerVideoFacts?
                do { facts = try await measure(version) } catch {
                    // a provider with one stream can still count the last one, which is no fault of this version.
                    guard justClosed, !Task.isCancelled else { throw error }
                    try await Task.sleep(for: closingTime)
                    facts = try await measure(version)
                }
                justClosed = true
                note(opened: true, version.id)
                if let facts { remember(picture: facts, of: version.id) }
                if facts?.isMeasured != true { unmeasured.insert(version.id) }
            } catch {
                // a look that was called off says nothing about the version.
                guard !Task.isCancelled else { return }
                justClosed = false
                note(opened: false, version.id)
                unmeasured.insert(version.id)
            }
        }
    }

    /// Ends the look at other streams, so a provider is free for the one that opens now.
    public func stopMeasuring() async {
        measuring?.cancel()
        await measuring?.value
    }

    /// For the tests.
    func waitForPictures() async { await measuring?.value }

    /// Empty when the server does not name it.
    private func provider(of version: LiveChannel) async throws -> String {
        name(of: try await origin(of: version))
    }

    private func name(of origin: LiveOrigin?) -> String { origin.flatMap { $0.isProvider ? $0.name : nil } ?? "" }

    private func choices(of key: String) -> [String: String] {
        defaults.dictionary(forKey: "\(key).\(accountKey)") as? [String: String] ?? [:]
    }

    // Keep a named result. Optimized Swift can lose tuple results or abort
    // when a task finishes (swiftlang/swift#93208).
    private enum ProviderReply: Sendable {
        case found(String, String?)
        case failed
    }

    /// Reports names as they arrive. An unnamed provider is valid.
    /// Returns false if a lookup failed or the drawer closed.
    public func loadProviders(for versions: [LiveChannel], receive: (String, String?) -> Void) async -> Bool {
        await withTaskGroup(of: ProviderReply.self) { group in
            var waiting = versions[...]
            func next() {
                guard !Task.isCancelled, let version = waiting.popFirst() else { return }
                group.addTask { [self] in
                    do {
                        return .found(version.id, try await origin(of: version)?.name)
                    } catch {
                        return .failed
                    }
                }
            }
            // Each request makes the server ask its provider.
            for _ in 0..<3 { next() }
            var succeeded = true
            for await reply in group {
                guard !Task.isCancelled else { return false }
                switch reply {
                case let .found(id, name): receive(id, name)
                case .failed: succeeded = false
                }
                next()
            }
            return succeeded && !Task.isCancelled
        }
    }

    /// Where a version comes from, asked for once.
    public func origin(of version: LiveChannel) async throws -> LiveOrigin? {
        if let known = origins[version.id] { return known }
        let found = try await source.liveOrigin(channelID: version.id)
        origins[version.id] = found
        return found
    }

    /// The names or the guide data of the channels changed.
    public func relist() async {
        kept = []
        await finder.index.relist()
        async let favorites: Void = refreshFavorites()
        await guide.relist()
        await found?.relist()
        await browsing?.relist()
        await favorites
    }

    // MARK: Favorites

    public func isFavorite(_ channel: LiveChannel) -> Bool {
        favorites.contains { $0.identity == channel.identity }
    }

    /// Adds or removes a favorite at once, and undoes it if the server refuses.
    public func setFavorite(_ favorite: Bool, _ channel: LiveChannel) async throws {
        let before = favorites
        // a new favorite is one of the copies. to remove it, no copy may stay one.
        let copies = (before.first { $0.identity == channel.identity }?.versions ?? []) + channel.versions
        let ids = favorite ? [channel.id] : Set(copies.filter(\.isFavorite).map(\.id) + [channel.id]).sorted()
        apply(favorite, channel, ids)
        do {
            for id in ids { try await source.setLiveFavorite(favorite, channelID: id) }
        } catch {
            favorites = before
            mark(!favorite, ids)
            throw error
        }
        // the favorites guide lists by the server's order, so it loads again.
        kept.removeAll { $0.group == .favorites }
        // the saved ones are from before the change.
        await source.saveLiveChannels([], in: .favorites)
        if selected == .favorites { await guide.reload() }
        if favorite { await refreshFavorites() }
    }

    private func mark(_ favorite: Bool, _ ids: [String]) {
        for guide in [guide, found, browsing].compactMap(\.self) + kept { for id in ids { guide.setFavorite(favorite, channelID: id) } }
    }

    private func apply(_ favorite: Bool, _ channel: LiveChannel, _ ids: [String]) {
        mark(favorite, ids)
        if favorite {
            guard !isFavorite(channel) else { return }
            var added = channel
            added.isFavorite = true
            favorites.append(added)
        } else {
            favorites.removeAll { $0.identity == channel.identity }
        }
    }

    static func savedGroup(_ id: String?) -> LiveChannelGroup {
        guard let id else { return .all }
        if id == LiveChannelGroup.favorites.id { return .favorites }
        if id.hasPrefix("group:") { return .named(String(id.dropFirst("group:".count))) }
        if id.hasPrefix("category:"), let category = LiveChannelGroup.Category(rawValue: String(id.dropFirst("category:".count))) {
            return .category(category)
        }
        return .all
    }
}
