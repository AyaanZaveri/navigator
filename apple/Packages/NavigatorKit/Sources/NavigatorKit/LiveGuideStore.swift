import Foundation
import Observation

/// One group's channels and their schedules. A provider can list more than
/// ten thousand channels, so the rows on screen load first, then the ones a
/// scroll will reach. The names of the rest follow one page at a time, so a
/// long scroll meets no empty rows.
@MainActor
@Observable
public final class LiveGuideStore {
    public enum Phase: Equatable, Sendable {
        case loading, loaded, failed
    }

    /// Channels in the first request, which only has to fill the screen.
    public static let opening = 60
    /// Channels in every later request. A page this long is about 50 kB.
    public static let pageSize = 500
    /// The same while groups are hidden. The list is then read from the start,
    /// and the channels to show can be at its end, so fewer requests matter more.
    public static let hidingPageSize = 5000
    /// Channels asked for in one schedule request.
    static let scheduleBatch = 60
    /// Rows to load schedules for beyond the ones on screen, the way the list moves.
    static let ahead = 60
    static let behind = 20
    /// Requests at one time. The next one goes to the rows on screen by then,
    /// so a fling does not leave a queue of rows it only passed.
    private static let requestLimit = 3

    public let group: LiveChannelGroup
    public private(set) var phase = Phase.loading
    /// How many channels the group has. Nil until the first page arrives.
    public private(set) var total: Int?
    private var pages: [Int: [LiveChannel]] = [:]
    private var programs: [String: [LiveProgram]] = [:]
    /// The schedule chunks each channel has.
    private var loadedChunks: [String: Set<Int>] = [:]

    @ObservationIgnored private let source: any LiveTVSource
    @ObservationIgnored private let opening: Int
    @ObservationIgnored private let pageSize: Int
    /// The pages that have all their channels. The first one starts with a few.
    @ObservationIgnored private var fullPages: Set<Int> = []
    @ObservationIgnored private var pagesInFlight: Set<Int> = []
    @ObservationIgnored private var schedulesInFlight: Set<ScheduleKey> = []
    @ObservationIgnored private var scheduleRequests = 0
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var retryTask: Task<Void, Never>?
    @ObservationIgnored private var movesUp = false
    /// Favorites changed here, for a page that was already on its way.
    @ObservationIgnored private var changedFavorites: [String: Bool] = [:]
    /// A reload makes answers to older requests stale.
    @ObservationIgnored private var generation = 0
    /// Groups left out of the list. No server can leave out a group, so the
    /// store reads the pages in order and keeps the other channels.
    @ObservationIgnored private let hidden: Set<String>
    @ObservationIgnored private var kept: [LiveChannel] = []
    /// The next page to read for `kept`. Nil when all are in.
    @ObservationIgnored private var unread: Int?
    /// A reload reads from the start, and the old rows stay until it is as far.
    @ObservationIgnored private var catchesUp = false
    @ObservationIgnored private var shown: (rows: Range<Int>, from: Date, to: Date)?

    private struct ScheduleKey: Hashable {
        let channelID: String
        let chunk: Int
    }

    public init(group: LiveChannelGroup, source: any LiveTVSource, hidden: Set<String> = [], opening: Int = LiveGuideStore.opening,
                pageSize: Int? = nil) {
        let pageSize = pageSize ?? (hidden.isEmpty ? Self.pageSize : Self.hidingPageSize)
        self.group = group
        self.hidden = hidden
        self.source = source
        self.opening = min(opening, pageSize)
        self.pageSize = pageSize
    }

    public func channel(at index: Int) -> LiveChannel? {
        guard index >= 0, let page = pages[index / pageSize], index % pageSize < page.count else { return nil }
        return page[index % pageSize]
    }

    /// The row for a channel between two times.
    public func blocks(for channel: LiveChannel, from: Date, to: Date) -> [LiveGuideBlock] {
        LiveGuideTimeline.blocks(channelID: channel.id, programs: programs[channel.id] ?? [],
                                 loaded: loadedChunks[channel.id] ?? [], from: from, to: to)
    }

    public func program(on channelID: String, at date: Date) -> LiveProgram? {
        programs[channelID]?.first { $0.isAiring(at: date) }
    }

    /// The loaded channels around a row, in order and without holes, for
    /// the player's channel up and down. Each carries what the guide knows is
    /// on it now, so the player can name the program before it asks the server.
    public func lineup(around index: Int, reach: Int = 200, now: Date = .now) -> [LiveChannel] {
        guard let channel = channel(at: index) else { return [] }
        var lineup = [channel]
        for step in 1...reach {
            guard let next = self.channel(at: index + step) else { break }
            lineup.append(next)
        }
        var before: [LiveChannel] = []
        for step in 1...reach {
            guard let previous = self.channel(at: index - step) else { break }
            before.append(previous)
        }
        return (before.reversed() + lineup).map { channel in
            guard let airing = program(on: channel.id, at: now) else { return channel }
            var channel = channel
            channel.current = airing
            return channel
        }
    }

