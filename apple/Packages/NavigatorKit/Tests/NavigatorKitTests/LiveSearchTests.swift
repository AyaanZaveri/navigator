import Foundation
@testable import NavigatorKit
import Testing

private let now = Date(timeIntervalSince1970: 1_800_000_000)

private func program(_ name: String, _ from: Double, _ to: Double, on channel: String, episode: String? = nil, about: String? = nil) -> LiveProgram {
    LiveProgram(id: "\(channel) \(name) \(from)", channelID: channel, name: name, episodeTitle: episode, overview: about,
                start: now.addingTimeInterval(from * 3600), end: now.addingTimeInterval(to * 3600))
}

struct LiveQueryTests {
    private func fit(_ term: String, _ text: String, inside: Bool = false) -> LiveQuery.Fit? { LiveQuery(term)?.fit(text, inside: inside) }

    @Test func aWordFitsFromItsStart() {
        #expect(fit("espn", "ESPN") == .exact)
        #expect(fit("ESPN", "ESPN2 HD") == .start)
        #expect(fit("espn", "ESPN+") == .start)
        #expect(fit("lakers", "NBA: Rockets at Lakers") == .word)
        #expect(fit("lakers rockets", "NBA: Rockets at Lakers") == .scattered)
        #expect(fit("lakers celtics", "NBA: Rockets at Lakers") == nil)
        #expect(fit("tsn", "Spectrum Sportsnet") == nil)
        #expect(fit("sportsnet", "SkySportsnet", inside: true) == .inside)
        #expect(LiveQuery(" - ") == nil)
    }

    @Test func spacesAndMarksDoNotMatter() {
        #expect(fit("cp24", "CP 24") == .exact)
        #expect(fit("cp 24", "CA | CP24") == .word)
        #expect(fit("skynews", "Sky News UK") == .start)
        #expect(fit("greys anatomy", "Grey’s Anatomy") == .exact)
        #expect(fit("pokemon", "POKÉMON Horizons") == .start)
        #expect(fit("Fútbol", "Noche de FUTBOL") == .word)
        #expect(fit("россия", "РОССИЯ 1") == .start)
        // a short word does not run into the next one.
        #expect(fit("one", "On Edge") == nil)
    }

    @Test func shortNamesAreWrittenOut() {
        #expect(fit("f1", "Formula 1 Grand Prix") == .start)
        #expect(fit("f1", "F1 TV") == .start)
        #expect(fit("epl", "Live: Premier League") == .word)
        #expect(fit("man utd", "Manchester United v Arsenal") == .start)
        #expect(fit("man united", "Manchester United v Arsenal") == .start)
    }
}

