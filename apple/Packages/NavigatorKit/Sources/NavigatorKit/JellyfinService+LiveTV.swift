import Foundation
import Get
import JellyfinAPI
import Synchronization

/// Live TV replies, read loosely: one odd field on one of thousands of
/// channels must not fail the page.
struct LiveRows: Decodable {
    struct Row: Decodable {
        struct UserState: Decodable {
            let isFavorite: Bool?
            enum CodingKeys: String, CodingKey { case isFavorite = "IsFavorite" }
        }

        let id: String?
        let name: String?
        let number: String?
        let imageTags: [String: String]?
        let userData: UserState?
        let channelID: String?
        let episodeTitle: String?
        let overview: String?
        let start: Date?
        let end: Date?
        let current: Airing?
        let genres: [String]?

        /// What a channel in the list has on now.
        struct Airing: Decodable {
            let id: String?
            let name: String?
            let episodeTitle: String?
            let overview: String?
            let start: Date?
            let end: Date?

            enum CodingKeys: String, CodingKey {
                case id = "Id"
                case name = "Name"
                case episodeTitle = "EpisodeTitle"
                case overview = "Overview"
                case start = "StartDate"
                case end = "EndDate"
            }

            func program(channelID: String) -> LiveProgram? {
                guard let id, let name = name?.nonBlank, let start, let end, end > start else { return nil }
                return LiveProgram(id: id, channelID: channelID, name: name, episodeTitle: episodeTitle?.nonBlank,
                                   overview: overview?.nonBlank, start: start, end: end)
            }
        }

        enum CodingKeys: String, CodingKey {
            case id = "Id"
            case name = "Name"
            case number = "ChannelNumber"
            case imageTags = "ImageTags"
            case userData = "UserData"
            case channelID = "ChannelId"
            case episodeTitle = "EpisodeTitle"
            case overview = "Overview"
            case start = "StartDate"
            case end = "EndDate"
            case current = "CurrentProgram"
            case genres = "Genres"
        }

        var channel: LiveChannel? {
            guard let id, let name = name?.nonBlank else { return nil }
            return LiveChannel(id: id, name: name, number: number?.nonBlank,
                               logo: imageTags?["Primary"].map { ImageRef(itemID: id, kind: .primary, tag: $0) },
                               isFavorite: userData?.isFavorite ?? false,
                               current: current?.program(channelID: id), group: genres?.first?.nonBlank)
        }

        var program: LiveProgram? {
            guard let id, let channelID, let name = name?.nonBlank, let start, let end, end > start else { return nil }
            return LiveProgram(id: id, channelID: channelID, name: name, episodeTitle: episodeTitle?.nonBlank,
                               overview: overview?.nonBlank, start: start, end: end)
        }
    }

    let items: [Row]?
    let total: Int?

    enum CodingKeys: String, CodingKey {
        case items = "Items"
        case total = "TotalRecordCount"
    }
}

/// What a channel's streams are called.
struct LiveSources: Decodable {
    struct Source: Decodable {
        struct Extra: Decodable { let addon: String? }
        let name: String?
        let extra: Extra?
        enum CodingKeys: String, CodingKey {
            case name = "Name"
            case extra = "aiostreams"
        }
    }

    let sources: [Source]?
    enum CodingKeys: String, CodingKey { case sources = "MediaSources" }

    var origin: LiveOrigin? {
        guard let source = sources?.first else { return nil }
        if let addon = source.extra?.addon?.nonBlank { return LiveOrigin(name: addon, isProvider: true) }
        // a name of several lines is a whole description.
        return source.name?.nonBlank.flatMap { $0.contains(where: \.isNewline) ? nil : LiveOrigin(name: $0, isProvider: false) }
    }
}

/// The server's ID for each channel group's name.
final class LiveGroupMemory: Sendable {
    private let ids = Mutex<[String: String]>([:])
    func id(of name: String) -> String? { ids.withLock { $0[name] } }
    func keep(_ rows: [LiveRows.Row]) {
        ids.withLock { ids in
            for row in rows { if let id = row.id, let name = row.name?.nonBlank { ids[name] = id } }
        }
    }
}

extension JellyfinService: LiveTVSource {
    /// Whether the server shows this user a Live TV library.
    // the library list, not the user policy: aiostreams serves live tv while
    // its policy says the user may not use it.
    public func hasLiveTV() async throws -> Bool {
        let request = Request<LibraryViewRows>(path: "/UserViews", query: [("userId", session.userID)])
        return try await client.send(request).value.items?.contains { $0.collectionType?.lowercased() == "livetv" } ?? false
    }

