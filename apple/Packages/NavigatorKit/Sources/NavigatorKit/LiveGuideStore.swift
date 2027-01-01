import Foundation
import Get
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
    static let scheduleBatch = 40
    /// Rows to load schedules for beyond the ones on screen, the way the list moves.
    static let ahead = 160
    static let behind = 40
    /// Requests at one time. The next one goes to the rows on screen by then,
    /// so a fling does not leave a queue of rows it only passed.
    private static let requestLimit = 3
    /// The waits, apart so that tests need not take seconds.
    struct Waits {
        /// After one failed request, two, three and so on. The last one repeats.
        var rests: [Duration] = [1, 2, 4, 8, 15, 30].map { .seconds($0) }
        /// How long the rows on screen hold still before another request makes room for them.
        var settle = Duration.milliseconds(150)
        /// After the server says that it gets too many requests.
        var busy = Duration.seconds(5)
    }

    // not the object's address, which the guide of the next letter can get.
    public let id = UUID()
    public let group: LiveChannelGroup
    /// What the viewer looks for, when these are not a group's channels but those of a search.
    @ObservationIgnored let query: LiveQuery?
    public let isSearch: Bool
    /// The search is only in the descriptions of the programs.
    @ObservationIgnored private var readsText = false
    /// The names that several of the channels found have.
    @ObservationIgnored private var sharedNames: Set<String> = []
    /// When the first program that was looked for starts, if nothing is on now.
    @ObservationIgnored public private(set) var opensAt: Date?
    /// The search found programs that start later than those in the rows.
    public private(set) var hasLater = false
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
    /// The rows are those of the last visit, and the first answer takes their place.
    @ObservationIgnored private var showsSaved = false
    private var programs: [String: [LiveProgram]] = [:]
    /// The schedule chunks each channel has. The views draw these and the
    /// programs, so nothing leaves them before a new answer is in.
    private var loadedChunks: [String: Set<Int>] = [:]

    @ObservationIgnored private let source: any LiveTVSource
    /// Search pages only as far as the viewer scrolls. Use the server if its index is cold or disabled.
    @ObservationIgnored var browseIndex: LiveSearchIndex?
    @ObservationIgnored private var indexedPage: (@Sendable (Int, Int) async -> LiveChannelPage)?
    @ObservationIgnored private let opening: Int
    @ObservationIgnored private let pageSize: Int
    @ObservationIgnored var waits = Waits()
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
    /// The schedule requests on their way.
    @ObservationIgnored private var requests: [Int: ScheduleRequest] = [:]
    @ObservationIgnored private var sent = 0
    /// How many requests in a row have failed with a channel in them.
    @ObservationIgnored private var tries: [String: Int] = [:]
    /// The channels of failed requests, until their rest ends.
    @ObservationIgnored private var resting: Set<String> = []
    @ObservationIgnored private var rests: [Int: Task<Void, Never>] = [:]
    /// Set while no request can work: the server is away, or gets too many.
    @ObservationIgnored private var pause: Task<Void, Never>?
    /// How many times in a row the server was away.
    @ObservationIgnored private var absences = 0
    /// Waits for the rows on screen to hold still.
    @ObservationIgnored private var settling: Task<Void, Never>?
    @ObservationIgnored private var pageFailures = 0
    @ObservationIgnored private var pageRetry: Task<Void, Never>?
    @ObservationIgnored private var movesUp = false
    /// Favorites changed here, for a page that was already on its way.
    @ObservationIgnored private var changedFavorites: [String: Bool] = [:]
    /// Channels whose schedule is old. It stays on screen, and loads again.
    @ObservationIgnored private var isStale: Set<String> = []
    /// A reload makes the answer to the one before it stale.
    @ObservationIgnored private var generation = 0
    /// Groups left out of the list. No server can leave out a group.
    @ObservationIgnored let hidden: Set<String>
    /// What the guide before this one knew. A channel in both groups has its programs at once.
    @ObservationIgnored private var earlier: (programs: [String: [LiveProgram]], chunks: [String: Set<Int>])?
    @ObservationIgnored private var shown: (rows: Range<Int>, from: Date)?
    /// When the list was last read from its start.
    @ObservationIgnored private var readAt = Date.now

    private struct ScheduleRequest {
        /// Where the channels were in the list when it was sent.
        let rows: [Int]
        var channels: [LiveChannel]
        let chunks: ClosedRange<Int>
        var task: Task<Void, Never>?
    }

    public init(group: LiveChannelGroup, source: any LiveTVSource, hidden: Set<String> = [], opening: Int = LiveGuideStore.opening,
                pageSize: Int = LiveGuideStore.pageSize, after last: LiveGuideStore? = nil) {
        self.group = group
        query = nil
        isSearch = false
        self.hidden = hidden
        self.source = source
        self.opening = min(opening, pageSize)
        self.pageSize = pageSize
        earlier = last.map { last in (last.programs, last.loadedChunks.filter { !last.isStale.contains($0.key) }) }
    }

    /// A guide of what a search found. Its channels are here already, so only their schedules load.
    init(found results: LiveSearchResults, isWaiting: Bool, source: any LiveTVSource, after last: LiveGuideStore?) {
        group = .all
        query = LiveQuery(results.term)
        isSearch = true
        hidden = []
        self.source = source
        (opening, pageSize) = (Self.opening, Self.pageSize)
        earlier = last.map { last in (last.programs, last.loadedChunks.filter { !last.isStale.contains($0.key) }) }
        add(results, isWaiting: isWaiting)
    }

    /// Takes what else the same search found, at the end.
    func add(_ results: LiveSearchResults, isWaiting: Bool, now: Date = .now) {
        let answer = results.rows(now: now), found = answer.channels, known = earlier
        if rows.rows.isEmpty { (readsText, opensAt) = (!results.hasNames, answer.opensAt) }
        hasLater = answer.hasLater
        sharedNames = results.sharedNames
        take(LiveChannelPage(channels: found, total: taken + found.count), limit: found.count)
        next = taken
        earlier = rows.rows.isEmpty ? known : nil
        if rows.rows.isEmpty, isWaiting { phase = .loading }
        loadNext()
    }

    /// A channel's name, with its country when a search found another of that name.
    public func title(of channel: LiveChannel) -> String { sharedNames.contains(channel.name) ? channel.nameWithCountry : channel.name }

    /// Whether a program is what the viewer looks for.
    public func isMatch(_ program: LiveProgram) -> Bool {
        guard let query else { return false }
        return [program.name, program.episodeTitle, readsText ? program.overview : nil].contains { $0.flatMap { query.fit($0) } != nil }
    }

    public func channel(at index: Int) -> LiveChannel? {
        _ = revision
        return rows.rows.indices.contains(index) ? rows.rows[index] : nil
    }

    /// A playable channel in Search, with the current program from its merged guide row.
    public func searchHit(at index: Int, now: Date = .now) -> LiveSearchHit? {
        guard var channel = channel(at: index) else { return nil }
        channel.current = program(on: channel.id, at: now)
        return LiveSearchHit(channel: channel)
    }

    /// Nearby search rows share one request. Stop asking for schedules when the list leaves.
    public func browse(at index: Int?, now: Date = .now) {
        guard let index else { return setAside() }
        let start = index / Self.scheduleBatch * Self.scheduleBatch
        if let shown, shown.rows.lowerBound == start, LiveGuideTimeline.chunk(at: shown.from) == LiveGuideTimeline.chunk(at: now) { return }
        show(rows: start..<(start + Self.scheduleBatch), from: now)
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

    /// Loads the first channels. Does nothing once they are there. Those of
    /// the last visit show until the server answers.
    public func start() async {
        guard total == nil, pageRequests == 0 else { return }
        readAt = .now
        phase = .loading
        next = opening
        pageRequests = 1
        // side by side, so reading the file adds no wait.
        Task { await showSaved() }
        await loadPage(0, limit: opening)
    }

    /// Puts the last visit's rows in the guide as if a reload was replacing them.
    private func showSaved() async {
        let mine = reading
        let saved = await source.savedLiveChannels(in: group).filter { !$0.isIn(hidden) }
        guard !saved.isEmpty else { return }
        var page = await named(LiveChannelPage(channels: saved, total: 0, read: 0))
        // the server was faster.
        guard mine == reading, total == nil else { return }
        for index in page.channels.indices where page.channels[index].current?.isAiring(at: .now) == false {
            page.channels[index].current = nil
        }
        let known = earlier
        take(page, limit: 0)
        earlier = known
        (isReloading, showsSaved) = (true, true)
        // what was on may have changed, so the server's word replaces it.
        isStale.formUnion(programs.keys.filter { loadedChunks[$0] == nil })
        // a failed first request is tried again under these rows.
        listed = max(listed, 1)
        if pageRequests == 0 {
            next = taken
            retryPages()
        }
        loadNext()
    }

    /// Loads the group again and keeps the old rows until the new ones are as many.
    public func reload() async {
        // the rows of a search are nobody's list.
        if isSearch { return await relist() }
        generation += 1
        indexedPage = nil
        let mine = generation
        readAt = .now
        pageRetry?.cancel()
        pageRetry = nil
        pageFailures = 0
        for rest in rests.values { rest.cancel() }
        rests = [:]
        resting = []
        tries = [:]
        pause?.cancel()
        pause = nil
        absences = 0
        askAgain()
        readAgain(from: 0)
        (incoming, isReloading, showsSaved) = (LiveChannelMerger(), true, false)
        if total == nil { phase = .loading }
        let size = step ?? pageSize
        // no other page until this one is in.
        pageRequests = Self.requestLimit
        // the schedules on screen need not wait for the channels.
        loadNext()
        do {
            let answer = try await source.liveChannels(in: group, startIndex: 0, limit: size)
            let page = await named(answer)
            guard mine == generation else { return }
            remember(answer)
            changedFavorites = [:]
            pageRequests = 0
            next = size
            take(page, limit: size)
            loadNext()
        } catch {
            guard mine == generation else { return }
            isReloading = false
            pageRequests = 0
            // the rows that are here stay. reading again adds only what they lack.
            if total != nil { retryPages() } else if !Task.isCancelled { phase = .failed }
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
        // the first answer is still on its way, and gets the new names when it lands.
        if isReloading, !showsSaved { return await reload() }
        askAgain()
        // a page that waits for the one before it still has the old names.
        if !early.isEmpty { readAgain(from: taken) }
        loadNext()
    }

    /// Loads the schedules that the rows on screen lack, then those near them,
    /// for the whole length of the guide from its start. So a sideways scroll
    /// never has to load.
    // no wait for the scroll to rest: a finger that keeps moving would never
    // load a row. the request limit is what keeps a fling cheap.
    public func show(rows: Range<Int>, from: Date) {
        if let shown, shown.rows != rows {
            if shown.rows.lowerBound != rows.lowerBound { movesUp = rows.lowerBound < shown.rows.lowerBound }
            // the wait for the rows to hold still starts over.
            settling?.cancel()
            settling = nil
        }
        shown = (rows, from)
        loadNext()
    }

    /// The provider can have other channels by now.
    func isOld(after life: Duration) -> Bool { total != nil && Date.now.timeIntervalSince(readAt) >= life / .seconds(1) }

    /// The guide left the screen and may come back. Its channels go on loading,
    /// and no schedule does until it shows its rows again.
    func setAside() { (shown, movesUp) = (nil, false) }

    /// A favorite changed somewhere else.
    func setFavorite(_ favorite: Bool, channelID: String) {
        changedFavorites[channelID] = favorite
        rows.setFavorite(favorite, channelID: channelID)
        incoming.setFavorite(favorite, channelID: channelID)
        revision += 1
    }

    // MARK: Loading

    /// Sends the most useful requests the limits allow. Each answer calls it again.
    private func loadNext() {
        guard let total else { return }
        if pageRetry == nil { loadPages(total: total) }
        loadSchedules(total: total)
    }

    private func loadPages(total: Int) {
        let isNearEnd = (shown?.rows.upperBound ?? 0) + Self.hurry > total
        if browseIndex != nil, !isReloading, !isNearEnd { return }
        let limit = step == nil || browseIndex != nil ? 1 : isReloading || isNearEnd ? Self.requestLimit : 1
        while pageRequests < limit, next < listed {
            let start = next
            let size = step ?? pageSize
            next += size
            pageRequests += 1
            // A refresh can replace this read before the task gets its first turn.
            Task { [weak self, reading] in
                guard let self, self.reading == reading else { return }
                await self.loadPage(start, limit: size)
            }
        }
    }

    private func loadSchedules(total: Int) {
        let screen = screen(total: total)
        guard pause == nil, !screen.isEmpty else { return }
        while requests.count < Self.requestLimit {
            let batch = nextBatch(screen, total: total)
            guard !batch.isEmpty else { return }
            send(batch)
        }
        // every slot is taken. a row on screen that no request has gets one once the rows hold still.
        if settling == nil, passedRequest(screen) != nil, lacksSchedules(screen) {
            settling = later(waits.settle) { store in
                store.settling = nil
                store.makeRoom()
            }
        }
    }

    private func screen(total: Int) -> Range<Int> { (shown?.rows ?? 0..<0).clamped(to: 0..<total) }

    /// One request's worth of channels without a schedule, the ones on screen
    /// first. Empty while the list is far from a row that needs one, so a slow
    /// scroll sends a full request now and then, and not a small one per row.
    private func nextBatch(_ screen: Range<Int>, total: Int) -> [(row: Int, channel: LiveChannel)] {
        let below = Array(screen.upperBound..<min(total, screen.upperBound + (movesUp ? Self.behind : Self.ahead)))
        let above = Array((max(0, screen.lowerBound - (movesUp ? Self.ahead : Self.behind))..<screen.lowerBound).reversed())
        let front = movesUp ? above : below
        let back = movesUp ? below : above
        let wanted = wanted()
        // a request is worth sending for a row less than half way to the end of what is loaded.
        let near = browseIndex == nil ? Array(screen) + front.prefix(Self.ahead / 2) + back.prefix(Self.behind / 2) : Array(screen)
        guard let lead = near.lazy.compactMap(wanted).first else { return [] }
        // channels that failed go on their own, in smaller requests each time,
        // so one bad channel cannot keep the others empty.
        let failed = tries[lead.id, default: 0]
        let most = max(1, Self.scheduleBatch >> min(failed, 6))
        var batch: [(row: Int, channel: LiveChannel)] = []
        for row in Array(screen) + front + back where batch.count < most {
            if let channel = wanted(row), tries[channel.id, default: 0] == failed { batch.append((row, channel)) }
        }
        return batch
    }

    /// Gives a row's channel when it lacks its schedule and can be asked for now.
    private func wanted() -> (Int) -> LiveChannel? {
        let asked = Set(requests.values.flatMap { $0.channels.map(\.id) })
        return { row in
            guard let channel = self.channel(at: row), !asked.contains(channel.id), !self.resting.contains(channel.id),
                  !self.missing(channel.id).isEmpty else { return nil }
            return channel
        }
    }

    private func lacksSchedules(_ rows: Range<Int>) -> Bool {
        let wanted = wanted()
        return rows.contains { wanted($0) != nil }
    }

    /// The chunks of the guide that a channel lacks.
    private func missing(_ channelID: String) -> [Int] {
        guard let from = shown?.from else { return [] }
        let end = browseIndex == nil ? from.addingTimeInterval(LiveGuideTimeline.length) : from
        let chunks = LiveGuideTimeline.chunks(from: from, to: end)
        if isStale.contains(channelID) { return Array(chunks) }
        return chunks.filter { loadedChunks[channelID]?.contains($0) != true }
    }

    private func send(_ batch: [(row: Int, channel: LiveChannel)]) {
        // one request, from the first chunk that one of them lacks to the last.
        let chunks = batch.flatMap { missing($0.channel.id) }
        guard let first = chunks.min(), let last = chunks.max() else { return }
        sent += 1
        let id = sent
        requests[id] = ScheduleRequest(rows: batch.map(\.row), channels: batch.map(\.channel), chunks: first...last)
        requests[id]?.task = Task { [weak self] in await self?.loadSchedule(id) }
    }

    /// The request with all its rows off the screen and farthest from it.
    private func passedRequest(_ screen: Range<Int>) -> Int? {
        func distance(_ row: Int) -> Int { screen.contains(row) ? 0 : max(screen.lowerBound - row, row - screen.upperBound + 1) }
        let far = requests.map { (id: $0.key, rows: $0.value.rows.map(distance).min() ?? 0) }.max { $0.rows < $1.rows }
        return far.flatMap { $0.rows > 0 ? $0.id : nil }
    }

    /// Cancels a passed request, so that the rows on screen get its slot.
    private func makeRoom() {
        guard pause == nil, let total, requests.count >= Self.requestLimit else { return }
        let screen = screen(total: total)
        guard lacksSchedules(screen), let passed = passedRequest(screen) else { return }
        requests.removeValue(forKey: passed)?.task?.cancel()
    }

    /// What is on screen stays there, and loads again.
    private func askAgain() {
        for request in requests.values { request.task?.cancel() }
        requests = [:]
        isStale = Set(programs.keys).union(loadedChunks.keys)
        earlier = nil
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
        do {
            if start == 0, let browseIndex { indexedPage = await browseIndex.channelPages() }
            let page: LiveChannelPage
            if let indexedPage {
                page = await indexedPage(start, limit)
            } else {
                page = try await source.liveChannels(in: group, startIndex: start, limit: limit)
            }
            let answer = await named(page)
            guard mine == reading else { return }
            if start == 0, indexedPage == nil { remember(page) }
            pageRequests -= 1
            pageFailures = 0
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
                retryPages()
            }
        }
    }

    /// Keeps the first screen for the next launch, as the server listed it.
    private func remember(_ page: LiveChannelPage) {
        let first = Array(page.channels.prefix(opening))
        Task { [source, group] in await source.saveLiveChannels(first, in: group) }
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
        var known = programs, chunks = loadedChunks
        for var channel in answer.channels where !channel.isIn(hidden) {
            if let favorite = changedFavorites[channel.id] { channel.isFavorite = favorite }
            let current = channel.current
            channel.current = nil
            let place = list.add(channel)
            let id = list.rows[place].id
            if chunks[id] == nil, let old = earlier?.chunks[id] {
                chunks[id] = old
                known[id] = earlier?.programs[id]
            }
            guard let current else { continue }
            // a row with a schedule keeps it until the new one is in.
            let isUnloaded = chunks[id] == nil
            if known[id]?.isEmpty != false || (isUnloaded && isStale.contains(id)) {
                known[id] = [current.on(id)]
                if isUnloaded { isStale.remove(id) }
            }
            // the first copy with guide data: what was asked of the ones before it had no answer.
            if id != channel.id, list.rows[place].scheduleID == channel.id,
               (isReloading ? rows.row(of: channel.identity)?.scheduleID : nil) != channel.id {
                isStale.insert(id)
                for key in requests.keys { requests[key]?.channels.removeAll { $0.id == id && $0.scheduleID != channel.id } }
            }
        }
        programs = known
        if chunks.count != loadedChunks.count { loadedChunks = chunks }
        let isDone = taken >= listed
        if isDone { earlier = nil }
        if let total, isReloading, !isDone, list.rows.count < total { incoming = list } else {
            rows = list
            (isReloading, showsSaved) = (false, false)
            revision += 1
            total = rows.rows.isEmpty || isDone ? rows.rows.count : rows.rows.count + Self.waitingRows
            phase = rows.rows.isEmpty && !isDone ? .loading : .loaded
        }
    }

    private func loadSchedule(_ id: Int) async {
        guard let asked = requests[id] else { return }
        let from = LiveGuideTimeline.interval(ofChunk: asked.chunks.lowerBound).start
        let to = LiveGuideTimeline.interval(ofChunk: asked.chunks.upperBound).end
        let answer: Result<[LiveProgram], any Error>
        do {
            answer = .success(try await source.livePrograms(for: asked.channels, from: from, to: to))
        } catch {
            answer = .failure(error)
        }
        // a cancelled request is gone, so neither its answer nor its error counts.
        guard let request = requests.removeValue(forKey: id) else { return }
        switch answer {
        case let .success(found):
            absences = 0
            keep(found, for: request)
        case let .failure(error): rest(request, id: id, after: error)
        }
        loadNext()
    }

    /// Puts an answer in the rows.
    private func keep(_ found: [LiveProgram], for request: ScheduleRequest) {
        var nextPrograms = programs
        var nextLoaded = loadedChunks
        let byChannel = Dictionary(grouping: found, by: \.channelID)
        for channel in request.channels {
            let new = byChannel[channel.id] ?? []
            // what is old, or from the other source, makes room.
            let isOld = isStale.remove(channel.id) != nil
            let isListed = new.first?.isListed
            let old = isOld ? [] : (nextPrograms[channel.id] ?? []).filter { isListed == nil || $0.isListed == isListed }
            // a program that crosses two chunks can come twice. the new copy
            // wins, since the one from the channel list has no description.
            var seen = Set<String>()
            nextPrograms[channel.id] = (new + old).filter { seen.insert($0.id).inserted }.sorted { $0.start < $1.start }
            nextLoaded[channel.id] = (isOld ? [] : nextLoaded[channel.id] ?? []).union(request.chunks)
            tries[channel.id] = nil
        }
        programs = nextPrograms
        loadedChunks = nextLoaded
    }

    /// Leaves the channels of a failed request alone for a while. Everything else goes on.
    private func rest(_ request: ScheduleRequest, id: Int, after error: any Error) {
        // no fault of these channels, and any other request would get the same.
        if let wait = Self.isBusy(error) ? waits.busy : Self.isAway(error) ? wait(after: absences + 1) : nil {
            guard pause == nil else { return }
            absences += 1
            pause = later(wait) { $0.pause = nil }
            return
        }
        let ids = request.channels.map(\.id)
        for channel in ids { tries[channel, default: 0] += 1 }
        resting.formUnion(ids)
        rests[id] = later(wait(after: ids.compactMap { tries[$0] }.max() ?? 1)) { store in
            store.resting.subtract(ids)
            store.rests[id] = nil
        }
    }

    private static func isBusy(_ error: any Error) -> Bool {
        if case APIError.unacceptableStatusCode(429) = error { true } else { false }
    }

    /// The request never got to the server. A timeout can be the request's own fault: it was too large.
    private static func isAway(_ error: any Error) -> Bool {
        switch error {
        case APIError.unacceptableStatusCode(502), APIError.unacceptableStatusCode(503): true
        case let error as URLError: error.code != .timedOut
        default: false
        }
    }

    private func retryPages() {
        guard pageRetry == nil else { return }
        pageFailures += 1
        pageRetry = later(wait(after: pageFailures)) { $0.pageRetry = nil }
    }

    /// Longer each time, so a server in trouble is not asked in a loop, and
    /// uneven, so failed requests do not all come back at once.
    private func wait(after failures: Int) -> Duration {
        waits.rests[min(failures, waits.rests.count) - 1] * Double.random(in: 0.8...1.2)
    }

    /// Waits, does `then`, and loads again.
    private func later(_ wait: Duration, then: @escaping @MainActor (LiveGuideStore) -> Void) -> Task<Void, Never> {
        Task { [weak self] in
            guard (try? await Task.sleep(for: wait)) != nil, let self else { return }
            then(self)
            loadNext()
        }
    }
}