    /// Loads the first channels. Does nothing once they are there.
    public func start() async {
        guard total == nil, !pagesInFlight.contains(0) else { return }
        phase = .loading
        await loadPage(0, limit: opening)
    }

    /// Loads the group again and keeps the old rows until the answer.
    public func reload() async {
        generation += 1
        let mine = generation
        retryTask?.cancel()
        retryTask = nil
        failures = 0
        pagesInFlight = []
        schedulesInFlight = []
        scheduleRequests = 0
        if total == nil { phase = .loading }
        do {
            let page = try await source.liveChannels(in: group, startIndex: 0, limit: pageSize)
            guard mine == generation else { return }
            if hidden.isEmpty { pages = [:] }
            catchesUp = !hidden.isEmpty
            programs = [:]
            loadedChunks = [:]
            fullPages = []
            changedFavorites = [:]
            take(page, page: 0, limit: pageSize)
            loadNext()
        } catch {
            guard mine == generation, !Task.isCancelled, total == nil else { return }
            phase = .failed
        }
    }

    /// Loads what the rows and times on screen lack, then what is near them.
    // no wait for the scroll to rest: a finger that keeps moving would never
    // load a row. the request limit is what keeps a fling cheap.
    public func show(rows: Range<Int>, from: Date, to: Date) {
        if let shown, shown.rows.lowerBound != rows.lowerBound { movesUp = rows.lowerBound < shown.rows.lowerBound }
        shown = (rows, from, to)
        loadNext()
    }

    /// A favorite changed somewhere else.
    func setFavorite(_ favorite: Bool, channelID: String) {
        changedFavorites[channelID] = favorite
        for (number, page) in pages {
            for (index, channel) in page.enumerated() where channel.id == channelID { pages[number]?[index].isFavorite = favorite }
        }
        for index in kept.indices where kept[index].id == channelID { kept[index].isFavorite = favorite }
    }

    // MARK: Loading

    /// Sends the most useful requests the limit allows. Each answer calls it again.
    private func loadNext() {
        guard let total, retryTask == nil else { return }
        if let unread, pagesInFlight.isEmpty {
            pagesInFlight.insert(unread)
            Task { [weak self] in await self?.loadPage(unread, limit: self?.pageSize ?? 0) }
        }
        guard total > 0 else { return }
        let rows = (shown?.rows ?? 0..<0).clamped(to: 0..<total)
        while hidden.isEmpty, pagesInFlight.count < Self.requestLimit, let page = nextPage(rows: rows, total: total) {
            pagesInFlight.insert(page)
            Task { [weak self] in await self?.loadPage(page, limit: self?.pageSize ?? 0) }
        }
        guard let shown, !rows.isEmpty else { return }
        for chunk in LiveGuideTimeline.chunks(from: shown.from, to: shown.to) {
            while scheduleRequests < Self.requestLimit {
                let ids = missingSchedules(rows: rows, total: total, chunk: chunk)
                guard !ids.isEmpty else { break }
                scheduleRequests += 1
                schedulesInFlight.formUnion(ids.map { ScheduleKey(channelID: $0, chunk: chunk) })
                Task { [weak self] in await self?.loadSchedule(ids, chunk: chunk) }
            }
        }
    }

    /// The page on screen, then the one the list moves to, then the nearest of the rest.
    private func nextPage(rows: Range<Int>, total: Int) -> Int? {
        let last = (total - 1) / pageSize
        func isMissing(_ page: Int) -> Bool { (0...last).contains(page) && !fullPages.contains(page) && !pagesInFlight.contains(page) }
        let first = rows.lowerBound / pageSize, end = max(first, (rows.upperBound - 1) / pageSize)
        if let page = (first...end).first(where: isMissing) { return page }
        // everything else takes turns, so it never holds up the rows on screen.
        guard pagesInFlight.isEmpty else { return nil }
        for step in 1...(last + 1) {
            let next = movesUp ? [first - step, end + step] : [end + step, first - step]
            if let page = next.first(where: isMissing) { return page }
        }
        return nil
    }