struct LiveProgramBookTests {
    private func matches(_ term: String, _ book: LiveProgramBook) throws -> [LiveProgramBook.Match] {
        book.matches(try #require(LiveQuery(term)), on: book.places.keys.sorted(), now: now, until: now.addingTimeInterval(24 * 3600))
    }

    @Test func aSearchFindsWhatIsOnAndTheNextTime() throws {
        var book = LiveProgramBook()
        book.put([program("Friends", -1, 0, on: "a"), program("Friends", 0, 1, on: "a"), program("Friends", 1, 2, on: "a"), program("News", 2, 3, on: "a"),
                  program("Friends", 30, 31, on: "a")], for: "a")
        book.put([program("Seinfeld", 0, 1, on: "b", about: "Four friends in New York."), program("Friends", 5, 6, on: "b"), program("Friends", 6, 7, on: "b")], for: "b")
        let found = try matches("friends", book)
        #expect(found.map(\.key) == ["a", "b", "b"])
        #expect(found.map { $0.program.start.timeIntervalSince(now) / 3600 } == [0, 0, 5])
        #expect(found.map(\.rank) == [.title, .overview, .title])
    }

    @Test func aMatchCanBeInAnyPart() throws {
        var book = LiveProgramBook()
        book.put([program("NBA Basketball", 0, 1, on: "a", episode: "Rockets\tat Lakers", about: "Live from\nLos Angeles.")], for: "a")
        #expect(try matches("lakers", book).map(\.rank) == [.episode])
        #expect(try matches("nba lakers", book).map(\.rank) == [.episode])
        #expect(try matches("basketball nba", book).map(\.rank) == [.titleWords])
        #expect(try matches("los angeles", book).map(\.rank) == [.overview])
        #expect(try matches("lakers", book)[0].program.episodeTitle == "Rockets at Lakers")
    }

    @Test func aBookOnDiskIsTheSame() throws {
        let base = FileManager.default.temporaryDirectory.appending(path: "book-\(UUID().uuidString)")
        var book = LiveProgramBook()
        book.put([program("Old", 0, 1, on: "a")], for: "a")
        book.put([program("New", 0, 1, on: "a", about: "é")], for: "a")
        _ = try book.compacted().save(to: base)
        let saved = try #require(LiveProgramBook.open(base))
        #expect(saved.programs(on: "a").map(\.name) == ["New"])
        #expect(saved.airing(on: "a", at: now)?.overview == "é")
        #expect(try matches("old", saved).isEmpty)
    }
}

/// A server with a list of channels, their schedules, and a search that can be slow or silent.
private actor Server: LiveTVSource {
    var channels: [LiveChannel]
    var programs: [LiveProgram]
    /// Channels in one answer, whatever the request asks for.
    var most = Int.max
    var isDown = false
    var channelRequests: [Int] = []
    var scheduleRequests: [[String]] = []
    var extra: [LiveChannel] = []
    var found: [LiveProgram] = []

    init(_ channels: [LiveChannel], programs: [LiveProgram] = []) { (self.channels, self.programs) = (channels, programs) }
    func answer(atMost most: Int) { self.most = most }
    func go(down: Bool) { isDown = down }
    func find(_ extra: [LiveChannel], _ found: [LiveProgram] = []) { (self.extra, self.found) = (extra, found) }
    func change(_ channels: [LiveChannel]) { self.channels = channels }

    func hasLiveTV() async throws -> Bool { true }
    func liveGroups() async throws -> [LiveChannelGroup] { [] }
    func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage {
        if isDown { throw URLError(.timedOut) }
        channelRequests.append(startIndex)
        let page = channels.dropFirst(startIndex).prefix(min(limit, most)).map { channel in
            var channel = channel
            channel.current = programs.first { $0.channelID == channel.id && $0.isAiring(at: now) }
            return channel
        }
        // some servers count only a page ahead.
        return LiveChannelPage(channels: Array(page), total: min(channels.count, startIndex + page.count + 1))
    }
    func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram] {
        if isDown { throw URLError(.timedOut) }
        scheduleRequests.append(channelIDs)
        return programs.filter { channelIDs.contains($0.channelID) && $0.end > from && $0.start < to }
    }
    func setLiveFavorite(_ favorite: Bool, channelID: String) async throws {}
    func searchLiveChannels(_ term: String) async throws -> [LiveChannel] {
        if isDown { throw URLError(.timedOut) }
        return extra
    }
    func searchLivePrograms(_ term: String) async throws -> [LiveProgram] { found }
}

struct LiveEventNameTests {
    @Test func anEventThatIsOverIsLeftOut() {
        // friday 15 january 2027, 08:00 utc.
        let names = LiveEventName(now: now)
        #expect(names.days(until: "US (ESPN+ 009) | Dayton vs. George Mason (2027-01-15 12:00:10)") == 0)
        #expect(names.days(until: "US (ESPN+ 009) | Dayton vs. George Mason (2027-01-13 12:00:10)") == nil)
        // it is still the evening of the 14th in the US.
        #expect(names.days(until: "BIG10+ 07: Basketball Thu @ Jan 14 11:30PM ET") == 0)
        #expect(names.days(until: "Next | Fulham vs. Arsenal | 30-12-2026 | 20:12 (GMT)") == nil)
        #expect(names.days(until: "UEFA | 32 - ARSENAL - BILBAO | Sat 09 Aug 15:45") == nil)
        #expect(names.days(until: "FA Player 07 : Arsenal vs Bristol City // UK Sun 24 Jan 4:00pm") == 10)
        #expect(names.days(until: "BigTen 69 | Oregon v Washington St. | Basketball (W) | Fri 6th Nov 10:00PM") == nil)
        #expect(names.days(until: "SEC+ / ACC extra 34: NO EVENT") == LiveEventName.someDay)
        #expect(names.days(until: "NHL 05: 10pm Maple Leafs @ Kings") == 0)
    }
}

