import Foundation

// parity: search.live-tv
/// Something on live TV that fits a search: a channel by its name, or a
/// program and the channel it is on.
public struct LiveSearchHit: Identifiable, Hashable, Sendable {
    /// With what is on it now, when that is known.
    public var channel: LiveChannel
    /// The program that fits. Nil when the channel's name does.
    public internal(set) var program: LiveProgram?
    /// The program is not on yet.
    public let isLater: Bool
    /// The channel is called what the viewer typed: "vorn" is VORN and VORN2.
    let isNamesake: Bool
    /// Only the program's description has the search in it.
    let isMention: Bool
    /// Only the episode's title has the search in it.
    let isEpisode: Bool
    /// The two sides that the program names, or the feed of one event.
    let matchup: LiveMatchup?
    /// The same for what is on a channel that fits by its name.
    let airs: LiveMatchup?

    init(channel: LiveChannel, program: LiveProgram? = nil, isLater: Bool = false, isNamesake: Bool = false, isMention: Bool = false,
         isEpisode: Bool = false, matchup: LiveMatchup? = nil, airs: LiveMatchup? = nil) {
        self.channel = channel
        self.program = program
        self.isLater = isLater
        self.isNamesake = isNamesake
        self.isMention = isMention
        self.isEpisode = isEpisode
        self.matchup = matchup
        self.airs = airs
    }

    /// The row of a game: it opens the best of its channels.
    func showing(_ game: LiveGame, isMention: Bool) -> LiveSearchHit {
        var channel = game.channels[0]
        channel.game = game
        // the channel's own program, since its end can be another one.
        let own = isLater ? nil : channel.current
        return LiveSearchHit(channel: channel, program: program == nil ? nil : own ?? program, isLater: isLater, isNamesake: isNamesake, isMention: isMention,
                             isEpisode: isEpisode, matchup: matchup, airs: airs)
    }

    /// Every channel of this row.
    public var channels: [LiveChannel] { channel.game?.channels ?? [channel] }

    public var id: String {
        // a game keeps its row when a better channel for it comes in.
        if let game = channel.game, let matchup {
            let start = isLater ? program?.start : game.day.map(Calendar.current.startOfDay)
            return "game:\(matchup.key):\(start.map { String(Int($0.timeIntervalSince1970)) } ?? "")"
        }
        return ownID
    }

    private var ownID: String { program.map { "\(channel.identity):\(Int($0.start.timeIntervalSince1970))" } ?? channel.identity }

    /// What the program is called, with the words that fit: "Hillcrest", and "Hillcrest: The Contest" for "contest".
    // many guides call every game "NBA Basketball" and have the teams in the episode's title.
    public var title: String? {
        if let game = channel.game { return game.title }
        return program.map { program in isEpisode ? [program.name, program.episodeTitle].compactMap { $0 }.joined(separator: ": ") : program.name }
    }

    /// The search is in its name, and not only in the middle of a word or spread over two teams.
    func isCalled(_ query: LiveQuery?) -> Bool {
        guard let query else { return true }
        return query.fit(title ?? channel.serverName) != nil || (channel.game == nil && program != nil) || query.fit(channel.name) != nil || hasTeam(query)
    }

    /// A game of the team that the viewer typed.
    func isGame(of query: LiveQuery?) -> Bool { query.map(hasTeam) == true }

    private func hasTeam(_ query: LiveQuery) -> Bool { channel.game?.hasTeam(query) == true }

    /// The search is a whole word of a side's name, and not only its start.
    func hasWholeTeam(_ query: LiveQuery?) -> Bool {
        guard let query else { return false }
        // "spurs" is Tottenham too, and its game can have only the club's name.
        return channel.game?.sides.contains { query.isWhole(in: $0.name) || $0.team.map { query.isWhole(in: $0.name) || query.teams.contains($0) } == true } == true
    }

    /// The same for all that it is called.
    func isWhole(_ query: LiveQuery) -> Bool { query.isWhole(in: title ?? channel.serverName) || query.isWhole(in: channel.serverName) || hasWholeTeam(query) }

    /// The channel says that it shows nothing: "No Game Today".
    public var isIdle: Bool {
        guard program == nil, matchup == nil else { return false }
        return channel.current.map { LiveEventName.isFree($0.name) || LiveEventName.notice($0.name) != nil } ?? LiveEventName.isFree(channel.serverName)
    }

    /// What is on is only a note about a later game: "Next Game: Pistons @ Warriors on 2026-12-30 at 10:00PM EST".
    var notice: String? { (program ?? channel.current).flatMap { LiveEventName.notice($0.name) } }

    /// The channel of a note, as a feed for the game that the note names.
    var asFeed: LiveSearchHit {
        LiveSearchHit(channel: channel, isMention: isMention, matchup: matchup)
    }
}

/// What a search finds on live TV, the best first in each part.
public struct LiveSearchResults: Equatable, Sendable {
    public internal(set) var term = ""
    /// Channels with the search in their name.
    public internal(set) var channels: [LiveSearchHit] = []
    /// Programs that are on now, on other channels than those.
    public internal(set) var airing: [LiveSearchHit] = []
    /// Programs of later today and of tomorrow.
    public internal(set) var later: [LiveSearchHit] = []

    /// A game of the team whose whole name the viewer typed: "florida gators". A name of one word can be a film's: "heat".
    public internal(set) var hasTeamGame = false
    /// The games that a provider's feed says are over, so another showing of one is a replay.
    var overGames: Set<String> = []
    /// Where the viewer is, since channels from there come first.
    var home = Locale.current
    /// Every row by its score. The screen draws again and again, so this is made once, with the games.
    var ranking: Ranking?

    struct Ranking: Equatable, Sendable {
        var hits: [LiveSearchHit]
        /// The rows whose show or game a better one has already.
        var repeats: Set<String>
        var isTeam: Bool
    }

    static let limit = 60
    /// The channels with a game of the team that the viewer typed. One game can be on fifty.
    static let gameLimit = 120
    /// The channels whose program is asked for when the index does not know it yet: the rows, and the start of the full list.
    static let scheduleLimit = 20

    public var count: Int { channels.count + airing.count + later.count }
    public var isEmpty: Bool { count == 0 }
    /// Something has the search in its name, and not only in its description.
    public var hasNames: Bool { !channels.isEmpty || (airing + later).contains { !$0.isMention } }

