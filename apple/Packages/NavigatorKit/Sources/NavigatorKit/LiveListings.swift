// parity: settings.channel-logos
import Foundation
import Synchronization

/// The server's live TV with the names and the guide data of the source the
/// viewer chose. The channels and the streams are always the server's.
public final class LiveListings: LiveTVSource {
    private let server: any LiveTVSource
    private let choice: Mutex<ChannelLogoSource>
    private let directory: EPGDirectory
    private let schedules: EPGSchedules
    private let picks = AsyncStream<Void>.makeStream()

    public convenience init(server: any LiveTVSource, choice: ChannelLogoSource) {
        self.init(server: server, choice: choice, directory: .shared, schedules: .shared)
    }

    init(server: any LiveTVSource, choice: ChannelLogoSource, directory: EPGDirectory, schedules: EPGSchedules) {
        self.server = server
        self.choice = Mutex(choice)
        self.directory = directory
        self.schedules = schedules
    }

    public func follow(_ source: ChannelLogoSource) {
        let changed = choice.withLock { old in
            defer { old = source }
            return old != source
        }
        if changed { picks.continuation.yield() }
    }

    /// Says when names or schedules can be other ones: the viewer chose
    /// another source, or its data arrived. One listener only.
    public func changes() -> AsyncStream<Void> {
        AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
            let task = Task { [picks, directory, schedules] in
                await withTaskGroup { group in
                    group.addTask { for await _ in picks.stream { continuation.yield() } }
                    group.addTask { for await _ in await directory.changes() { continuation.yield() } }
                    group.addTask { for await _ in await schedules.changes() { continuation.yield() } }
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    private var source: ChannelLogoSource { choice.withLock { $0 } }

    public func named(_ channels: [LiveChannel]) async -> [LiveChannel] {
        let source = source
        let listings = source == .server ? [:] : await directory.listings(for: channels.map(\.identity))
        var named: [LiveChannel] = []
        for var channel in channels {
            channel.listing = listings[channel.identity]
            // the provider's name is as good as one that a machine wrote.
            let listed = channel.listing.flatMap { $0.isCurated ? $0.name : nil }
            channel.name = listed ?? (source == .server ? channel.serverName : channel.plainName)
            // the program of the guide that the row gets, so it does not change a moment later.
            if let listing = channel.listing, await schedules.has(listing) {
                let airs = channel.airs
                channel.current = await schedules.airing(on: listing, at: .now)?.on(channel.id)
                channel.airs = airs
            }
            named.append(channel)
        }
        return named
    }

    public func livePrograms(for channels: [LiveChannel], from: Date, to: Date) async throws -> [LiveProgram] {
        var found: [LiveProgram] = []
        var others: [LiveChannel] = []
        let listed = source != .server
        for channel in channels {
            let programs = if listed, let listing = channel.listing { await schedules.programs(for: listing, from: from, to: to) } else { [LiveProgram]() }
            if programs.isEmpty { others.append(channel) }
            found += programs.map { $0.on(channel.id) }
        }
        return others.isEmpty ? found : found + (try await server.livePrograms(for: others, from: from, to: to))
    }

    public func hasLiveTV() async throws -> Bool { try await server.hasLiveTV() }
    public func liveGroups() async throws -> [LiveChannelGroup] { try await server.liveGroups() }
    public func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage {
        try await server.liveChannels(in: group, startIndex: startIndex, limit: limit)
    }
    public func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram] {
        try await server.livePrograms(channelIDs: channelIDs, from: from, to: to)
    }
    public func setLiveFavorite(_ favorite: Bool, channelID: String) async throws { try await server.setLiveFavorite(favorite, channelID: channelID) }
    public func searchLiveChannels(_ term: String) async throws -> [LiveChannel] { try await server.searchLiveChannels(term) }
    public func searchLivePrograms(_ term: String) async throws -> [LiveProgram] { try await server.searchLivePrograms(term) }
    public func liveOrigin(channelID: String) async throws -> LiveOrigin? { try await server.liveOrigin(channelID: channelID) }
    public func savedLiveChannels(in group: LiveChannelGroup) async -> [LiveChannel] { await server.savedLiveChannels(in: group) }
    public func saveLiveChannels(_ channels: [LiveChannel], in group: LiveChannelGroup) async { await server.saveLiveChannels(channels, in: group) }
}

/// A guide on this device that a search can read, besides the server's.
protocol LiveGuideText: Sendable {
    /// The channels with programs in it, by identity.
    func held(for identities: [String]) async -> [String: EPGListing]
    /// The programs that fit, with their listing's ID as the key.
    func matches(_ query: LiveQuery, on listings: [EPGListing], now: Date, until: Date) async -> [LiveProgramBook.Match]
    /// The games of a league, with their listing's ID as the key.
    func games(of league: SportsLeague?, on listings: [EPGListing], now: Date, until: Date, year: Int) async -> [LiveProgramBook.Game]
}

extension LiveListings: LiveGuideText {
    func held(for identities: [String]) async -> [String: EPGListing] {
        guard source != .server else { return [:] }
        // the lists of thirty countries are about 30 MB. on cellular only the ones of the rows on screen load.
        let listings = await directory.listings(for: identities, loads: !NetworkConditions.shared.isExpensive)
        // a provider can have channels of thirty countries, and a country's file can be 40 MB.
        // so only the one that most of them are from loads for a search. the guide loads the others.
        let countries = Dictionary(grouping: listings.values, by: \.country).mapValues(\.count)
        if let first = countries.max(by: { ($0.value, $1.key) < ($1.value, $0.key) })?.key { await schedules.keep(first) }
        return await schedules.held(listings)
    }

    func matches(_ query: LiveQuery, on listings: [EPGListing], now: Date, until: Date) async -> [LiveProgramBook.Match] {
        await schedules.matches(query, on: listings, now: now, until: until)
    }

    func games(of league: SportsLeague?, on listings: [EPGListing], now: Date, until: Date, year: Int) async -> [LiveProgramBook.Game] {
        await schedules.games(of: league, on: listings, now: now, until: until, year: year)
    }
}