struct LiveSearchIndexTests {
    private let channels = [
        LiveChannel(id: "1", name: "US: ESPN HD", group: "SPORTS"), LiveChannel(id: "2", name: "US: TNT"), LiveChannel(id: "3", name: "US| ESPN FHD", group: "SPORTS"),
        LiveChannel(id: "4", name: "US: ESPN2"), LiveChannel(id: "5", name: "US: TBS"), LiveChannel(id: "6", name: "US: Spectrum Sportsnet"),
        LiveChannel(id: "7", name: "US (ESPN+ 009) | Lakers vs. Suns (2027-01-10 12:00:10)"), LiveChannel(id: "8", name: "US (ESPN+ 010) | Lakers vs. Heat (2027-01-16 12:00:10)"),
        LiveChannel(id: "9", name: "ESPN+ 34: NO EVENT"),
    ]
    private let programs = [
        program("SportsCenter", 0, 1, on: "3"), program("NBA: Rockets at Lakers", 0, 2, on: "2"), program("Lakers Tonight", 3, 4, on: "3"),
        program("Friends", 0, 0.5, on: "5"), program("Movie", 0.5, 3, on: "5", about: "The Lakers of 1987."),
    ]

    private func index(_ server: Server, file: URL? = nil, pageSize: Int = 4) -> LiveSearchIndex {
        LiveSearchIndex(source: server, file: file, ages: .init(), rests: [.milliseconds(1)], pageSize: pageSize)
    }

    private func search(_ index: LiveSearchIndex, _ term: String, hidden: Set<String> = [], favorites: Set<String> = []) async -> LiveSearchResults {
        await index.search(term, hidden: hidden, favorites: favorites, now: now)
    }

    @Test func aSearchFindsChannelsAndPrograms() async {
        let index = index(Server(channels, programs: programs))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        #expect(await index.isComplete)

        let espn = await search(index, "espn")
        // the copies are one, its program is under the name, and the slot without an event is last.
        #expect(espn.channels.map(\.channel.id) == ["1", "4", "8", "9"])
        #expect(espn.channels[0].channel.versions.map(\.id) == ["1", "3"])
        #expect(espn.channels[0].channel.current?.name == "SportsCenter")

        let lakers = await search(index, "lakers")
        #expect(lakers.channels.map(\.channel.id) == ["8"])
        #expect(lakers.airing.map(\.channel.id) == ["2"])
        #expect(lakers.airing[0].channel.current?.name == "NBA: Rockets at Lakers")
        #expect(lakers.later.map(\.program?.name) == ["Lakers Tonight", "Movie"])
        #expect(lakers.timetable.map(\.program?.name) == ["Lakers Tonight", "Movie"])
        // a word in a description stays out of the row over the titles.
        // the next program comes before a channel that only has the word in its name.
        #expect(lakers.best(3).map(\.channel.id) == ["2", "1", "8"])
        #expect(lakers.best(1).map(\.channel.id) == ["2"])
        #expect(await search(index, "1987").best(3).map(\.program?.name) == ["Movie"])
        #expect(await search(index, "nothing at all").isEmpty)
    }

    // parity: search.live-games
    /// Every cartoon with "Thunder" in its name starts before the game, and one search has only sixty of them.
    @Test func aTeamsGameHasRoomBesideCartoons() async {
        let channels = (1...90).map { LiveChannel(id: "\($0)", name: "US: STATION \($0)") }
        let index = index(Server(channels, programs: (1...90).map { program("Movie", 0, 1, on: "\($0)") } + (1...89).map { program("Thundercats \($0)", 1, 2, on: "\($0)") } + [program("NBA: Heat at Thunder", 20, 22, on: "90")]))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        let found = await search(index, "thunder")
        #expect(found.later.count == LiveSearchResults.limit + 1 && found.later.first?.program?.name == "NBA: Heat at Thunder")
        #expect(await search(index, "thunderc").later.count == LiveSearchResults.limit)
    }