    /// One request's worth of channels without a schedule, the ones on screen
    /// first. Empty while the list is far from a row that needs one, so a slow
    /// scroll sends a full request now and then, and not a small one per row.
    private func missingSchedules(rows: Range<Int>, total: Int, chunk: Int) -> [String] {
        let below = rows.upperBound..<min(total, rows.upperBound + (movesUp ? Self.behind : Self.ahead))
        let above = max(0, rows.lowerBound - (movesUp ? Self.ahead : Self.behind))..<rows.lowerBound
        let order = movesUp ? Array(rows) + above.reversed() + below : Array(rows) + below + above.reversed()
        var ids: [String] = []
        var isUrgent = false
        for (place, index) in order.enumerated() where ids.count < Self.scheduleBatch {
            guard let id = channel(at: index)?.id, loadedChunks[id]?.contains(chunk) != true,
                  !schedulesInFlight.contains(ScheduleKey(channelID: id, chunk: chunk)) else { continue }
            ids.append(id)
            if place < rows.count + Self.ahead / 2 { isUrgent = true }
        }
        return isUrgent ? ids : []
    }

    private func loadPage(_ page: Int, limit: Int) async {
        pagesInFlight.insert(page)
        let mine = generation
        do {
            let answer = try await source.liveChannels(in: group, startIndex: page * pageSize, limit: limit)
            guard mine == generation else { return }
            pagesInFlight.remove(page)
            failures = 0
            take(answer, page: page, limit: limit)
            loadNext()
        } catch {
            guard mine == generation else { return }
            pagesInFlight.remove(page)
            if total == nil {
                if !Task.isCancelled { phase = .failed }
            } else {
                retryLater()
            }
        }
    }

    private func take(_ answer: LiveChannelPage, page: Int, limit: Int) {
        // the reply often says what is on now, so a row has its program at once.
        var next = programs
        let channels = answer.channels.map { channel in
            var channel = channel
            if let favorite = changedFavorites[channel.id] { channel.isFavorite = favorite }
            if let current = channel.current, next[channel.id] == nil { next[channel.id] = [current] }
            channel.current = nil
            return channel
        }
        programs = next
        guard hidden.isEmpty else { return keep(channels, page: page, limit: limit, total: answer.total) }
        pages[page] = channels
        if limit >= pageSize || answer.total <= limit { fullPages.insert(page) }
        total = answer.total
        phase = .loaded
    }

    /// Adds a page's channels that are not hidden to the end of the list, so
    /// no row moves while the list is read.
    private func keep(_ channels: [LiveChannel], page: Int, limit: Int, total serverTotal: Int) {
        if page == 0 { kept = [] }
        kept += channels.filter { !$0.isIn(hidden) }
        // the opening page is only its first few, so it is read again in full.
        let read = limit >= pageSize ? page + 1 : 0
        unread = (limit >= pageSize ? read * pageSize : limit) < serverTotal ? read : nil
        if catchesUp, unread != nil, kept.count < total ?? 0 { return }
        catchesUp = false
        pages = Dictionary(uniqueKeysWithValues: stride(from: 0, to: kept.count, by: pageSize).map {
            ($0 / pageSize, Array(kept[$0..<min(kept.count, $0 + pageSize)]))
        })
        total = kept.count
        phase = kept.isEmpty && unread != nil ? .loading : .loaded
    }

    private func loadSchedule(_ ids: [String], chunk: Int) async {
        let mine = generation
        let times = LiveGuideTimeline.interval(ofChunk: chunk)
        let found = try? await source.livePrograms(channelIDs: ids, from: times.start, to: times.end)
        guard mine == generation else { return }
        scheduleRequests -= 1
        schedulesInFlight.subtract(ids.map { ScheduleKey(channelID: $0, chunk: chunk) })
        // a failed request stays unloaded, so a later one asks again.
        guard let found else { return retryLater() }
        failures = 0
        var nextPrograms = programs
        for (id, new) in Dictionary(grouping: found, by: \.channelID) {
            // a program that crosses two chunks comes with both. the new copy
            // wins, since the one from the channel list has no description.
            var seen = Set<String>()
            nextPrograms[id] = (new + (nextPrograms[id] ?? [])).filter { seen.insert($0.id).inserted }.sorted { $0.start < $1.start }
        }
        programs = nextPrograms
        var nextLoaded = loadedChunks
        for id in ids { nextLoaded[id, default: []].insert(chunk) }
        loadedChunks = nextLoaded
        loadNext()
    }

    /// Rests after a failure, longer each time, so a server in trouble is not asked in a loop.
    private func retryLater() {
        guard retryTask == nil else { return }
        failures += 1
        let wait = min(30, 2 << min(failures, 4))
        retryTask = Task { [weak self] in
            guard (try? await Task.sleep(for: .seconds(wait))) != nil else { return }
            self?.retryTask = nil
            self?.loadNext()
        }
    }
}