    /// The groups the guide can filter by, checked against the server.
    ///
    /// A server that serves a playlist keeps the provider's groups as the
    /// channels' genres. One with a tuner has no groups, but can filter by
    /// what is on. A server ignores a filter it does not know and returns
    /// every channel, so the groups count only when a name that no group
    /// has finds nothing, and a category only when it shortens the list.
    ///
    /// Throws when the server does not answer, so that nobody takes a bad
    /// moment for a server without groups.
    public func liveGroups() async throws -> [LiveChannelGroup] {
        let names = try await liveGenres().compactMap { $0.name?.nonBlank }
        if let first = names.first {
            // not the totals: aiostreams only counts one page ahead until it has read
            // its whole list, so one group and every channel can both say 101.
            async let known = liveCount(in: .named(first))
            async let unknown = liveCount(in: .named(Self.missingGroup))
            if try await known > 0, try await unknown == 0 {
                var seen = Set<String>()
                return names.filter { seen.insert($0).inserted }.map { .named($0) }
            }
        }
        let total = try await liveCount(in: .all)
        return await withTaskGroup(of: (LiveChannelGroup.Category, Int).self) { group in
            for category in LiveChannelGroup.Category.allCases {
                group.addTask { (category, (try? await self.liveCount(in: .category(category))) ?? 0) }
            }
            var counts: [LiveChannelGroup.Category: Int] = [:]
            for await (category, count) in group { counts[category] = count }
            return LiveChannelGroup.Category.allCases.filter { (1..<max(1, total)).contains(counts[$0] ?? 0) }.map { .category($0) }
        }
    }

    /// A name no provider uses, to see if the server filters by names at all.
    private static let missingGroup = "navigator-no-such-group"

    private func liveGenres() async throws -> [LiveRows.Row] {
        let request = Request<LiveRows>(path: "/Genres", query: [("userId", session.userID), ("includeItemTypes", "TvChannel")])
        let rows = try await client.send(request).value.items ?? []
        liveGroupMemory.keep(rows)
        return rows
    }

    /// The channel list's filter for a group.
    // a server splits the names it gets at each "|", so a group called
    // "24/7 | A-D" is only found by its ID. The last group opens at launch,
    // before the list of groups has come, so the ID may need its own request.
    private func filter(for group: LiveChannelGroup) async throws -> [(String, String?)] {
        guard case let .named(name) = group, name.contains("|") else { return group.query }
        if liveGroupMemory.id(of: name) == nil { _ = try await liveGenres() }
        return liveGroupMemory.id(of: name).map { [("genreIds", $0)] } ?? group.query
    }

    private func liveCount(in group: LiveChannelGroup) async throws -> Int {
        try await liveChannels(in: group, startIndex: 0, limit: 1).total
    }

    public func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage {
        let filter = try await filter(for: group)
        let request = Request<LiveRows>(path: "/LiveTv/Channels", query: [
            ("userId", session.userID),
            ("startIndex", String(startIndex)),
            ("limit", String(limit)),
            ("enableUserData", "true"),
            // a row can then say what is on before its schedule arrives.
            ("addCurrentProgram", "true"),
            // a playlist server keeps the provider's group here, for the hidden ones.
            ("fields", "Genres"),
        ] + filter)
        let reply = try await client.send(request).value
        let channels = (reply.items ?? []).compactMap(\.channel)
        let read = reply.items?.count ?? 0
        return LiveChannelPage(channels: channels, total: reply.total ?? startIndex + read, read: read)
    }

