import Foundation

/// A TV channel. Providers list the same channel many times, once per
/// picture size and once per provider, so one channel can stand for several
/// of the server's: the first one, and its `copies`.
public struct LiveChannel: Identifiable, Hashable, Sendable {
    public let id: String
    /// What the app calls it.
    public var name: String
    /// The provider's own name for it, with its marks: "CA | Maple Pulse 31 (MP31) [HD]".
    public let serverName: String
    /// The server's name without the marks.
    let plainName: String
    /// The same for every copy of a channel. See `ChannelIdentity`.
    public let identity: String
    /// What the server's name says about the picture.
    public let quality: ChannelQuality
    public var number: String?
    public var logo: ImageRef?
    public var isFavorite: Bool
    /// What is on, when the reply that made the channel asked for it.
    public var current: LiveProgram? { didSet { if current != nil { airs = true } } }
    /// The provider's group the channel is in.
    public var group: String?
    /// The server has guide data for it.
    var airs: Bool
    /// The channel in IPTV-EPG's guide, unless the server is the only source.
    public internal(set) var listing: EPGListing?
    /// The server's other channels that show the same thing.
    public internal(set) var copies: [LiveChannel] = []
    /// The game that this one stands for, with every channel that has it.
    public internal(set) var game: LiveGame?

    public init(id: String, name: String, number: String? = nil, logo: ImageRef? = nil, isFavorite: Bool = false, current: LiveProgram? = nil,
                group: String? = nil) {
        let parsed = ChannelIdentity(name, group: group)
        self.init(id: id, serverName: name, plainName: parsed.title, identity: parsed.key ?? "id:\(id)", quality: parsed.quality,
                  number: number, logo: logo, isFavorite: isFavorite, group: group, airs: current != nil)
        self.current = current
    }

    /// For a channel whose name was read before.
    init(id: String, serverName: String, plainName: String, identity: String, quality: ChannelQuality, number: String?, logo: ImageRef?,
         isFavorite: Bool, group: String?, airs: Bool) {
        self.id = id
        name = serverName
        self.serverName = serverName
        self.plainName = plainName
        self.identity = identity
        self.quality = quality
        self.number = number
        self.logo = logo
        self.isFavorite = isFavorite
        self.group = group
        self.airs = airs
    }

    /// Every one of the server's channels behind this one, in the server's order.
    public var versions: [LiveChannel] {
        guard !copies.isEmpty else { return [self] }
        var first = self
        first.copies = []
        return [first] + copies
    }

    /// The versions in the order to try them in.
    public var bestFirst: [LiveChannel] {
        versions.enumerated().sorted { ($1.element.quality.rank, $0.offset) < ($0.element.quality.rank, $1.offset) }.map(\.element)
    }

    /// The server's pictures of it, one for each file. A copy can have one where the first is dead.
    public var logos: [ImageRef] {
        // The tile key needs these on every draw. Stop at the third file without copying the whole list.
        var images: [ImageRef] = []
        if let logo { images.append(logo) }
        for copy in copies {
            guard let image = copy.logo, !images.contains(where: { $0.tag == image.tag }) else { continue }
            images.append(image)
            if images.count == 3 { break }
        }
        return images
    }

    /// The viewer marked this one or a copy.
    public var hasFavorite: Bool { isFavorite || copies.contains(where: \.isFavorite) }

    /// Whether anything knows what is on it, so a title without a program is only late.
    public var hasSchedule: Bool { listing != nil || versions.contains(where: \.airs) }

    /// A feed for one event has both in its name: "NHL 11: 10pm Red Wings @ Kings".
    public var event: (feed: String, name: String)? {
        guard identity.hasPrefix("id:") || serverName.contains(#/(?i) vs\.? | @ |\d ?[ap]m .+ at /#),
              let mark = name.firstRange(of: /\s*[|:]\s+/), mark.lowerBound > name.startIndex, mark.upperBound < name.endIndex else { return nil }
        return (String(name[..<mark.lowerBound]), String(name[mark.upperBound...]))
    }

    /// The country in the server's name for it, as the viewer calls it. Nil for a channel from home.
    public var country: String? { country(in: .current) }

    /// Its name beside another channel with the same one: "VORN · Spain".
    public var nameWithCountry: String { country.map { "\(name) · \($0)" } ?? name }

    /// It is known to be another country's.
    func isAbroad(from home: String?) -> Bool {
        guard !identity.hasPrefix("id:"), let slash = identity.firstIndex(of: "/") else { return false }
        return slash > identity.startIndex && Self.region(identity[..<slash]) != home
    }

    private static func region(_ code: Substring) -> String { ["uk": "GB", "car": "029", "lam": "419"][code] ?? code.uppercased() }

    func country(in locale: Locale) -> String? {
        guard !identity.hasPrefix("id:"), let slash = identity.firstIndex(of: "/") else { return nil }
        let region = Self.region(identity[..<slash])
        guard region != locale.region?.identifier else { return nil }
        return locale.localizedString(forRegionCode: region)
    }

    /// The server's channel to read the schedule of: some copies have none.
    var scheduleID: String { airs ? id : copies.first(where: \.airs)?.id ?? id }

    func isIn(_ groups: Set<String>) -> Bool { group.map(groups.contains) ?? false }
}

/// Folds copies of a channel into the first of them, so no row moves while
/// a list is read.
struct LiveChannelMerger {
    private(set) var rows: [LiveChannel] = []
    private var places: [String: Int] = [:]
    private var ids: Set<String> = []