    // parity: search.live-games
    @Test func aTeamsGameLeadsAndANoteIsNoProgram() async {
        let channels = (1...7).map { LiveChannel(id: "\($0)", name: "US: STATION \(["A", "B", "C", "D", "E", "F", "G"][$0 - 1])") }
        let index = index(Server(channels, programs: [
            program("Lakers Tonight", 0, 1, on: "1"), program("NBA: Rockets at Lakers", 0, 2, on: "2"),
            // a day without a game has the next one in its description.
            program("No Game Today", 0, 2, on: "3", about: "Next Game: Lakers @ Suns on 2027-01-18 at 08:30PM EST"),
            program("Next Game: Lakers @ Suns on 2027-01-18 at 08:30PM EST", 0, 5, on: "4"), program("Next Game: Lakers @ Suns on 2027-01-18 at 08:30PM EST", 5, 9, on: "5"),
            // and one about a game that is over.
            program("Next Game: Heat @ Lakers on 2027-01-12 at 08:30PM EST", 0, 5, on: "6"),
            program("News", 0, 1, on: "7"), program("News", 0, 1, on: "5"), program("Lakers Pregame", 3, 4, on: "7"), program("NBA: Heat at Lakers", 4, 6, on: "7"),
        ]))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        let found = await search(index, "lakers")
        #expect(found.airing.map(\.channel.id) == ["2", "1", "4"])
        #expect(found.later.map(\.program?.name) == ["NBA: Heat at Lakers", "Lakers Pregame"])
        #expect(found.timetable.map(\.program?.name) == ["Lakers Pregame", "NBA: Heat at Lakers"])
        let rows = found.grouped(now: now)
        #expect(rows.airing.map(\.title) == ["Rockets at Lakers", "Lakers Tonight"] && rows.channels.map(\.title) == ["Lakers at Suns"])
    }

    @Test func theRowsLeadWithWhatTheViewerLooksFor() {
        func hit(_ id: String, _ name: String, on current: String? = nil, isNamesake: Bool = false) -> LiveSearchHit {
            var channel = LiveChannel(id: id, name: name)
            channel.current = current.map { program($0, 0, 1, on: id) }
            return LiveSearchHit(channel: channel, isNamesake: isNamesake)
        }
        func show(_ id: String, _ name: String, isLater: Bool = false, isMention: Bool = false) -> LiveSearchHit {
            LiveSearchHit(channel: LiveChannel(id: id, name: "TV \(id)"), program: program(name, isLater ? 3 : 0, 4, on: id), isLater: isLater, isMention: isMention)
        }
        let idle = hit("1", "NBA: LOS ANGELES LAKERS", on: "No Game Today"), sports = hit("2", "Sportsnet - Lakers", on: "Business")
        let game = show("3", "Lakers v Rockets"), next = show("4", "Backstage: Lakers", isLater: true)
        #expect(idle.isIdle && !sports.isIdle && !game.isIdle)

        // a channel without a game leaves its row to the next program.
        let lakers = LiveSearchResults(channels: [idle, sports], airing: [game, show("5", "A Dog", isMention: true)], later: [next])
        #expect(lakers.best(3).map(\.channel.id) == ["3", "4", "2"])
        #expect(lakers.best(9).map(\.channel.id) == ["3", "4", "2", "1"])
        #expect(lakers.isOnNow && lakers.startsWithPrograms)

        // no game is on: a channel, and then the next program.
        #expect(LiveSearchResults(channels: [idle, sports, hit("6", "Lakers 2")], later: [next]).best(3).map(\.channel.id) == ["2", "4", "6"])

        let espn = LiveSearchResults(channels: [hit("7", "ESPN", isNamesake: true)], airing: [game])
        #expect(espn.best(3).map(\.channel.id) == ["7", "3"])
        #expect(!espn.startsWithPrograms)
        // a channel called what was typed has one row, and not one more for each of its shows with its name in them.
        func dayside(_ channel: LiveChannel) -> LiveSearchHit {
            LiveSearchHit(channel: channel, program: program("CP24 Dayside", 3, 4, on: channel.id), isLater: true)
        }
        let cp24 = hit("8", "CP 24", isNamesake: true)
        let own = LiveSearchResults(channels: [cp24]).adding(LiveSearchResults(later: [dayside(cp24.channel), dayside(LiveChannel(id: "9", name: "CTV"))]))
        #expect(own.best(3).map(\.channel.id) == ["8", "9"] && own.count == 2)

        // only later, or only a channel without a game: a film of that name leads.
        #expect(!LiveSearchResults(channels: [idle], later: [next]).isOnNow)
        #expect(!LiveSearchResults(airing: [show("5", "A Dog", isMention: true)]).isOnNow)
        // one show on many stations has one row before it has two.
        #expect(LiveSearchResults(airing: ["1", "2", "3"].map { show($0, "News") } + [game]).best(3).map(\.program?.name) == ["News", "Lakers v Rockets", "News"])

        // a guide that calls every game the same name has the teams in the episode's title, so two games are two shows.
        func basketball(_ id: String, _ episode: String, isEpisode: Bool = true) -> LiveSearchHit {
            LiveSearchHit(channel: LiveChannel(id: id, name: "TV \(id)"), program: program("NBA Basketball", 0, 4, on: id, episode: episode), isEpisode: isEpisode)
        }
        let games = LiveSearchResults(airing: [basketball("1", "Rockets at Lakers"), basketball("2", "Rockets at Lakers"), basketball("3", "Lakers at Suns")])
        #expect(games.best(3).map(\.title) == ["NBA Basketball: Rockets at Lakers", "NBA Basketball: Lakers at Suns", "NBA Basketball: Rockets at Lakers"])
        #expect(basketball("1", "Rockets at Lakers", isEpisode: false).title == "NBA Basketball")
        #expect(idle.title == nil)
    }

