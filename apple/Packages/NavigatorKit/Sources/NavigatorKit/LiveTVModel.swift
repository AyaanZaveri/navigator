import Foundation
import Observation

/// Live TV for one signed-in user: whether the server has it, its channel
/// groups, the favorites, and the guide of the chosen group.
@MainActor
@Observable
public final class LiveTVModel {
    /// The server has live TV, so the app shows its tab.
    public private(set) var isAvailable: Bool
    /// The provider's groups or the kinds of program. Nil while they load.
    public private(set) var groups: [LiveChannelGroup]?
    public private(set) var selected: LiveChannelGroup
    /// The names of the provider's groups the viewer does not want to see.
    /// Their channels leave the guide and Search. Favorites always stay.
    public private(set) var hiddenGroups: Set<String>
    public private(set) var guide: LiveGuideStore
    /// The favorite channels, each with what is on now.
    public private(set) var favorites: [LiveChannel] = []

    public let source: any LiveTVSource
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let accountKey: String
    /// What the guide on screen leaves out.
    @ObservationIgnored private var guideHides: Set<String>

    /// Enough for a Home rail and for channel up and down.
    static let favoriteLimit = 100

    /// The waits before the groups are asked for again after a failure.
    @ObservationIgnored private let groupRetries: [Duration]

    public init(source: any LiveTVSource, accountKey: String, defaults: UserDefaults = .standard,
                groupRetries: [Duration] = [.seconds(2), .seconds(6), .seconds(15)]) {
        self.source = source
        self.groupRetries = groupRetries
        self.defaults = defaults
        self.accountKey = accountKey
        // the last answer, so the tab does not pop into the bar on every launch.
        isAvailable = defaults.bool(forKey: "livetv.available.\(accountKey)")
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

    /// Asks whether the server has live TV. A failure keeps the last answer.
    public func checkAvailability() async {
        guard let available = try? await source.hasLiveTV() else { return }
        isAvailable = available
        defaults.set(available, forKey: "livetv.available.\(accountKey)")
        if available { await refreshFavorites() }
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
        guard groups?.isEmpty ?? true else { return }
        // one failed request must not hide the groups until the app starts again.
        for wait in [.zero] + groupRetries {
            if wait > .zero { try? await Task.sleep(for: wait) }
            guard !Task.isCancelled else { return }
            guard let found = try? await source.liveGroups() else { continue }
            groups = found
            // a saved group the provider no longer has.
            if !choices.contains(selected) { select(.all) }
            return
        }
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
        guide = LiveGuideStore(group: group, source: source, hidden: group == .all ? hiddenGroups : [])
        let guide = guide
        Task { await guide.start() }
    }

    public func refresh() async {
        async let favorites: Void = refreshFavorites()
        if groups?.isEmpty ?? true, let found = try? await source.liveGroups() { groups = found }
        await guide.reload()
        await favorites
    }

    /// Reads the favorites and what is on them now.
    public func refreshFavorites(now: Date = .now) async {
        guard let page = try? await source.liveChannels(in: .favorites, startIndex: 0, limit: Self.favoriteLimit) else { return }
        // a server that ignores the filter returns every channel.
        let found = await withCurrentPrograms(page.channels.filter(\.isFavorite), now: now)
        guard !Task.isCancelled else { return }
        favorites = found
    }

    /// The channels with what is on now. Without a schedule they come back as they are.
    public func withCurrentPrograms(_ channels: [LiveChannel], now: Date = .now) async -> [LiveChannel] {
        guard !channels.isEmpty,
              let programs = try? await source.livePrograms(channelIDs: channels.map(\.id), from: now, to: now) else { return channels }
        let airing = Dictionary(programs.filter { $0.isAiring(at: now) }.map { ($0.channelID, $0) }, uniquingKeysWith: { first, _ in first })
        return channels.map { channel in
            var channel = channel
            channel.current = airing[channel.id]
            return channel
        }
    }

    public func isFavorite(_ channel: LiveChannel) -> Bool {
        favorites.contains { $0.id == channel.id }
    }

    /// Adds or removes a favorite at once, and undoes it if the server refuses.
    public func setFavorite(_ favorite: Bool, _ channel: LiveChannel) async throws {
        let before = favorites
        apply(favorite, channel)
        do {
            try await source.setLiveFavorite(favorite, channelID: channel.id)
        } catch {
            favorites = before
            guide.setFavorite(!favorite, channelID: channel.id)
            throw error
        }
        // the favorites guide lists by the server's order, so it loads again.
        if selected == .favorites { await guide.reload() }
        if favorite { await refreshFavorites() }
    }

    private func apply(_ favorite: Bool, _ channel: LiveChannel) {
        guide.setFavorite(favorite, channelID: channel.id)
        if favorite {
            guard !isFavorite(channel) else { return }
            var added = channel
            added.isFavorite = true
            favorites.append(added)
        } else {
            favorites.removeAll { $0.id == channel.id }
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