    init(_ channels: [LiveChannel] = []) {
        for channel in channels { add(channel) }
    }

    /// Adds a channel and returns its row. The same one twice counts once.
    @discardableResult
    mutating func add(_ channel: LiveChannel) -> Int {
        guard let place = places[channel.identity] else {
            places[channel.identity] = rows.count
            ids.formUnion(channel.versions.map(\.id))
            rows.append(channel)
            return rows.count - 1
        }
        for copy in channel.versions where ids.insert(copy.id).inserted {
            rows[place].copies.append(copy)
            rows[place].logo = rows[place].logo ?? copy.logo
            // one provider writes "HARBOR LIFE" and the next "Harbor Life".
            if rows[place].listing == nil, copy.listing != nil || (Self.shouts(rows[place].name) && !Self.shouts(copy.name)) {
                rows[place].listing = copy.listing
                rows[place].name = copy.name
            }
        }
        return place
    }

    func row(of identity: String) -> LiveChannel? { places[identity].map { rows[$0] } }

    /// Changes every copy of one of the server's channels.
    mutating func setFavorite(_ favorite: Bool, channelID: String) {
        for index in rows.indices {
            if rows[index].id == channelID { rows[index].isFavorite = favorite }
            for copy in rows[index].copies.indices where rows[index].copies[copy].id == channelID { rows[index].copies[copy].isFavorite = favorite }
        }
    }

    /// A word of capitals only that is too long for initials.
    private static func shouts(_ name: String) -> Bool {
        name == name.uppercased() && name.split(separator: " ").contains { $0.filter(\.isLetter).count > 4 }
    }
}

/// One program in a channel's schedule.
public struct LiveProgram: Identifiable, Hashable, Codable, Sendable {
    public let id: String
    public var channelID: String
    public var name: String
    public var episodeTitle: String?
    public var overview: String?
    public var start: Date
    public var end: Date

    public init(id: String, channelID: String, name: String, episodeTitle: String? = nil, overview: String? = nil, start: Date, end: Date) {
        self.id = id
        self.channelID = channelID
        self.name = name
        self.episodeTitle = episodeTitle
        self.overview = overview
        self.start = start
        self.end = end
    }

    public func isAiring(at date: Date) -> Bool { start <= date && date < end }
    public func isOver(at date: Date) -> Bool { end <= date }

    static let listedPrefix = "epg:"
    /// It is from IPTV-EPG and not from the server.
    var isListed: Bool { id.hasPrefix(Self.listedPrefix) }

    func on(_ channelID: String) -> LiveProgram {
        var program = self
        program.channelID = channelID
        return program
    }

    /// How much of the program has aired, from 0 to 1.
    public func progress(at date: Date) -> Double {
        let length = end.timeIntervalSince(start)
        guard length > 0 else { return 0 }
        return min(1, max(0, date.timeIntervalSince(start) / length))
    }
}

/// What the guide lists: every channel, the favorites, one of the
/// provider's groups, or the channels airing one kind of program.
public enum LiveChannelGroup: Hashable, Sendable, Identifiable {
    case all
    case favorites
    /// A provider's own group, such as "NETWORK TV".
    case named(String)
    case category(Category)

    public enum Category: String, CaseIterable, Sendable {
        case news, sports, movies, kids

        public var label: String {
            switch self {
            case .news: "News"
            case .sports: "Sports"
            case .movies: "Movies"
            case .kids: "Kids"
            }
        }

        /// The channel list's own filter for it.
        var parameter: String {
            switch self {
            case .news: "isNews"
            case .sports: "isSports"
            case .movies: "isMovie"
            case .kids: "isKids"
            }
        }
    }

    /// Stable across launches, so the last group can be saved.
    public var id: String {
        switch self {
        case .all: "all"
        case .favorites: "favorites"
        case let .named(name): "group:\(name)"
        case let .category(category): "category:\(category.rawValue)"
        }
    }