    @Test func channelsOfOneNameSayWhereTheyAreFrom() async throws {
        let index = index(Server([LiveChannel(id: "1", name: "US: ESPN"), LiveChannel(id: "2", name: "UK: ESPN HD"),
                                  LiveChannel(id: "3", name: "US: ESPN News"), LiveChannel(id: "4", name: "Carib-Hub | ESPN (Caribbean)")]))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        let found = await search(index, "espn")
        let named = Dictionary(grouping: found.channels.map(\.channel), by: \.name).filter { $0.value.count > 1 }
        #expect(found.sharedNames == Set(named.keys))
        let home = Locale(identifier: "en_US")
        #expect(LiveChannel(id: "1", name: "US: ESPN").country(in: home) == nil)
        #expect(LiveChannel(id: "2", name: "UK: ESPN").country(in: home) == "United Kingdom")
        #expect(LiveChannel(id: "2", name: "UK: ESPN").country(in: Locale(identifier: "en_GB")) == nil)
        #expect(LiveChannel(id: "4", name: "Carib-Hub | ESPN (Caribbean)").country(in: home) == "Caribbean")
    }

    @Test func aFeedForOneEventHasBothNames() throws {
        let feed = try #require(LiveChannel(id: "1", name: "NHL 05: 10pm Maple Leafs @ Kings").event)
        #expect(feed == ("NHL 05", "10pm Maple Leafs @ Kings"))
        #expect(LiveChannel(id: "3", name: "NFL SD 04: 1pm Saints at Falcons").event?.feed == "NFL SD 04")
        #expect(LiveChannel(id: "4", name: "US (ESPN+ 131) | Packers vs. Bears (2026-12-30 20:00:30)").event?.feed == "US (ESPN+ 131)")
        #expect(LiveChannel(id: "2", name: "US: ESPN").event == nil)
    }

    @Test func hiddenGroupsStayOutAndFavoritesLead() async {
        let index = index(Server(channels, programs: programs))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        #expect(await search(index, "espn", hidden: ["SPORTS"]).channels.map(\.channel.id) == ["4", "8", "9"])
        #expect(await search(index, "sportscenter", hidden: ["SPORTS"]).isEmpty)
        let second = LiveChannel(id: "x", name: "US: ESPN2").identity
        // the exact name is still first.
        #expect(await search(index, "espn", favorites: [second]).channels.first?.channel.id == "1")
        #expect(await search(index, "esp", favorites: [second]).channels.first?.channel.id == "4")
    }

    @Test func aServerWithItsOwnLimitLosesNoChannel() async {
        let many = (0..<230).map { LiveChannel(id: "c\($0)", name: "Channel number\($0)x") }
        let server = Server(many)
        await server.answer(atMost: 20)
        let index = index(server, pageSize: 50)
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        #expect(await search(index, "number229x").channels.map(\.channel.id) == ["c229"])
        #expect(await index.isComplete)
        let asked = await server.channelRequests
        #expect(Set(asked).count == asked.count)
    }

    @Test func theNextLaunchHasItAtOnce() async throws {
        let file = FileManager.default.temporaryDirectory.appending(path: "search-\(UUID().uuidString)/index")
        let server = Server(channels, programs: programs)
        let first = index(server, file: file)
        await first.prepare(forSearch: false, now: now)
        await first.wait()
        await server.go(down: true)
        let next = index(server, file: file)
        await next.prepare(forSearch: true, now: now)
        await next.wait()
        #expect(await next.isComplete)
        let found = await search(next, "espn")
        #expect(found.channels[0].channel.versions.map(\.id) == ["1", "3"])
        #expect(found.channels[0].channel.current?.name == "SportsCenter")
        #expect(await search(next, "lakers").later.first?.program?.name == "Lakers Tonight")

        await next.close()
        #expect(try FileManager.default.contentsOfDirectory(atPath: file.deletingLastPathComponent().path(percentEncoded: false)).isEmpty)
        #expect(await search(next, "espn").isEmpty)
    }