    /// The names that more than one channel here has: ten countries have a VORN, with one logo.
    public var sharedNames: Set<String> {
        let owners = Dictionary(grouping: (channels + airing + later).map(\.channel), by: \.name)
        return Set(owners.filter { Set($0.value.map(\.identity)).count > 1 }.keys)
    }

    /// Something that fits is on now. A film with this name waits under it, and leads when there is only a later program.
    public var isOnNow: Bool { channels.contains { !$0.isIdle } || airing.contains { !$0.isMention } }

    /// The viewer typed what a program is called, and not a channel, so the programs come before the channels.
    public var startsWithPrograms: Bool {
        !channels.contains { $0.isNamesake && !$0.isIdle } && airing.contains { !$0.isMention }
    }

    /// The few rows beside the titles, the best score first.
    // a viewer who looks for a team wants its next game, and not the one that a guide happens to describe better.
    /// `league` has its games in a part of their own, and then their replays would fill these rows.
    public func best(_ count: Int, besides league: SportsLeague? = nil, now: Date = .now) -> [LiveSearchHit] {
        let query = LiveQuery(term), ranking = ranking ?? ranked(now: now)
        let ranked = league.map { league in ranking.hits.filter { $0.channel.game.map { league.has($0.matchup) } != true } } ?? ranking.hits
        var rows = Array(ranked.prefix(count))
        // a team's game has a place, or three shows with "magic" in their names hide it. three letters can be the start of anything.
        func isGame(_ hit: LiveSearchHit) -> Bool { hit.program != nil && hit.isGame(of: query) }
        if ranking.isTeam || term.count > 3, let game = ranked.first(where: isGame), !rows.isEmpty, !rows.contains(where: isGame) { rows[rows.count - 1] = game }
        // and its next one too: "stars" is a cricket team tonight and a hockey team tomorrow.
        if ranking.isTeam, let game = ranked.first(where: { $0.isLater && isGame($0) && $0.channel.game?.isLive == true }),
           rows.last.map(isGame) == false, !rows.contains(where: { $0.id == game.id }) { rows[rows.count - 1] = game }
        // the score says which games are here, and the clock in which order: today's after tomorrow's reads as a mistake.
        let places = rows.indices.filter { rows[$0].isLater && isGame(rows[$0]) && !ranking.repeats.contains(rows[$0].id) }
        let games = places.map { rows[$0] }.sorted { ($0.program?.start ?? now) < ($1.program?.start ?? now) }
        for (place, game) in zip(places, games) { rows[place] = game }
        return rows
    }

    func ranked(now: Date) -> Ranking {
        let score = LiveSearchScore(self, query: LiveQuery(term), now: now, home: home)
        // a word in a description is no answer to a search for a film, so it waits in the filter unless there is nothing else.
        let hits = channels + (airing + later).filter { $0.isMention != hasNames }
        func sorted(_ rows: [(hit: LiveSearchHit, points: Double)]) -> [(hit: LiveSearchHit, points: Double)] {
            rows.enumerated().sorted { ($0.element.points, $1.offset) > ($1.element.points, $0.offset) }.map(\.element)
        }
        // one show can be on many stations, and one game again at night. each has one row before any has two.
        var names: Set<String> = [], repeats: Set<String> = []
        let ranked = sorted(sorted(hits.map { ($0, score.points(of: $0)) }).map { hit, points in
            guard hit.program != nil || hit.channel.game != nil, let name = hit.channel.game?.matchup.key ?? hit.title.map({ LiveQuery.words($0).map { String(decoding: $0, as: UTF16.self) }.joined(separator: " ") }) else { return (hit, points) }
            if names.insert(name).inserted { return (hit, points) }
            repeats.insert(hit.id)
            return (hit, points - LiveSearchScore.again)
        }).map(\.hit)
        return Ranking(hits: ranked, repeats: repeats, isTeam: score.isTeam)
    }

    /// The later programs by the clock, those with the search only in their description last.
    public var timetable: [LiveSearchHit] {
        [false, true].flatMap { mention in
            later.filter { $0.isMention == mention }.sorted { ($0.program?.start ?? .distantPast) < ($1.program?.start ?? .distantPast) }
        }
    }

    /// What a guide shows of a search.
    struct GuideRows {
        var channels: [LiveChannel]
        /// When the guide starts, if nothing fits now.
        var opensAt: Date?
        /// Programs start later than the first screen shows.
        var hasLater: Bool
    }

    /// The channels whose name fits, and those with a program that fits in the part of the guide a phone shows: from
    /// now, or from the first time that something fits.
    // a row whose program is hours to the right looks like a mistake. a word in a description counts only when no name has it.
    func rows(now: Date) -> GuideRows {
        let first = channels + airing.filter { $0.isMention != hasNames }
        let next = later.filter { $0.isMention != hasNames }.sorted { ($0.program?.start ?? now) < ($1.program?.start ?? now) }
        let opensAt = first.isEmpty ? next.first?.program?.start : nil
        let end = (opensAt ?? LiveGuideTimeline.start(for: now)).addingTimeInterval(45 * 60)
        let near = next.prefix { ($0.program?.start ?? now) < end }
        return GuideRows(channels: LiveChannelMerger((first + near).map(\.channel)).rows, opensAt: opensAt, hasLater: near.count < next.count)
    }

    /// These and what the others have more, at the end of each part, so that
    /// nothing moves under the viewer's finger.
    func adding(_ more: LiveSearchResults) -> LiveSearchResults {
        func joined(_ old: [LiveSearchHit], _ new: [LiveSearchHit], besides shown: Set<String> = []) -> [LiveSearchHit] {
            let known = Set(old.map(\.id))
            return Array((old + new.filter { !known.contains($0.id) && !shown.contains($0.channel.identity) }).prefix(max(Self.limit, old.count)))
        }
        var all = self
        all.ranking = nil
        all.channels = joined(channels, more.channels)
        all.airing = joined(airing, more.airing, besides: Set(all.channels.map(\.channel.identity)))
        all.later = joined(later, more.later)
        return all.withoutOwnShows()
    }

