import Foundation

/// A TV channel on the server.
public struct LiveChannel: Identifiable, Hashable, Sendable {
    public let id: String
    public var name: String
    public var number: String?
    public var logo: ImageRef?
    public var isFavorite: Bool
    /// What is on, when the reply that made the channel asked for it.
    public var current: LiveProgram?
    /// The provider's group the channel is in.
    public var group: String?

    public init(id: String, name: String, number: String? = nil, logo: ImageRef? = nil, isFavorite: Bool = false, current: LiveProgram? = nil,
                group: String? = nil) {
        self.id = id
        self.name = name
        self.number = number
        self.logo = logo
        self.isFavorite = isFavorite
        self.current = current
        self.group = group
    }

    func isIn(_ groups: Set<String>) -> Bool { group.map(groups.contains) ?? false }
}

extension [LiveChannel] {
    /// Names that start with the search, then names with a word that does,
    /// then the rest. Each part keeps its order.
    // "tsn" is also inside "Sportsnet", which must not come before TSN.
    func bestMatches(for term: String) -> [LiveChannel] {
        func words(_ text: String) -> String {
            text.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: nil)
                .split { !$0.isLetter && !$0.isNumber }
                .joined(separator: " ")
        }
        let wanted = words(term)
        guard !wanted.isEmpty else { return self }
        var parts: [[LiveChannel]] = [[], [], []]
        for channel in self {
            let name = words(channel.name)
            parts[name.hasPrefix(wanted) ? 0 : name.contains(" " + wanted) ? 1 : 2].append(channel)
        }
        return parts.flatMap { $0 }
    }
}

/// One program in a channel's schedule.
public struct LiveProgram: Identifiable, Hashable, Sendable {
    public let id: String
    public let channelID: String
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

    public init(channels: [LiveChannel], total: Int) {
        self.channels = channels
        self.total = total
    }
}

/// One way to open a channel. A channel can have several, best first.
// never log the url: a provider puts the account's name and password in it.
public struct LiveStream: Hashable, Sendable {
    public var url: URL
    public var headers: [String: String]

    public init(url: URL, headers: [String: String] = [:]) {
        self.url = url
        self.headers = headers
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
    func setLiveFavorite(_ favorite: Bool, channelID: String) async throws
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