    @Test func anOldListAnswersUntilTheNewOneIsWhole() async {
        let server = Server(channels, programs: programs)
        let index = index(server)
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        await server.change([LiveChannel(id: "10", name: "US: CNN")])
        let tomorrow = Date.now.addingTimeInterval(25 * 3600)
        await index.prepare(forSearch: true, now: tomorrow)
        await index.wait()
        #expect(await search(index, "espn").isEmpty)
        #expect(await search(index, "cnn").channels.map(\.channel.id) == ["10"])
    }

    @Test func aNameThatStartsWithTheSearchComesFirst() async {
        let names = ["SPORTSNET ONE", "CA | TSN 2", "TSN 1", "Spectrum Sportsnet", "TSN+", "CA: Tsn 4K"]
        let found = await index(Server([])).results("tsn ", channels: names.map { LiveChannel(id: $0, name: $0) }, programs: [], hidden: [], favorites: [], now: now)
        // the server finds letters in the middle of a word too. those go last.
        #expect(found.channels.map(\.channel.id) == ["CA | TSN 2", "TSN 1", "TSN+", "CA: Tsn 4K", "SPORTSNET ONE", "Spectrum Sportsnet"])
    }

    @Test func aServerThatStopsLeavesWhatWasRead() async {
        let server = Server(channels, programs: programs)
        let index = index(server)
        await server.go(down: true)
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        #expect(await !index.isComplete)
        #expect(await search(index, "espn").isEmpty)
    }
}