    public var label: String {
        switch self {
        case .all: "All channels"
        case .favorites: "Favorites"
        case let .named(name): name
        case let .category(category): category.label
        }
    }

    var query: [(String, String?)] {
        switch self {
        case .all: []
        case .favorites: [("isFavorite", "true")]
        case let .named(name): [("genres", name)]
        case let .category(category): [(category.parameter, "true")]
        }
    }
}

public struct LiveChannelPage: Sendable {
    public var channels: [LiveChannel]
    public var total: Int
    /// How far the server's answer went. One without a name is not in `channels`.
    public var read: Int

    public init(channels: [LiveChannel], total: Int, read: Int? = nil) {
        self.channels = channels
        self.total = total
        self.read = read ?? channels.count
    }
}

/// One way to open a channel. A channel can have several, best first.
// never log the url: a provider puts the account's name and password in it.
public struct LiveStream: Hashable, Sendable {
    public var url: URL
    public var headers: [String: String]
    /// The server makes this stream itself, so its picture is not the channel's own.
    public var isConverted: Bool

    public init(url: URL, headers: [String: String] = [:], isConverted: Bool = false) {
        self.url = url
        self.headers = headers
        self.isConverted = isConverted
    }

    public var isPlaylist: Bool { url.pathExtension.lowercased() == "m3u8" }
}

/// Where a channel's stream comes from, as far as the server says.
public struct LiveOrigin: Hashable, Sendable {
    public var name: String
    /// The name of the provider, not only of this one stream.
    public var isProvider: Bool

    public init(name: String, isProvider: Bool) {
        self.name = name
        self.isProvider = isProvider
    }
}

public struct LivePlayback: Sendable {
    public var streams: [LiveStream]
    /// Set when the server holds a tuner open until the player closes it.
    public var liveStreamID: String?

    public init(streams: [LiveStream], liveStreamID: String? = nil) {
        self.streams = streams
        self.liveStreamID = liveStreamID
    }
}

/// The live TV calls the guide and player make, so tests can stand in for
/// the server.
public protocol LiveTVSource: Sendable {
    func hasLiveTV() async throws -> Bool
    func liveGroups() async throws -> [LiveChannelGroup]
    func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage
    func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram]
    /// The same for channels with copies: the programs name the channel itself.
    func livePrograms(for channels: [LiveChannel], from: Date, to: Date) async throws -> [LiveProgram]
    /// The channels as the app calls them.
    func named(_ channels: [LiveChannel]) async -> [LiveChannel]
    func setLiveFavorite(_ favorite: Bool, channelID: String) async throws
    func searchLiveChannels(_ term: String) async throws -> [LiveChannel]
    /// The programs the server finds by name. Many servers find none.
    func searchLivePrograms(_ term: String) async throws -> [LiveProgram]
    /// The provider behind a channel, when the server says.
    func liveOrigin(channelID: String) async throws -> LiveOrigin?
    /// The first channels the group had the last time, to show until the server answers.
    func savedLiveChannels(in group: LiveChannelGroup) async -> [LiveChannel]
    func saveLiveChannels(_ channels: [LiveChannel], in group: LiveChannelGroup) async
}

extension LiveTVSource {
    public func livePrograms(for channels: [LiveChannel], from: Date, to: Date) async throws -> [LiveProgram] {
        let ids = Dictionary(channels.map { ($0.scheduleID, $0.id) }, uniquingKeysWith: { first, _ in first })
        return try await livePrograms(channelIDs: channels.map(\.scheduleID), from: from, to: to).map { $0.on(ids[$0.channelID] ?? $0.channelID) }
    }

    public func named(_ channels: [LiveChannel]) async -> [LiveChannel] { channels }
    public func searchLiveChannels(_ term: String) async throws -> [LiveChannel] { [] }
    public func searchLivePrograms(_ term: String) async throws -> [LiveProgram] { [] }
    public func liveOrigin(channelID: String) async throws -> LiveOrigin? { nil }
    public func savedLiveChannels(in group: LiveChannelGroup) async -> [LiveChannel] { [] }
    public func saveLiveChannels(_ channels: [LiveChannel], in group: LiveChannelGroup) async {}
}

/// A channel as the server listed it, for the next launch.
// the name is read again when it comes back, so a better reader of names needs no new file.
private struct SavedLiveChannel: Codable, Sendable {
    let id: String
    let name: String
    let number: String?
    let logo: ImageRef?
    let isFavorite: Bool
    let group: String?
    let airs: Bool
    let current: LiveProgram?

    init(_ channel: LiveChannel) {
        id = channel.id
        name = channel.serverName
        number = channel.number
        logo = channel.logo
        isFavorite = channel.isFavorite
        group = channel.group
        airs = channel.airs
        current = channel.current
    }