    /// Without the coming shows of a channel that is called what the viewer typed.
    // "mp31" is one channel, and its "MP31 Midday" tomorrow is no other answer. a game tonight is one.
    func withoutOwnShows() -> LiveSearchResults {
        let known = Set(channels.filter { $0.isNamesake && !$0.isIdle }.map(\.channel.identity))
        var left = self
        left.later.removeAll { known.contains($0.channel.identity) && $0.matchup == nil }
        return left
    }
}

/// Every channel of the server and what is on until the end of tomorrow, on this
/// device, so a search answers at each key.
// a server needs seconds to search thirty thousand channels, and most have no search for programs at all.
public actor LiveSearchIndex {
    /// What the network is good for now. All of it is about 15 MB for the largest providers.
    public enum Network: Sendable {
        /// Low Data Mode.
        case nothing
        /// Cellular or a hotspot: only for a viewer who searches.
        case metered
        case free
    }

    /// How often each part loads again.
    struct Ages {
        var channels: TimeInterval = 24 * 3600
        var programs: TimeInterval = 6 * 3600
    }

    static let pageSize = 500
    static let scheduleBatch = 40
    /// How far ahead a search looks: to the end of tomorrow.
    // 24 hours from the last time it loaded did not have tomorrow night's game yet.
    static func end(from now: Date) -> Date {
        Calendar.current.date(byAdding: .day, value: 2, to: Calendar.current.startOfDay(for: now)) ?? now.addingTimeInterval(48 * 3600)
    }
    /// The guide on screen reads from the same server, so this leaves it room.
    private static let requestLimit = 2

    private let source: any LiveTVSource
    private let base: URL?
    private let network: @Sendable () -> Network
    private let ages: Ages
    private let rests: [Duration]
    private let pageSize: Int
    private let home: Locale

    private var list = LiveChannelList()
    /// A newer list while it loads. The old one answers until it is whole.
    private var incoming: LiveChannelList?
    /// What is on, by a channel's identity.
    private var book = LiveProgramBook()
    /// When all the programs were read.
    private var bookDate: Date?
    /// The channels whose programs are in the chosen guide and not in `book`.
    private var held: [String: EPGListing]?
    /// The ones that were when the book was read.
    private var skipped: Set<String> = []
    private var loading: Task<Void, Never>?
    private var filling: Task<Void, Never>?
    private var restsUntil = Date.distantPast
    private var isOpen = false
    private var isClosed = false
    /// The games that names were found to have, and the names without one.
    private var matchups: [String: LiveMatchup?] = [:]
    private var listeners: [UUID: AsyncStream<Void>.Continuation] = [:]

    /// `file` is where it stays between launches, without an extension.
    public init(source: any LiveTVSource, file: URL? = nil, network: @escaping @Sendable () -> Network = { .free }) {
        self.init(source: source, file: file, network: network, ages: Ages())
    }

    init(source: any LiveTVSource, file: URL?, network: @escaping @Sendable () -> Network = { .free }, ages: Ages,
         rests: [Duration] = [.seconds(2), .seconds(6), .seconds(15)], pageSize: Int = LiveSearchIndex.pageSize, home: Locale = .current) {
        self.home = home
        self.source = source
        base = file
        self.network = network
        self.ages = ages
        self.rests = rests
        self.pageSize = pageSize
    }

    /// It has every channel, so what it does not find is not there.
    public var isComplete: Bool { list.isWhole }
    /// It knows what is on.
    var hasPrograms: Bool { bookDate != nil }
    var isLoadingFirstGuide: Bool { filling != nil && !hasPrograms }

    /// Page through the same complete All list for a whole visit. An index
    /// refresh replaces its array, so it cannot shift the next page's start.
    func channelPages() -> (@Sendable (Int, Int) async -> LiveChannelPage)? {
        guard list.isWhole else { return nil }
        let channels = list.channels
        return { start, limit in
            let page = channels.dropFirst(start).prefix(limit)
            return await self.channelPage(page, total: channels.count, now: .now)
        }
    }

    private func channelPage(_ page: ArraySlice<LiveChannel>, total: Int, now: Date) -> LiveChannelPage {
        LiveChannelPage(channels: page.map { channel in
            var channel = channel
            channel.current = book.airing(on: channel.identity, at: now)?.on(channel.id)
            return channel
        }, total: total)
    }

    // MARK: Life

    /// Reads the saved index and brings it up to date. Goes on after it
    /// returns. `forSearch` is for a viewer who is about to search; without it
    /// only what is old loads, and nothing stays in memory.
    public func prepare(forSearch: Bool, now: Date = .now) async {
        guard !isClosed else { return }
        if forSearch { isOpen = true } else if isFresh(now: now) { return }
        await load()
        guard filling == nil, now >= restsUntil, !isClosed else { return }
        let network = network()
        guard network == .free || (network == .metered && forSearch) else { return }
        filling = Task {
            let firstGuide = !hasPrograms
            await fill(now: now)
            filling = nil
            // An empty sports schedule is final only once the first guide has finished.
            if firstGuide { tell() }
            // it is on disk now.
            if !isOpen, base != nil { (list, book, bookDate, held, loading) = (LiveChannelList(), LiveProgramBook(), nil, nil, nil) }
        }
    }

    /// Ends the work and forgets everything, for a sign-out.
    public func close() async {
        isClosed = true
        filling?.cancel()
        await filling?.value
        (list, incoming, book, bookDate, held) = (LiveChannelList(), nil, LiveProgramBook(), nil, nil)
        for file in files { try? FileManager.default.removeItem(at: file) }
        for listener in listeners.values { listener.finish() }
    }

    /// The names or the guide's source changed.
    public func relist() {
        held = nil
        tell()
    }

    /// A sports schedule also changes as games start and end.
    func changes(every interval: Duration? = nil) -> AsyncStream<Void> {
        let id = UUID()
        return AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
            listeners[id] = continuation
            let timer = interval.map { interval in
                Task {
                    while (try? await Task.sleep(for: interval)) != nil { continuation.yield() }
                }
            }
            continuation.onTermination = { [weak self] _ in
                timer?.cancel()
                Task { await self?.forget(id) }
            }
        }
    }

    private func forget(_ id: UUID) { listeners[id] = nil }
    private func tell() { for listener in listeners.values { listener.yield() } }

    /// For the tests.
    func wait() async { await filling?.value }

    // MARK: Files

    private var listFile: URL? { base?.appendingPathExtension("channels") }
    private var files: [URL] { [listFile, base?.appendingPathExtension("txt"), base?.appendingPathExtension("tsv")].compactMap { $0 } }

    private func isFresh(now: Date) -> Bool {
        func date(_ file: URL?) -> Date? { try? file?.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate }
        guard let list = date(listFile), let book = date(base?.appendingPathExtension("tsv")) else { return false }
        return now.timeIntervalSince(list) < ages.channels && now.timeIntervalSince(book) < ages.programs
    }

    private func load() async {
        if loading == nil {
            loading = Task {
                guard let base, let listFile else { return }
                // the page opens it, and the first letter waits for it.
                async let opened = LiveChannelList.open(listFile)
                async let written = Self.book(at: base)
                guard let saved = await opened, !isClosed, list.channels.isEmpty else { return }
                list = saved
                guard let programs = await written else { return }
                book = programs
                bookDate = try? base.appendingPathExtension("tsv").resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
            }
        }
        await loading?.value
    }

    @concurrent
    private static func book(at base: URL) async -> LiveProgramBook? { LiveProgramBook.open(base) }

    private func save(programs: Bool) async {
        guard let base, let listFile, !isClosed else { return }
        if programs, let saved = try? book.compacted().save(to: base) { book = saved }
        await list.save(to: listFile)
        // a sign-out came in between.
        if isClosed { for file in files { try? FileManager.default.removeItem(at: file) } }
    }

    // MARK: Filling

    private func fill(now: Date) async {
        let isFirst = !list.isWhole
        // the guide of a day runs out long before the list does.
        if !isFirst { await readPrograms(now: now) }
        if isFirst || now.timeIntervalSince(list.date) >= ages.channels {
            guard await readList(tells: isFirst) else {
                restsUntil = .now.addingTimeInterval(60)
                return
            }
        }
        await readPrograms(now: now)
    }

    /// Reads the server's list to its end. False when it had to stop.
    private func readList(tells: Bool) async -> Bool {
        if list.isWhole { incoming = LiveChannelList() }
        defer { incoming = nil }
        // a server can give less than it is asked for, so the first answer says how long a page is.
        var next = (incoming ?? list).read
        guard let first = await page(from: next, count: pageSize, whole: false) else { return false }
        take(first)
        var listed = first.total, step = max(1, min(first.read, pageSize))
        if first.read == 0 { listed = next }
        next += first.read
        var pages = 1
        while next < listed {
            // side by side, and added in the server's order.
            let starts = (0..<Self.requestLimit).map { next + $0 * step }.filter { $0 < listed }
            let size = step
            let answers = await withTaskGroup(of: (Int, LiveChannelPage?).self) { group in
                for start in starts { group.addTask { (start, await self.page(from: start, count: size, whole: true)) } }
                var answers: [Int: LiveChannelPage] = [:]
                for await (start, page) in group { answers[start] = page }
                return answers
            }
            for start in starts {
                guard let page = answers[start] else { await keepPart(); return false }
                take(page)
                next = start + page.read
                // some servers count only a page ahead.
                listed = page.read < size ? next : max(page.total, next)
                if page.read < size { break }
            }
            step = size
            pages += starts.count
            if tells { tell() }
            // half of a first list is better than none at the next launch.
            if pages % 16 < starts.count, incoming == nil { await save(programs: false) }
            if Task.isCancelled { return false }
        }
        if var whole = incoming {
            whole.finish()
            list = whole
        } else {
            list.finish()
        }
        held = nil
        await save(programs: false)
        tell()
        return true
    }

    private func keepPart() async { if incoming == nil { await save(programs: false) } }

    /// Some of the list. `whole` asks again until all of it is there. Nil when the server does not answer.
    private func page(from start: Int, count: Int, whole: Bool) async -> LiveChannelPage? {
        var all: LiveChannelPage?
        for wait in [.zero] + rests {
            if wait > .zero, (try? await Task.sleep(for: wait)) == nil { return nil }
            do {
                repeat {
                    let have = all?.read ?? 0
                    let answer = try await source.liveChannels(in: .all, startIndex: start + have, limit: count - have)
                    all = LiveChannelPage(channels: (all?.channels ?? []) + answer.channels, total: answer.total, read: have + answer.read)
                    if answer.read == 0 { break }
                } while whole && (all?.read ?? 0) < count && start + (all?.read ?? 0) < (all?.total ?? 0)
                return all
            } catch {}
        }
        return nil
    }

    private func take(_ page: LiveChannelPage) {
        for channel in page.channels {
            // a program from the list stands in until the channel's schedule is here.
            if let current = channel.current, book.places[channel.identity] == nil { book.put([current], for: channel.identity) }
        }
        if incoming != nil { incoming?.append(page) } else { list.append(page) }
    }

    /// Reads today and tomorrow of every channel that has a guide.
    private func readPrograms(now: Date) async {
        let held = await heldChannels()
        // the viewer went back to the server's guide, and the book has holes where the other one was.
        if skipped.contains(where: { held[$0] == nil }) { bookDate = nil }
        guard bookDate.map({ now.timeIntervalSince($0) >= ages.programs }) ?? true else { return }
        let wanted = list.schedules.filter { held[$0.identity] == nil }
        let batches = stride(from: 0, to: wanted.count, by: Self.scheduleBatch).map { Array(wanted[$0..<min(wanted.count, $0 + Self.scheduleBatch)]) }
        var waiting = Array(batches.indices), done: Set<String> = [], failures = 0
        await withTaskGroup(of: (Int, [LiveProgram]?).self) { group in
            var running = 0
            while true {
                // a server in trouble is left alone.
                while running < Self.requestLimit, failures < 3, !waiting.isEmpty, !Task.isCancelled {
                    let batch = waiting.removeFirst(), ids = batches[batch].map(\.channelID)
                    group.addTask { [source] in (batch, try? await source.livePrograms(channelIDs: ids, from: now, to: Self.end(from: now))) }
                    running += 1
                }
                guard let (batch, programs) = await group.next() else { return }
                running -= 1
                if let programs {
                    let found = Dictionary(grouping: programs, by: \.channelID)
                    for schedule in batches[batch] {
                        // no answer for it leaves what the list said is on.
                        if let programs = found[schedule.channelID] { book.put(programs, for: schedule.identity) }
                        done.insert(schedule.identity)
                    }
                    tell()
                } else {
                    failures += 1
                    waiting.append(batch)
                }
            }
        }
        guard !Task.isCancelled, !isClosed, waiting.isEmpty else {
            // the programs from before stay, and the next search asks again.
            restsUntil = .now.addingTimeInterval(60)
            return
        }
        book.places = book.places.filter { done.contains($0.key) }
        (bookDate, skipped) = (.now, Set(held.keys))
        await save(programs: true)
    }

    private func heldChannels() async -> [String: EPGListing] {
        if let held { return held }
        guard let text = source as? any LiveGuideText else { return [:] }
        let found = await text.held(for: Array(list.identities))
        held = found
        return found
    }

    // MARK: Search

    /// What this device knows, at once.
    func search(_ term: String, hidden: Set<String>, favorites: Set<String>, now: Date = .now) async -> LiveSearchResults {
        guard let query = LiveQuery(term) else { return LiveSearchResults(term: term) }
        let held = await heldChannels()
        var programs = await programs(query, held: held, now: now)
        // a guide can call the florida gators only "Florida". their games count, and not each show about florida.
        for (team, shorter) in query.shorter() {
            let year = Calendar.current.component(.year, from: now)
            let games = await self.programs(shorter, held: held, now: now).filter { match in
                match.rank != .overview && LiveMatchup.read(match.program, year: year) { matchup(in: $0, isFeed: $1, year: year) }?.has(team) == true
            }
            // the same program can have the long name in its description, and here it is found by its own name.
            let known = Set(games.map { "\($0.key) \($0.program.id)" })
            programs = programs.filter { !known.contains("\($0.key) \($0.program.id)") } + games
        }
        let found = await Self.pick(query, term: term, from: list, programs: programs, hidden: hidden, favorites: favorites, now: now, home: home)
        return await named(found, term: term, now: now)
    }

    /// The programs that fit, from the server's guide and from the chosen ones.
    private func programs(_ query: LiveQuery, held: [String: EPGListing], now: Date) async -> [LiveProgramBook.Match] {
        let until = Self.end(from: now)
        var programs = await Self.matches(query, in: book, now: now, until: until)
        if !held.isEmpty, let text = source as? any LiveGuideText {
            let owners = Dictionary(grouping: held.keys, by: { held[$0]?.id ?? "" })
            programs.removeAll { held[$0.key] != nil }
            for match in await text.matches(query, on: Array(Set(held.values)), now: now, until: until) {
                programs += (owners[match.key] ?? []).map { LiveProgramBook.Match(key: $0, program: match.program, rank: match.rank) }
            }
        }
        return programs
    }

    /// The same for what a server found by itself.
    func results(_ term: String, channels: [LiveChannel], programs: [LiveProgram], hidden: Set<String>, favorites: Set<String>,
                 now: Date = .now) async -> LiveSearchResults {
        guard let query = LiveQuery(term) else { return LiveSearchResults(term: term) }
        let until = Self.end(from: now)
        // the programs only have the ID of their channel.
        let ids = Set(programs.map(\.channelID))
        var found = LiveChannelList()
        let owners = ids.isEmpty ? [] : list.channels.filter { ids.contains($0.id) }
        found.append(LiveChannelPage(channels: channels + owners, total: 0))
        let identities = Dictionary(owners.map { ($0.id, $0.identity) }, uniquingKeysWith: { first, _ in first })
        var own = LiveProgramBook()
        for (channel, programs) in Dictionary(grouping: programs, by: \.channelID) { if let key = identities[channel] { own.put(programs, for: key) } }
        let matches = await Self.matches(query, in: own, now: now, until: until)
        let answered = Set(channels.map(\.id))
        let picked = await Self.pick(query, term: term, from: found, programs: matches, hidden: hidden, favorites: favorites, now: now, home: home, answered: answered)
        return await named(picked, term: term, now: now)
    }

    // parity: search.leagues
    /// How many channels one game takes. A big one is on a hundred.
    private static let channelsOfGame = 40

    /// Games through tomorrow, with one hit per channel. Nil includes all sports.
    func games(of league: SportsLeague?, hidden: Set<String>, favorites: Set<String>, now: Date = .now) async -> LiveSearchResults {
        let held = await heldChannels(), until = Self.end(from: now), year = Calendar.current.component(.year, from: now)
        var games = await book.games(of: league, on: book.places.keys.filter { held[$0] == nil }, now: now, until: until, year: year)
        if !held.isEmpty, let text = source as? any LiveGuideText {
            let owners = Dictionary(grouping: held.keys, by: { held[$0]?.id ?? "" })
            for game in await text.games(of: league, on: Array(Set(held.values)), now: now, until: until, year: year) {
                games += (owners[game.key] ?? []).map { LiveProgramBook.Game(key: $0, program: game.program, game: game.game) }
            }
        }
        let picks = await Self.pick(league, from: list, games: games, hidden: hidden, favorites: favorites, now: now, home: home, year: year)
        guard !Task.isCancelled else { return LiveSearchResults() }
        var results = await named(picks, term: league?.name ?? "", now: now)
        results.overGames = picks.over
        return results
    }

    @concurrent
    private static func pick(_ league: SportsLeague?, from list: LiveChannelList, games: [LiveProgramBook.Game], hidden: Set<String>, favorites: Set<String>,
                             now: Date, home: Locale, year: Int) async -> Picks {
        let events = LiveEventName(now: now)
        // a provider's feeds for one game each: "NHL 11: 10pm Red Wings @ Kings".
        let all = await sideBySide(list.channels) { channels in
            channels.compactMap { channel -> (channel: LiveChannel, game: LiveMatchup, isOver: Bool)? in
                var name = channel.serverName
                guard channel.identity.hasPrefix("id:") || name.contains(" vs"), !channel.isIn(hidden),
                      name.withUTF8({ (league?.canBe ?? LiveMatchup.canBeGame)(UnsafeRawBufferPointer($0)) }) else { return nil }
                let ended = name.prefixMatch(of: /(?i)end ?\| ?/)
                if let ended { name = String(name[ended.range.upperBound...]) }
                // the names of old events stay in the list, and those have a date.
                guard !LiveEventName.isFree(name), let away = events.away(name) ?? (ended == nil ? 0 : nil), (ended == nil ? 0 : -1)...1 ~= away,
                      let game = LiveMatchup(name, isFeed: true, year: year), league?.has(game) ?? (game.sport != nil) else { return nil }
                return (channel, game, ended != nil)
            }
        }
        let feeds = all.filter { !$0.isOver }.map { ($0.channel, $0.game) }
        let keys = league?.games(among: games.compactMap { row in
            row.game.map { ([row.program.name, row.program.episodeTitle].compactMap { $0 }.joined(separator: ": "), $0) }
        } + feeds.map { ($0.serverName, $1) })
        /// The viewer's own channels first, then those from home, then the server's order.
        struct Place: Comparable {
            let isOther: Bool, isAbroad: Bool, row: Int
            static func < (one: Place, other: Place) -> Bool {
                (one.isOther ? 1 : 0, one.isAbroad ? 1 : 0, one.row) < (other.isOther ? 1 : 0, other.isAbroad ? 1 : 0, other.row)
            }
        }
        let region = home.region?.identifier
        func place(_ channel: LiveChannel) -> Place { Place(isOther: !favorites.contains(channel.identity), isAbroad: channel.isAbroad(from: region), row: list.row(of: channel.identity) ?? 0) }
        var picks = Picks(), room: [String: Int] = [:], names: Set<String> = []
        picks.over = Set(all.filter(\.isOver).map(\.game.key))
        /// Whether one more channel of a game has a place.
        func takes(_ key: String) -> Bool {
            room[key, default: channelsOfGame] -= 1
            return room[key, default: 0] >= 0
        }
        let shown = games.filter { $0.game.flatMap { keys?.contains($0.key) } ?? true }.compactMap { game -> (Place, [LiveChannel], LiveProgramBook.Game)? in
            let versions = list.versions(of: game.key).filter { !$0.isIn(hidden) }
            return versions.first.map { (place($0), versions, game) }
        }.sorted { ($0.0, $0.2.program.start) < ($1.0, $1.2.program.start) }
        for (_, versions, game) in shown {
            let isLater = game.program.start > now
            guard LiveEventName.notice(game.program.name) == nil, !LiveEventName.isFree(game.program.name) else { continue }
            if let matchup = game.game, !takes("\(matchup.key) \(isLater)") { continue }
            let match = LiveProgramBook.Match(key: game.key, program: game.program, rank: game.game == nil ? .episode : .title)
            if isLater { picks.later.append((versions, match)) } else { picks.airing.append((versions, match)) }
        }
        for (channel, game) in feeds.filter({ keys?.contains($0.1.key) != false }).sorted(by: { place($0.0) < place($1.0) }) where names.insert(channel.serverName).inserted && takes("\(game.key) feed") {
            picks.channels.append((list.versions(of: channel.identity).filter { !$0.isIn(hidden) }, false))
        }
        return picks
    }

    private struct Picks: Sendable {
        /// Every copy of each channel, and whether it is called what the viewer typed.
        var channels: [(versions: [LiveChannel], isNamesake: Bool)] = []
        var airing: [(versions: [LiveChannel], match: LiveProgramBook.Match)] = []
        var later: [(versions: [LiveChannel], match: LiveProgramBook.Match)] = []
        /// The games that a feed says are over.
        var over: Set<String> = []
    }

    // off the actor, so a search does not wait for the list to load, or the other way around.
    @concurrent
    private static func matches(_ query: LiveQuery, in book: LiveProgramBook, now: Date, until: Date) async -> [LiveProgramBook.Match] {
        await book.search(query, on: Array(book.places.keys), now: now, until: until)
    }

    /// Sorts what fits. The server's `answered` channels count even when no word of them starts with the search.
    @concurrent
    private static func pick(_ query: LiveQuery, term: String, from list: LiveChannelList, programs: [LiveProgramBook.Match], hidden: Set<String>,
                             favorites: Set<String>, now: Date, home: Locale, answered: Set<String> = []) async -> Picks {
        /// What is on these days comes first, then the best fit, a favorite, a channel before a feed for one event, one from home, and the server's order.
        struct Place: Comparable {
            var days = 0, fit: Int, isOther: Bool, isFeed = false, isAbroad = false, start = 0.0, row: Int
            private var order: [Double] { [Double(days), Double(fit), isOther ? 1 : 0, isFeed ? 1 : 0, isAbroad ? 1 : 0, start, Double(row)] }
            static func < (one: Place, other: Place) -> Bool { one.order.lexicographicallyPrecedes(other.order) }
        }
        let events = LiveEventName(now: now), home = home.region?.identifier
        var places: [String: Place] = [:]
        for (row, channel) in list.channels.enumerated() {
            if row % 512 == 0, Task.isCancelled { return Picks() }
            let isAnswer = answered.contains(channel.id)
            guard let fit = channel.number == term ? .exact : query.fit(channel.serverName, inside: true) ?? (isAnswer ? .inside : nil),
                  !channel.isIn(hidden) else { continue }
            let isFeed = channel.identity.hasPrefix("id:")
            // some of the feeds with one match have a name that looks like a channel's.
            guard let days = isFeed || channel.serverName.contains(" vs") ? events.days(until: channel.serverName) : 0 else { continue }
            // the marks before a name are not its start: "US: VORN".
            var best = min(fit, query.fit(channel.plainName) ?? fit)
            // the server lists the viewer's own VORN2 before the VORN of ten other countries, and only those with a guide are sure to be a channel of that name.
            if best == .exact, !channel.airs { best = .start }
            let place = Place(days: days, fit: best.rawValue, isOther: !favorites.contains(channel.identity), isFeed: isFeed, isAbroad: channel.isAbroad(from: home), row: row)
            if places[channel.identity].map({ place < $0 }) ?? true { places[channel.identity] = place }
        }
        var picks = Picks(), names: Set<String> = []
        for (identity, place) in places.sorted(by: { $0.value < $1.value }) {
            let versions = list.versions(of: identity).filter { !$0.isIn(hidden) }
            // a provider can list one event many times, each with an ID of its own.
            guard let first = versions.first, names.insert(first.serverName).inserted else { continue }
            picks.channels.append((versions, place.fit <= LiveQuery.Fit.start.rawValue && !place.isFeed))
            if picks.channels.count == LiveSearchResults.limit { break }
        }
        let shown = Set(picks.channels.map { $0.versions[0].identity })
        var sorted: [(place: Place, versions: [LiveChannel], match: LiveProgramBook.Match)] = []
        for match in programs {
            let versions = list.versions(of: match.key).filter { !$0.isIn(hidden) }
            guard let first = versions.first else { continue }
            let isLater = match.program.start > now, notice = LiveEventName.notice(match.program.name)
            // "No Game Today", with the next game in its description. a note about a game is good for now, and only until that game.
            if LiveEventName.isFree(match.program.name) || (notice != nil && isLater) || notice.map({ events.days(until: $0) == nil }) == true { continue }
            // its card is there already, with the program under the name.
            if !isLater, shown.contains(match.key) { continue }
            sorted.append((Place(days: notice == nil ? 0 : 1, fit: isLater ? max(1, match.rank.rawValue) : match.rank.rawValue, isOther: !favorites.contains(match.key),
                                 start: isLater ? match.program.start.timeIntervalSince1970 : 0, row: list.row(of: first.identity) ?? 0), versions, match))
        }
        // the games of a team have room of their own: "thunder" is in the names of a hundred cartoons that start before its game.
        let isTeam = query.isTeam(), year = Calendar.current.component(.year, from: now)
        var games: [String: Bool] = [:], room = [LiveSearchResults.limit, LiveSearchResults.limit], gameRoom = [LiveSearchResults.gameLimit, LiveSearchResults.gameLimit]
        func isGame(_ match: LiveProgramBook.Match) -> Bool {
            guard isTeam, match.rank != .overview else { return false }
            let text = [match.program.name, match.program.episodeTitle].compactMap { $0 }.joined(separator: ": ")
            if let known = games[text] { return known }
            let found = LiveMatchup(text, year: year) != nil
            games[text] = found
            return found
        }
        for (_, versions, match) in sorted.sorted(by: { $0.place < $1.place }) {
            let isLater = match.program.start > now, part = isLater ? 1 : 0
            if gameRoom[part] > 0, isGame(match) { gameRoom[part] -= 1 } else if room[part] > 0 { room[part] -= 1 } else { continue }
            if isLater { picks.later.append((versions, match)) } else { picks.airing.append((versions, match)) }
        }
        return picks
    }

    /// The picks as the app names them, each with what is on it now.
    private func named(_ picks: Picks, term: String, now: Date) async -> LiveSearchResults {
        var channels: [String: LiveChannel] = [:]
        for versions in picks.channels.map(\.versions) + picks.airing.map(\.versions) + picks.later.map(\.versions) where channels[versions[0].identity] == nil {
            guard var row = LiveChannelMerger(await source.named(versions)).rows.first else { continue }
            // the list can be a day old, and the book knows the time.
            row.current = row.current ?? book.airing(on: row.identity, at: now)?.on(row.id)
            channels[row.identity] = row
        }
        let year = Calendar.current.component(.year, from: now)
        func hits(_ picks: [(versions: [LiveChannel], match: LiveProgramBook.Match)], isLater: Bool) -> [LiveSearchHit] {
            picks.compactMap { versions, match in
                guard var channel = channels[versions[0].identity] else { return nil }
                let program = match.program.on(channel.id)
                if !isLater { channel.current = program }
                return LiveSearchHit(channel: channel, program: program, isLater: isLater, isMention: match.rank == .overview,
                                     isEpisode: match.rank == .episode, matchup: matchup(in: program, year: year))
            }
        }
        var results = LiveSearchResults()
        results.term = term
        results.channels = picks.channels.compactMap { versions, isNamesake in
            channels[versions[0].identity].map { channel in
                let program = channel.current, notice = program.flatMap { LiveEventName.notice($0.name) }
                return LiveSearchHit(channel: channel, isNamesake: isNamesake,
                                     matchup: matchup(in: channel.serverName, isFeed: true, year: year) ?? notice.flatMap { matchup(in: $0, isFeed: true, year: year) },
                                     airs: notice == nil ? program.flatMap { matchup(in: $0, year: year) } : nil)
            }
        }
        // who types a team wants its game, and a talk show has the name first: "Lakers Tonight". done here and not for
        // the whole answer, so that what the server adds later stays at the end.
        let query = LiveQuery(term)
        func gamesFirst(_ hits: [LiveSearchHit]) -> [LiveSearchHit] {
            func isGame(_ hit: LiveSearchHit) -> Bool { hit.notice == nil && hit.matchup.map { !hit.isMention || query?.fit($0.title) != nil } == true }
            return hits.filter(isGame) + hits.filter { !isGame($0) }
        }
        results.airing = gamesFirst(hits(picks.airing, isLater: false))
        results.later = gamesFirst(hits(picks.later, isLater: true))
        return results.withoutOwnShows()
    }

    private func matchup(in program: LiveProgram, year: Int) -> LiveMatchup? {
        LiveMatchup.read(program, year: year) { matchup(in: $0, isFeed: $1, year: year) }
    }

    /// Kept, since the next letter finds most of the same names again.
    private func matchup(in name: String, isFeed: Bool = false, year: Int) -> LiveMatchup? {
        if let known = matchups[name] { return known }
        if matchups.count > 2000 { matchups = [:] }
        let found = LiveMatchup(name, isFeed: isFeed, year: year)
        matchups[name] = .some(found)
        return found
    }
}