@MainActor
struct LiveSearchStoreTests {
    private func until(_ condition: () -> Bool) async {
        for _ in 0..<400 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    private func store(_ server: Server, network: @escaping @Sendable () -> LiveSearchIndex.Network = { .free }) -> LiveSearchStore {
        LiveSearchStore(source: server, index: LiveSearchIndex(source: server, file: nil, network: network, ages: .init(), rests: []), settle: .milliseconds(20))
    }

    @Test func theServerAddsToTheEnd() async {
        let server = Server([LiveChannel(id: "1", name: "US: ESPN"), LiveChannel(id: "2", name: "US: TNT")])
        await server.find([LiveChannel(id: "1", name: "US: ESPN"), LiveChannel(id: "3", name: "US: ESPN News")], [program("ESPN Special", 0, 1, on: "2")])
        let store = store(server)
        await store.index.prepare(forSearch: true, now: now)
        await store.index.wait()
        let task = Task { await store.search("espn", hidden: [], favorites: [], now: { now }) }
        await until { store.results.channels.count == 1 }
        #expect(!store.isWaiting)
        await until { store.results.channels.count == 2 }
        #expect(store.results.channels.map(\.channel.id) == ["1", "3"])
        #expect(store.results.airing.map(\.channel.id) == ["2"])
        #expect(!store.isLate)
        task.cancel()
    }

    @Test func nothingOpensOverASettledPage() async {
        let server = Server([LiveChannel(id: "2", name: "US: TNT")])
        await server.find([LiveChannel(id: "3", name: "US: ESPN News")])
        let store = store(server)
        await store.index.prepare(forSearch: true, now: now)
        await store.index.wait()
        let task = Task { await store.search("espn", hidden: [], favorites: [], now: { now }) }
        await until { !store.results.isEmpty }
        #expect(store.isLate)
        task.cancel()
    }

    @Test func typingOnDoesNotOpenAndCloseThePlace() async {
        let store = store(Server([LiveChannel(id: "1", name: "US: TNT")]))
        await store.index.prepare(forSearch: true, now: now)
        await store.index.wait()
        #expect(store.isWaiting(for: "t"))
        let task = Task { await store.search("tnt", hidden: [], favorites: [], now: { now }) }
        await until { !store.results.isEmpty }
        // the last answer stays until the next one.
        #expect(!store.isWaiting(for: "tnt") && !store.isWaiting(for: "tn"))
        task.cancel()
        let other = Task { await store.search("espn", hidden: [], favorites: [], now: { now }) }
        await until { store.results.term == "espn" }
        #expect(!store.isWaiting(for: "espn") && !store.isWaiting(for: "ESPN2") && store.isWaiting(for: "tnt"))
        other.cancel()
        // a search without a letter has an answer too.
        let last = Task { await store.search("!", hidden: [], favorites: [], now: { now }) }
        await until { store.results.term == "!" }
        #expect(!store.isWaiting(for: "!"))
        last.cancel()
    }

    @Test func theFilterStaysWhileTheViewerTypes() async {
        let titles = SearchStore()
        for filter in [SearchFilter.live, .movie] {
            titles.selectFilter(filter)
            // ends before anything is asked.
            let task = Task { await titles.search("lake") }
            await until { titles.results.term == "lake" }
            #expect(titles.filter == filter)
            task.cancel()
            await task.value
            await titles.search("")
            #expect(titles.filter == .all)
        }
    }

    @Test func aFirstSearchWaitsForTheServer() async {
        let server = Server([LiveChannel(id: "3", name: "US: ESPN News")], programs: [program("Tennis", -1, 1, on: "3")])
        await server.find([LiveChannel(id: "3", name: "US: ESPN News")])
        // low data mode: the index never fills.
        let store = store(server) { .nothing }
        let task = Task { await store.search("espn", hidden: [], favorites: [], now: { now }) }
        await until { store.isWaiting }
        #expect(store.isWaiting)
        await until { !store.isWaiting }
        #expect(!store.isLate)
        await until { store.results.channels.first?.channel.current != nil }
        #expect(store.results.channels.first?.channel.current?.name == "Tennis")
        task.cancel()
        await store.search(" ", hidden: [], favorites: [])
        #expect(store.results.isEmpty)
    }
}

@MainActor
struct LiveGuideFilterTests {
    private func until(_ condition: () -> Bool) async {
        for _ in 0..<400 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    /// A model whose index has every channel, with programs that start `from` hours from now.
    private func model(_ programs: [(name: String, from: Double, to: Double, channel: String)]) async throws -> LiveTVModel {
        let clock = Date.now
        let channels = ["ESPN", "TNT", "TBS", "Bravo"].enumerated().map { place, name in
            var channel = LiveChannel(id: "\(place + 1)", name: "US: \(name)")
            channel.airs = true
            return channel
        }
        let server = Server(channels, programs: programs.map {
            LiveProgram(id: "\($0.channel)-\($0.name)", channelID: $0.channel, name: $0.name, start: clock.addingTimeInterval($0.from * 3600), end: clock.addingTimeInterval($0.to * 3600))
        })
        let defaults = try #require(UserDefaults(suiteName: "guide-filter-\(UUID().uuidString)"))
        let model = LiveTVModel(source: server, accountKey: "test", defaults: defaults)
        await model.start()
        await model.prepareSearch(opened: true)
        await model.finder.index.wait()
        return model
    }

    private func names(_ guide: LiveGuideStore?) -> [String] {
        (0..<(guide?.total ?? 0)).compactMap { guide?.channel(at: $0)?.name }
    }

    @Test func aSearchLeavesWhatFitsInTheGuide() async throws {
        let model = try await model([("ESPN Special", -1, 1, "2"), ("Movie", -1, 1, "3"), ("ESPN Classics", 3, 4, "4")])
        #expect(model.found == nil)
        let task = Task { await model.filterGuide("espn") }
        await until { model.found != nil }
        let found = try #require(model.found)
        // the channel and what is on now. a program of tonight is not on the first screen.
        #expect(names(found) == ["US: ESPN", "US: TNT"])
        #expect(found.hasLater)
        #expect(found.phase == .loaded)
        #expect(found.opensAt == nil)
        // what is on is there before any schedule.
        let special = try #require(found.program(on: "2", at: .now))
        #expect(special.name == "ESPN Special" && found.isMatch(special))
        #expect(!found.isMatch(LiveProgram(id: "x", channelID: "3", name: "Movie", start: .now, end: .now)))
        // the search in the search tab has nothing to do with it.
        #expect(model.finder.results.isEmpty)
        // the server's answer has the same channels, so the guide on screen stays.
        try await Task.sleep(for: .milliseconds(400))
        #expect(model.found === found)
        task.cancel()
        await model.filterGuide("")
        #expect(model.found == nil)
        #expect(names(model.guide).count == 4)
    }

    @Test func aProgramThatStartsSoonIsInTheGuide() async throws {
        let model = try await model([("News", -1, 1, "2"), ("ESPN Classics", 0.1, 1, "3")])
        let task = Task { await model.filterGuide("espn") }
        await until { model.found != nil }
        #expect(names(model.found) == ["US: ESPN", "US: TBS"])
        #expect(model.found?.hasLater == false)
        task.cancel()
    }

    @Test func aGuideWithOnlyLaterProgramsOpensAtTheFirst() async throws {
        let model = try await model([("News", -1, 1, "2"), ("Jeopardy!", 5.5, 6, "3"), ("Jeopardy!", 5, 5.5, "2"), ("Jeopardy!", 9, 10, "4")])
        let task = Task { await model.filterGuide("jeopardy") }
        await until { model.found != nil }
        let found = try #require(model.found)
        #expect(names(found) == ["US: TNT", "US: TBS"])
        #expect(abs(try #require(found.opensAt).timeIntervalSinceNow - 5 * 3600) < 60)
        #expect(found.hasLater)
        task.cancel()
    }

    @Test func aSearchWithoutAnAnswerLeavesAnEmptyGuide() async throws {
        let model = try await model([])
        let task = Task { await model.filterGuide("nothing") }
        await until { model.found != nil }
        #expect(model.found?.total == 0)
        #expect(model.found?.phase == .loaded)
        task.cancel()
    }
}

/// How long a search takes in the list and the guide of a real provider, for a machine that has them.
struct LiveSearchSpeedTests {
    static let folder = ProcessInfo.processInfo.environment["NAVIGATOR_LIVE_SAMPLE"].map { URL(filePath: $0) }