    var channel: LiveChannel {
        var channel = LiveChannel(id: id, name: name, number: number, logo: logo, isFavorite: isFavorite, current: current, group: group)
        channel.airs = airs
        return channel
    }
}

public extension StartupCache {
    func liveChannels(in group: LiveChannelGroup, scope: Scope, now: Date = .now) -> [LiveChannel] {
        let saved: [SavedLiveChannel]? = screen("live.\(group.id)", scope: scope, now: now)
        return saved?.map(\.channel) ?? []
    }

    func saveLiveChannels(_ channels: [LiveChannel], in group: LiveChannelGroup, scope: Scope, now: Date = .now) throws {
        try saveScreen(channels.map(SavedLiveChannel.init), "live.\(group.id)", scope: scope, now: now)
    }
}

// MARK: Guide layout

/// One cell of a channel's row in the guide.
public struct LiveGuideBlock: Identifiable, Hashable, Sendable {
    public enum Content: Hashable, Sendable {
        case program(LiveProgram)
        /// The server has no schedule for this time.
        case unknown
        /// The schedule for this time has not arrived.
        case loading
    }

    public let id: String
    public let content: Content
    /// The part of it inside the guide.
    public let start: Date
    public let end: Date

    public var program: LiveProgram? {
        if case let .program(program) = content { return program }
        return nil
    }
}

/// The rules for the guide's time axis, apart from any view.
public enum LiveGuideTimeline {
    /// The time between two labels in the header.
    public static let slot: TimeInterval = 30 * 60
    /// How far ahead the guide goes.
    public static let length: TimeInterval = 24 * 60 * 60
    /// Schedules load this much at a time.
    public static let chunk: TimeInterval = 6 * 60 * 60

    /// The guide starts at the last half hour, so what is on now begins at
    /// the leading edge.
    public static func start(for now: Date) -> Date {
        Date(timeIntervalSince1970: (now.timeIntervalSince1970 / slot).rounded(.down) * slot)
    }

    /// The chunk a time falls in. Counted from 1970, not from the guide's
    /// start, so a chunk stays loaded when the guide moves on.
    public static func chunk(at date: Date) -> Int {
        Int((date.timeIntervalSince1970 / chunk).rounded(.down))
    }

    public static func interval(ofChunk index: Int) -> (start: Date, end: Date) {
        (Date(timeIntervalSince1970: Double(index) * chunk), Date(timeIntervalSince1970: Double(index + 1) * chunk))
    }

    /// The chunks two times span.
    public static func chunks(from start: Date, to end: Date) -> ClosedRange<Int> {
        let first = chunk(at: start)
        // the end itself is outside, so a range ending on a boundary does not load one more chunk.
        return first...max(first, chunk(at: end.addingTimeInterval(-1)))
    }

    /// A channel's row from `start` to `end`, with no holes and no overlaps:
    /// programs clipped to the guide, and filler where there are none.
    /// Providers' schedules often overlap by a few minutes; the earlier
    /// program keeps its time and the later one starts after it.
    public static func blocks(channelID: String, programs: [LiveProgram], loaded: Set<Int>, from start: Date, to end: Date) -> [LiveGuideBlock] {
        var blocks: [LiveGuideBlock] = []
        var cursor = start
        for program in programs where program.end > start && program.start < end {
            let from = max(program.start, cursor)
            let to = min(program.end, end)
            // what is left of an overlapped program is not worth a cell under a minute.
            guard to.timeIntervalSince(from) >= 60 else { continue }
            fill(&blocks, channelID: channelID, loaded: loaded, from: cursor, to: from)
            blocks.append(LiveGuideBlock(id: program.id, content: .program(program), start: from, end: to))
            cursor = to
        }
        fill(&blocks, channelID: channelID, loaded: loaded, from: cursor, to: end)
        return blocks
    }

    /// Fills a hole with one cell per run of loaded or loading chunks.
    private static func fill(_ blocks: inout [LiveGuideBlock], channelID: String, loaded: Set<Int>, from: Date, to: Date) {
        guard to > from else { return }
        var cursor = from
        while cursor < to {
            let isLoaded = loaded.contains(chunk(at: cursor))
            var edge = interval(ofChunk: chunk(at: cursor)).end
            while edge < to, loaded.contains(chunk(at: edge)) == isLoaded { edge = interval(ofChunk: chunk(at: edge)).end }
            let stop = min(edge, to)
            blocks.append(LiveGuideBlock(id: "\(channelID)-\(Int(cursor.timeIntervalSince1970))",
                                         content: isLoaded ? .unknown : .loading, start: cursor, end: stop))
            cursor = stop
        }
    }
}