/// Reads the names of feeds that carry one event: "US (VORN+ 017) | Akron vs. Drake (2026-12-30 12:00:25)".
// providers leave them in the list for months after the event.
struct LiveEventName {
    /// Days since 1970.
    let today: Int

    /// Providers write times of the US and of Europe without saying which, so a day ends late.
    init(now: Date) { today = Int((now.timeIntervalSince1970 / 3600 - 12) / 24) }

    static let someDay = 1000

    /// "OVAL+ / QCN extra 27: NO EVENT", or a program with the name "No Game Today".
    static func isFree(_ name: String) -> Bool { name.contains(/(?i)\bno (scheduled )?(event|game)/) }

    /// The rest of a program's name that only tells about a later one: "Next Game: Pistons @ Warriors on 2026-12-30 at 10:00PM EST",
    /// "Upcoming (Warriors v Pistons (2026-12-30 22:00:00))".
    static func notice(_ name: String) -> String? {
        // this runs for each program that fits, and most start with another letter.
        guard let first = name.utf8.first, "NnUu".utf8.contains(first) else { return nil }
        return name.firstMatch(of: /^(?i)(?:next (?:game|event|match)|upcoming) ?[:(\-|]\s*/).map { String(name[$0.range.upperBound...]) }
    }

    /// 0 for one of these days or without a date, and `someDay` for a free slot. Nil when the event is over.
    func days(until name: String) -> Int? {
        if Self.isFree(name) { return Self.someDay }
        // "End | Hawks vs. Trail Blazers | 30-12-2026".
        if name.contains(/^(?i)end ?\|/) { return nil }
        guard let away = away(name) else { return 0 }
        return away < 0 ? nil : away <= 2 ? 0 : away
    }

    /// How many days from now the date in a name is.
    func away(_ name: String) -> Int? {
        if let date = name.firstMatch(of: /\b(20\d\d)-(\d\d)-(\d\d)\b/) { return since(date.1, date.2, date.3) }
        if let date = name.firstMatch(of: /\b(\d\d)-(\d\d)-(20\d\d)\b/) { return since(date.3, date.2, date.1) }
        let months = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"]
        let found = name.firstMatch(of: /(?i)\b(\d{1,2})(?:st|nd|rd|th)? (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\b/).map { ($0.1, $0.2) }
            ?? name.firstMatch(of: /(?i)\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]* (\d{1,2})\b/).map { ($0.2, $0.1) }
        guard let found, let day = Int(found.0), let month = months.firstIndex(of: found.1.lowercased()) else { return nil }
        // no year, so it is the nearest one.
        let year = Int(Double(today) / 365.2425) + 1970
        return (year - 1...year + 1).map { Self.day($0, month + 1, day) - today }.min { abs($0) < abs($1) }
    }

    private func since(_ year: Substring, _ month: Substring, _ day: Substring) -> Int? {
        guard let year = Int(year), let month = Int(month), let day = Int(day) else { return nil }
        return Self.day(year, month, day) - today
    }

    /// Days since 1970, with the year counted from March so that a leap day comes last.
    static func day(_ year: Int, _ month: Int, _ day: Int) -> Int {
        let year = month <= 2 ? year - 1 : year
        return 365 * year + year / 4 - year / 100 + year / 400 + (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1 - 719_468
    }
}

/// The server's whole channel list, with the copies of each channel.
struct LiveChannelList: Sendable {
    /// Where to read a channel's programs.
    struct Schedule: Sendable {
        let identity: String
        let channelID: String
    }

    private(set) var channels: [LiveChannel] = []
    /// How much of the server's list it has.
    private(set) var read = 0
    private(set) var isWhole = false
    private(set) var date = Date.distantPast
    /// The first copy of each channel, and for each row the one after it.
    private var first: [String: Int] = [:]
    private var last: [String: Int] = [:]
    private var next: [Int] = []

    var identities: some Collection<String> { first.keys }

    mutating func append(_ page: LiveChannelPage) {
        read += page.read
        for var channel in page.channels {
            let airs = channel.airs
            // it is over in an hour. the book has the programs.
            channel.current = nil
            channel.airs = airs
            let row = channels.count
            if let last = last[channel.identity] { next[last] = row } else { first[channel.identity] = row }
            last[channel.identity] = row
            next.append(row)
            channels.append(channel)
        }
    }

    mutating func finish(at date: Date = .now) { (isWhole, self.date) = (true, date) }

    func row(of identity: String) -> Int? { first[identity] }

    func versions(of identity: String) -> [LiveChannel] {
        guard var row = first[identity] else { return [] }
        var versions = [channels[row]]
        while next[row] != row {
            row = next[row]
            versions.append(channels[row])
        }
        return versions
    }

    /// The copy of each channel that has a guide.
    var schedules: [Schedule] {
        var seen: Set<String> = []
        return channels.compactMap { $0.airs && seen.insert($0.identity).inserted ? Schedule(identity: $0.identity, channelID: $0.id) : nil }
    }

    // MARK: File

    /// What was read from the names is only good for the app and the region that read them.
    private static let reader = "1 \(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "") \(Locale.current.region?.identifier ?? "")"

    @concurrent
    func save(to file: URL) async {
        var text = "\(Self.reader)\t\(read)\t\(isWhole ? 1 : 0)\t\(date.timeIntervalSince1970)\n"
        text.reserveCapacity(channels.count * 220)
        func add(_ field: String) {
            text += LiveProgramBook.plain(field)
            text += "\t"
        }
        for channel in channels {
            for field in [channel.id, channel.serverName, channel.plainName, channel.identity, channel.number ?? "", channel.logo?.tag ?? "", channel.group ?? ""] { add(field) }
            text += "\(channel.quality.size?.rawValue ?? -1)\t\(channel.isFavorite ? 1 : 0)\t\(channel.airs ? 1 : 0)\n"
        }
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? Data(text.utf8).write(to: file, options: .atomic)
    }

    @concurrent
    static func open(_ file: URL) async -> LiveChannelList? {
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return nil }
        let lines = text.split(separator: "\n")
        guard let head = lines.first?.split(separator: "\t"), head.count == 4, let read = Int(head[1]), let date = Double(head[3]) else { return nil }
        let isSame = head[0] == reader
        var list = LiveChannelList()
        let channels = await sideBySide(Array(lines.dropFirst())) { lines in lines.compactMap { line -> LiveChannel? in
            let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            guard fields.count == 10 else { return nil }
            let logo = fields[5].nonBlank.map { ImageRef(itemID: fields[0], kind: .primary, tag: $0) }
            guard isSame else {
                // a new version can know the names better.
                var channel = LiveChannel(id: fields[0], name: fields[1], number: fields[4].nonBlank, logo: logo, isFavorite: fields[8] == "1", group: fields[6].nonBlank)
                channel.airs = fields[9] == "1"
                return channel
            }
            return LiveChannel(id: fields[0], serverName: fields[1], plainName: fields[2], identity: fields[3],
                               quality: ChannelQuality(size: Int(fields[7]).flatMap(ChannelQuality.Size.init)), number: fields[4].nonBlank, logo: logo,
                               isFavorite: fields[8] == "1", group: fields[6].nonBlank, airs: fields[9] == "1")
        } }
        list.append(LiveChannelPage(channels: channels, total: 0, read: read))
        if head[2] == "1" { list.finish(at: Date(timeIntervalSince1970: date)) }
        return list
    }
}