    @Test(.enabled(if: folder != nil)) func aProvidersWholeList() async throws {
        let folder = try #require(Self.folder)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .custom { decoder in
            let text = try decoder.singleValueContainer().decode(String.self)
            return try Date(text.replacing(/\.\d+/, with: ""), strategy: .iso8601)
        }
        var pages: [(Int, [LiveChannel])] = [], programs: [LiveProgram] = []
        let clock = ContinuousClock()
        var parsing = Duration.zero
        for file in try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil) {
            let name = file.deletingPathExtension().lastPathComponent
            if name.hasPrefix("channels-"), let start = Int(name.dropFirst(9)) {
                let rows = try decoder.decode(LiveRows.self, from: Data(contentsOf: file)).items ?? []
                parsing += clock.measure { pages.append((start, rows.compactMap(\.channel))) }
            } else if name.hasPrefix("programs-") {
                programs += try decoder.decode(LiveRows.self, from: Data(contentsOf: file)).items?.compactMap(\.program) ?? []
            }
        }
        let now = programs.map(\.start).sorted()[programs.count / 8]
        let server = Sample(channels: pages.sorted { $0.0 < $1.0 }.flatMap(\.1), programs: Dictionary(grouping: programs, by: \.channelID))
        let file = FileManager.default.temporaryDirectory.appending(path: "sample/index")
        let index = LiveSearchIndex(source: server, file: file)
        let filling = await clock.measure { await index.prepare(forSearch: true, now: now); await index.wait() }
        let next = LiveSearchIndex(source: server, file: file)
        let opening = await clock.measure { await next.prepare(forSearch: true, now: .now) }
        print("names \(parsing), filling \(filling), opening \(opening)")
        for term in ["espn", "lakers", "arsenal", "friends", "jeopardy", "cp24", "news", "a", "dune", "sky sports f1", "premier league"] {
            var found = LiveSearchResults()
            let time = await clock.measure { found = await next.search(term, hidden: [], favorites: [], now: now) }
            print("\n\(term): \(time), \(found.channels.count) channels, \(found.airing.count) on, \(found.later.count) later")
            for hit in found.best(3) { print("   \(hit.channel.name) | \(hit.program.map { ($0.start > now ? "LATER " : "NOW ") + $0.name } ?? hit.channel.current?.name ?? "-")") }
        }
    }

    private struct Sample: LiveTVSource {
        let channels: [LiveChannel]
        let programs: [String: [LiveProgram]]
        func hasLiveTV() async throws -> Bool { true }
        func liveGroups() async throws -> [LiveChannelGroup] { [] }
        func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage {
            LiveChannelPage(channels: Array(channels.dropFirst(startIndex).prefix(limit)), total: channels.count)
        }
        func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram] { channelIDs.flatMap { programs[$0] ?? [] } }
        func setLiveFavorite(_ favorite: Bool, channelID: String) async throws {}
    }
}