    public func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram] {
        guard !channelIDs.isEmpty else { return [] }
        // everything that airs at some point between the two times.
        let query: [(String, String?)] = [
            ("userId", session.userID),
            ("channelIds", channelIDs.joined(separator: ",")),
            ("minEndDate", from.formatted(.iso8601)),
            ("maxStartDate", to.formatted(.iso8601)),
            ("sortBy", "StartDate"),
            ("fields", "Overview"),
            ("enableImages", "false"),
            ("enableUserData", "false"),
            ("enableTotalRecordCount", "true"),
            ("limit", "2000"),
        ]
        var rows: [LiveRows.Row] = []
        // a server can cut a long answer. sorted by start, what a cut one lacks
        // is the latest programs of every channel.
        for _ in 0..<20 {
            let request = Request<LiveRows>(path: "/LiveTv/Programs", query: query + [("startIndex", String(rows.count))])
            // whole days of many channels can take a server a while.
            let reply = try await client.send(request) { $0.timeoutInterval = 30 }.value
            rows += reply.items ?? []
            if reply.items?.isEmpty != false || rows.count >= reply.total ?? 0 { break }
        }
        return rows.compactMap(\.program)
    }

    public func savedLiveChannels(in group: LiveChannelGroup) async -> [LiveChannel] {
        await StartupCache.shared.liveChannels(in: group, scope: .init(session: session))
    }

    public func saveLiveChannels(_ channels: [LiveChannel], in group: LiveChannelGroup) async {
        // a failed save only means the next launch waits for the server again.
        try? await StartupCache.shared.saveLiveChannels(channels, in: group, scope: .init(session: session))
    }

    public func setLiveFavorite(_ favorite: Bool, channelID: String) async throws {
        _ = try await setFavorite(favorite, itemID: channelID)
    }

    /// Channels whose name matches, in the server's order.
    // the channel list has no search of its own; the item search covers channels.
    public func searchLiveChannels(_ term: String) async throws -> [LiveChannel] {
        let request = Request<LiveRows>(path: "/Items", query: [
            ("userId", session.userID),
            ("searchTerm", term),
            ("includeItemTypes", "TvChannel"),
            ("recursive", "true"),
            ("fields", "Genres"),
            // the server's own order is not by match, so the best ones can be far down.
            ("limit", "500"),
            ("enableTotalRecordCount", "false"),
        ])
        return (try await client.send(request).value.items ?? []).compactMap(\.channel)
    }

    /// Programs by name. A plain server searches its whole guide; AIOStreams
    /// has no such search and answers with an empty list.
    public func searchLivePrograms(_ term: String) async throws -> [LiveProgram] {
        let request = Request<LiveRows>(path: "/Items", query: [
            ("userId", session.userID),
            ("searchTerm", term),
            ("includeItemTypes", "LiveTvProgram"),
            ("recursive", "true"),
            ("fields", "Overview"),
            ("enableImages", "false"),
            ("enableUserData", "false"),
            // it has what is over too, and says nothing about the order.
            ("limit", "200"),
            ("enableTotalRecordCount", "false"),
        ])
        return (try await client.send(request).value.items ?? []).compactMap(\.program)
    }

    /// The provider behind a channel. AIOStreams names it on the stream; a
    /// plain server can only say what the stream is called.
    public func liveOrigin(channelID: String) async throws -> LiveOrigin? {
        let request = Request<LiveSources>(path: "/Items/\(channelID)/PlaybackInfo", query: [("userId", session.userID)])
        return try await client.send(request).value.origin
    }

    // MARK: Playback

    /// Asks the server how to open a channel. It may open a tuner, which
    /// `closeLive(_:)` gives back.
    public func livePlayback(channelID: String, client playerClient: PlaybackClient) async throws -> LivePlayback {
        var body = Self.playbackInfoRequest(client: playerClient, userID: session.userID, streamingQuality: .original)
        body.isAutoOpenLiveStream = true
        let info = try await client.send(Paths.getPostedPlaybackInfo(itemID: channelID, body)) {
            $0.timeoutInterval = Self.playbackInfoTimeout
        }.value
        let sources = info.mediaSources ?? []
        let streams = Self.liveStreams(sources, server: session.server, channelID: channelID, authorization: authorizationHeader)
        guard !streams.isEmpty else { throw ServiceError.noPlayableSource }
        return LivePlayback(streams: streams, liveStreamID: sources.lazy.compactMap(\.liveStreamID).first)
    }

    /// Gives the server's tuner back.
    public func closeLive(_ playback: LivePlayback) async {
        guard let id = playback.liveStreamID else { return }
        _ = try? await client.send(Paths.closeLiveStream(liveStreamID: id))
    }

    /// The addresses to try for a channel, best first: each source's own
    /// stream, then the server's copies of them.
    static func liveStreams(_ sources: [MediaSourceInfo], server: URL, channelID: String, authorization: String) -> [LiveStream] {
        var direct: [LiveStream] = []
        var fallback: [LiveStream] = []
        for source in sources {
            if source.isSupportsDirectPlay != false, let path = source.path, let url = URL(string: path),
               let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme) {
                if let range = path.range(of: "/LiveTv/LiveStreamFiles/", options: .caseInsensitive) {
                    // the server shares its tuner's stream at an address only it can reach, such as 127.0.0.1.
                    if let shared = URL(string: server.absoluteString + path[range.lowerBound...]) {
                        direct.append(LiveStream(url: shared, headers: ["Authorization": authorization]))
                    }
                } else if source.isRemote != false {
                    direct.append(LiveStream(url: url, headers: source.requiredHTTPHeaders ?? [:]))
                }
            }
            if let path = source.transcodingURL, let url = URL(string: server.absoluteString + path) {
                fallback.append(LiveStream(url: url, isConverted: true))
            }
        }
        var seen = Set<URL>()
        return (direct + fallback).filter { seen.insert($0.url).inserted }
    }
}
