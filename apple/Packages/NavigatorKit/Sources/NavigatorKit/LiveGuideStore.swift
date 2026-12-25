import Foundation
import Observation

// parity: browse.live-tv, browse.live-versions
/// One group's channels and their schedules. A provider can list more than
/// ten thousand channels, so the first screen loads first and the rest
/// follows page by page. Copies of a channel share one row, and a copy can be
/// anywhere in the list, so the store reads from the start to the end. A new
/// row only ever goes to the end, so none moves under the viewer.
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
    /// Rows without a channel at the end of a list that is still on its way.
    static let waitingRows = 8
    /// How close to the end of the read rows the viewer is when the store hurries.
    static let hurry = 300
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
    /// How many rows the list has so far. Nil until the first page arrives.
    public private(set) var total: Int?
    /// Counts the changes to `rows`, which the views read through it.
    private var revision = 0
    // changed in place: thousands of rows would be copied for each page if a view watched them.
    @ObservationIgnored private var rows = LiveChannelMerger()
    /// A reload's rows. The old ones stay until these are as many.
    @ObservationIgnored private var incoming = LiveChannelMerger()
    @ObservationIgnored private var isReloading = false
    private var programs: [String: [LiveProgram]] = [:]
    /// The schedule chunks each channel has.
    private var loadedChunks: [String: Set<Int>] = [:]

    @ObservationIgnored private let source: any LiveTVSource
    @ObservationIgnored private let opening: Int
    @ObservationIgnored private let pageSize: Int
    /// How much of the server's list the rows have.
    @ObservationIgnored private var taken = 0
    /// Where the next request starts.
    @ObservationIgnored private var next = 0
    /// What the server says is in its list. Some servers count only a page ahead.
    @ObservationIgnored private var listed = 0
    /// What one answer holds. A server can have a limit of its own, so it is known only after a full request.
    @ObservationIgnored private var step: Int?
    /// Answers that came before the one they follow.
    @ObservationIgnored private var early: [Int: (page: LiveChannelPage, limit: Int)] = [:]
    @ObservationIgnored private var pageRequests = 0
    /// Answers to requests from before this changed do not count.
    @ObservationIgnored private var reading = 0
    /// The names the rows have. Another source makes the ones on their way stale.
    @ObservationIgnored private var naming = 0
    @ObservationIgnored private var schedulesInFlight: Set<ScheduleKey> = []
    @ObservationIgnored private var scheduleRequests = 0
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var retryTask: Task<Void, Never>?
    @ObservationIgnored private var movesUp = false
    /// Favorites changed here, for a page that was already on its way.
    @ObservationIgnored private var changedFavorites: [String: Bool] = [:]
    /// Channels whose programs are from before a reload.
    @ObservationIgnored private var isStale: Set<String> = []
    /// A reload makes answers to older requests stale.
    @ObservationIgnored private var generation = 0
    /// Groups left out of the list. No server can leave out a group.
    @ObservationIgnored private let hidden: Set<String>
    @ObservationIgnored private var shown: (rows: Range<Int>, from: Date, to: Date)?

    private struct ScheduleKey: Hashable {
        let channelID: String
        let chunk: Int
    }

    public init(group: LiveChannelGroup, source: any LiveTVSource, hidden: Set<String> = [], opening: Int = LiveGuideStore.opening,
                pageSize: Int = LiveGuideStore.pageSize) {
        self.group = group
        self.hidden = hidden
        self.source = source
        self.opening = min(opening, pageSize)
        self.pageSize = pageSize
    }

    public func channel(at index: Int) -> LiveChannel? {
        _ = revision
        return rows.rows.indices.contains(index) ? rows.rows[index] : nil
    }

    /// The row that stands for the same channel.
    func row(like identity: String) -> LiveChannel? { rows.row(of: identity) }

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
        guard total == nil, pageRequests == 0 else { return }
        phase = .loading
        next = opening
        await loadPage(0, limit: opening)
    }

    /// Loads the group again and keeps the old rows until the new ones are as many.
    public func reload() async {
        generation += 1
        let mine = generation
        retryTask?.cancel()
        retryTask = nil
        failures = 0
        schedulesInFlight = []
        scheduleRequests = 0
        readAgain(from: 0)
        (incoming, isReloading) = (LiveChannelMerger(), true)
        if total == nil { phase = .loading }
        let size = step ?? pageSize
        // no other page until this one is in.
        pageRequests = Self.requestLimit
        do {
            let page = await named(try await source.liveChannels(in: group, startIndex: 0, limit: size))
            guard mine == generation else { return }
            loadedChunks = [:]
            changedFavorites = [:]
            isStale = Set(programs.keys)
            pageRequests = 0
            next = size
            take(page, limit: size)
            loadNext()
        } catch {
            guard mine == generation else { return }
            isReloading = false
            pageRequests = 0
            // the rows that are here stay. reading again adds only what they lack.
            if total != nil { retryLater() } else if !Task.isCancelled { phase = .failed }
        }
    }

    /// The names or the guide data come from another source, or more of it arrived.
    public func relist() async {
        naming += 1
        let mine = naming
        let versions = rows.rows.flatMap(\.versions)
        let names = Dictionary(await source.named(versions).map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        guard mine == naming else { return }
        // rows that came while the names did have the new names already.
        rows = LiveChannelMerger(rows.rows.flatMap(\.versions).map { channel in
            guard let new = names[channel.id] else { return channel }
            var channel = channel
            channel.name = new.name
            channel.listing = new.listing
            return channel
        })
        revision += 1
        if isReloading { return await reload() }
        // the programs stay on screen until the new ones come.
        generation += 1
        schedulesInFlight = []
        scheduleRequests = 0
        loadedChunks = [:]
        isStale = Set(programs.keys)
        // a page that waits for the one before it still has the old names.
        if !early.isEmpty { readAgain(from: taken) }
        loadNext()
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
        rows.setFavorite(favorite, channelID: channelID)
        incoming.setFavorite(favorite, channelID: channelID)
        revision += 1
    }

    // MARK: Loading

    /// Sends the most useful requests the limit allows. Each answer calls it again.
    private func loadNext() {
        guard let total, retryTask == nil else { return }
        let isNearEnd = (shown?.rows.upperBound ?? 0) + Self.hurry > total
        let limit = step == nil ? 1 : isReloading || isNearEnd ? Self.requestLimit : 1
        while pageRequests < limit, next < listed {
            let start = next
            let size = step ?? pageSize
            next += size
            pageRequests += 1
            Task { [weak self] in await self?.loadPage(start, limit: size) }
        }
        let rows = (shown?.rows ?? 0..<0).clamped(to: 0..<total)
        guard let shown, !rows.isEmpty else { return }
        for chunk in LiveGuideTimeline.chunks(from: shown.from, to: shown.to) {
            while scheduleRequests < Self.requestLimit {
                let channels = missingSchedules(rows: rows, total: total, chunk: chunk)
                guard !channels.isEmpty else { break }
                scheduleRequests += 1
                schedulesInFlight.formUnion(channels.map { ScheduleKey(channelID: $0.id, chunk: chunk) })
                Task { [weak self] in await self?.loadSchedule(channels, chunk: chunk) }
            }
        }
    }

    /// One request's worth of channels without a schedule, the ones on screen
    /// first. Empty while the list is far from a row that needs one, so a slow
    /// scroll sends a full request now and then, and not a small one per row.
    private func missingSchedules(rows: Range<Int>, total: Int, chunk: Int) -> [LiveChannel] {
        let below = rows.upperBound..<min(total, rows.upperBound + (movesUp ? Self.behind : Self.ahead))
        let above = max(0, rows.lowerBound - (movesUp ? Self.ahead : Self.behind))..<rows.lowerBound
        let order = movesUp ? Array(rows) + above.reversed() + below : Array(rows) + below + above.reversed()
        var missing: [LiveChannel] = []
        var isUrgent = false
        for (place, index) in order.enumerated() where missing.count < Self.scheduleBatch {
            guard let channel = channel(at: index), loadedChunks[channel.id]?.contains(chunk) != true,
                  !schedulesInFlight.contains(ScheduleKey(channelID: channel.id, chunk: chunk)) else { continue }
            missing.append(channel)
            if place < rows.count + Self.ahead / 2 { isUrgent = true }
        }
        return isUrgent ? missing : []
    }

    /// Forgets the pages on their way and reads on from here.
    private func readAgain(from start: Int) {
        reading += 1
        early = [:]
        pageRequests = 0
        taken = start
        next = start
    }

    /// The page with the names the app shows.
    private func named(_ page: LiveChannelPage) async -> LiveChannelPage {
        var page = page
        let asked = page.channels
        var mine: Int
        repeat {
            mine = naming
            page.channels = await source.named(asked)
        } while mine != naming
        return page
    }

    private func loadPage(_ start: Int, limit: Int) async {
        let mine = reading
        if start == 0 { pageRequests += 1 }
        do {
            let answer = await named(try await source.liveChannels(in: group, startIndex: start, limit: limit))
            guard mine == reading else { return }
            pageRequests -= 1
            failures = 0
            early[start] = (answer, limit)
            while let (page, limit) = early.removeValue(forKey: taken) { take(page, limit: limit) }
            loadNext()
        } catch {
            guard mine == reading else { return }
            if total == nil {
                pageRequests -= 1
                if !Task.isCancelled { phase = .failed }
            } else {
                readAgain(from: taken)
                retryLater()
            }
        }
    }

    /// Adds a page to the end of the rows.
    private func take(_ answer: LiveChannelPage, limit: Int) {
        let isWhole = answer.read >= limit
        taken += answer.read
        listed = answer.read == 0 ? taken : answer.total
        if taken < listed {
            if !isWhole {
                // the server gives less than it was asked for, so the next page starts sooner.
                readAgain(from: taken)
                step = answer.read
            } else if limit == pageSize {
                step = pageSize
            }
        }
        var list = isReloading ? incoming : rows
        // one owner at a time, or adding a row would copy them all.
        if isReloading { incoming = LiveChannelMerger() } else { rows = LiveChannelMerger() }
        // the reply often says what is on now, so a row has its program at once.
        var known = programs
        var unread = loadedChunks
        for var channel in answer.channels where !channel.isIn(hidden) {
            if let favorite = changedFavorites[channel.id] { channel.isFavorite = favorite }
            let current = channel.current
            channel.current = nil
            let place = list.add(channel)
            let id = list.rows[place].id
            guard let current else { continue }
            if known[id] == nil || isStale.remove(id) != nil { known[id] = [current.on(id)] }
            // the first copy with guide data: what was asked of the ones before it had no answer.
            if id != channel.id, list.rows[place].scheduleID == channel.id { unread[id] = nil }
        }
        programs = known
        if unread != loadedChunks { loadedChunks = unread }
        let isDone = taken >= listed
        if let total, isReloading, !isDone, list.rows.count < total { incoming = list } else {
            rows = list
            isReloading = false
            revision += 1
            total = rows.rows.isEmpty || isDone ? rows.rows.count : rows.rows.count + Self.waitingRows
            phase = rows.rows.isEmpty && !isDone ? .loading : .loaded
        }
    }

    private func loadSchedule(_ channels: [LiveChannel], chunk: Int) async {
        let mine = generation
        let times = LiveGuideTimeline.interval(ofChunk: chunk)
        let found = try? await source.livePrograms(for: channels, from: times.start, to: times.end)
        guard mine == generation else { return }
        scheduleRequests -= 1
        schedulesInFlight.subtract(channels.map { ScheduleKey(channelID: $0.id, chunk: chunk) })
        // a failed request stays unloaded, so a later one asks again.
        guard let found else { return retryLater() }
        failures = 0
        var nextPrograms = programs
        let byChannel = Dictionary(grouping: found, by: \.channelID)
        for channel in channels {
            let new = byChannel[channel.id] ?? []
            // what came before a reload, or from the other source, makes room.
            let isListed = new.first?.isListed
            let old = isStale.remove(channel.id) != nil ? [] : (nextPrograms[channel.id] ?? []).filter { isListed == nil || $0.isListed == isListed }
            // a program that crosses two chunks comes with both. the new copy
            // wins, since the one from the channel list has no description.
            var seen = Set<String>()
            nextPrograms[channel.id] = (new + old).filter { seen.insert($0.id).inserted }.sorted { $0.start < $1.start }
        }
        programs = nextPrograms
        var nextLoaded = loadedChunks
        for channel in channels { nextLoaded[channel.id, default: []].insert(chunk) }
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
