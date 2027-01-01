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
        #expect(fit("vorn", "VORN") == .exact)
        #expect(fit("VORN", "VORN2 HD") == .start)
        #expect(fit("vorn", "VORN+") == .start)
        #expect(fit("lakers", "NBA: Pistons at Lakers") == .word)
        #expect(fit("lakers pistons", "NBA: Pistons at Lakers") == .scattered)
        #expect(fit("lakers celtics", "NBA: Pistons at Lakers") == nil)
        #expect(fit("ksn", "Splendor Sparksnet") == nil)
        #expect(fit("sparksnet", "SkySparksnet", inside: true) == .inside)
        #expect(LiveQuery(" - ") == nil)
    }

    @Test func spacesAndMarksDoNotMatter() {
        #expect(fit("mp31", "MP 31") == .exact)
        #expect(fit("mp 31", "CA | MP31") == .word)
        #expect(fit("vornnews", "Vorn News UK") == .start)
        #expect(fit("maras harbour", "Mara’s Harbour") == .exact)
        #expect(fit("pomelon", "POMÉLON Horizons") == .start)
        #expect(fit("Fútbol", "Noche de FUTBOL") == .word)
        #expect(fit("радуга", "РАДУГА 1") == .start)
        // a short word does not run into the next one.
        #expect(fit("one", "On Edge") == nil)
    }

    @Test func shortNamesAreWrittenOut() {
        #expect(fit("f1", "Formula 1 Grand Prix") == .start)
        #expect(fit("f1", "F1 Paddock") == .start)
        #expect(fit("epl", "Live: Premier League") == .word)
        #expect(fit("man utd", "Manchester United v Everton") == .start)
        #expect(fit("man united", "Manchester United v Everton") == .start)
    }
}

struct LiveProgramBookTests {
    private func matches(_ term: String, _ book: LiveProgramBook) throws -> [LiveProgramBook.Match] {
        book.matches(try #require(LiveQuery(term)), on: book.places.keys.sorted(), now: now, until: now.addingTimeInterval(24 * 3600))
    }

    @Test func aSearchFindsWhatIsOnAndTheNextTime() throws {
        var book = LiveProgramBook()
        book.put([program("Neighbors", -1, 0, on: "a"), program("Neighbors", 0, 1, on: "a"), program("Neighbors", 1, 2, on: "a"), program("News", 2, 3, on: "a"),
                  program("Neighbors", 30, 31, on: "a")], for: "a")
        book.put([program("Hillcrest", 0, 1, on: "b", about: "Four neighbors in New York."), program("Neighbors", 5, 6, on: "b"), program("Neighbors", 6, 7, on: "b")], for: "b")
        let found = try matches("neighbors", book)
        #expect(found.map(\.key) == ["a", "b", "b"])
        #expect(found.map { $0.program.start.timeIntervalSince(now) / 3600 } == [0, 0, 5])
        #expect(found.map(\.rank) == [.title, .overview, .title])
    }

    @Test func aMatchCanBeInAnyPart() throws {
        var book = LiveProgramBook()
        book.put([program("NBA Basketball", 0, 1, on: "a", episode: "Pistons\tat Lakers", about: "Live from\nLos Angeles.")], for: "a")
        #expect(try matches("lakers", book).map(\.rank) == [.episode])
        #expect(try matches("nba lakers", book).map(\.rank) == [.episode])
        #expect(try matches("basketball nba", book).map(\.rank) == [.titleWords])
        #expect(try matches("los angeles", book).map(\.rank) == [.overview])
        #expect(try matches("lakers", book)[0].program.episodeTitle == "Pistons at Lakers")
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
        #expect(names.days(until: "US (VORN+ 017) | Akron vs. Drake (2027-01-15 12:00:25)") == 0)
        #expect(names.days(until: "US (VORN+ 017) | Akron vs. Drake (2027-01-13 12:00:25)") == nil)
        // it is still the evening of the 14th in the US.
        #expect(names.days(until: "OVAL10+ 12: Basketball Thu @ Jan 14 11:15PM ET") == 0)
        #expect(names.days(until: "Next | Brentford vs. Everton | 30-12-2026 | 20:14 (GMT)") == nil)
        #expect(names.days(until: "UEFA | 41 - EVERTON - PORTO | Sun 10 Aug 16:30") == nil)
        #expect(names.days(until: "Club Player 12 : Everton vs Brentford // UK Sun 24 Jan 4:00pm") == 10)
        #expect(names.days(until: "OvalTen 52 | Arizona v Portland St. | Basketball (W) | Fri 13th Nov 9:00PM") == nil)
        #expect(names.days(until: "OVAL+ / QCN extra 27: NO EVENT") == LiveEventName.someDay)
        #expect(names.days(until: "NHL 11: 10pm Red Wings @ Kings") == 0)
    }
}

struct LiveSearchIndexTests {
    private let channels = [
        LiveChannel(id: "1", name: "US: VORN HD", group: "SPORTS"), LiveChannel(id: "2", name: "US: ZUM"), LiveChannel(id: "3", name: "US| VORN FHD", group: "SPORTS"),
        LiveChannel(id: "4", name: "US: VORN2"), LiveChannel(id: "5", name: "US: OKO"), LiveChannel(id: "6", name: "US: Splendor Sparksnet"),
        LiveChannel(id: "7", name: "US (VORN+ 017) | Lakers vs. Suns (2027-01-10 12:00:25)"), LiveChannel(id: "8", name: "US (VORN+ 018) | Lakers vs. Heat (2027-01-16 12:00:25)"),
        LiveChannel(id: "9", name: "VORN+ 27: NO EVENT"),
    ]
    private let programs = [
        program("SportsBench", 0, 1, on: "3"), program("NBA: Pistons at Lakers", 0, 2, on: "2"), program("Lakers Tonight", 3, 4, on: "3"),
        program("Neighbors", 0, 0.5, on: "5"), program("Movie", 0.5, 3, on: "5", about: "The Lakers of 1987."),
    ]

    private func index(_ server: Server, file: URL? = nil, pageSize: Int = 4) -> LiveSearchIndex {
        LiveSearchIndex(source: server, file: file, ages: .init(), rests: [.milliseconds(1)], pageSize: pageSize, home: Locale(identifier: "en_CA"))
    }

    private func search(_ index: LiveSearchIndex, _ term: String, hidden: Set<String> = [], favorites: Set<String> = []) async -> LiveSearchResults {
        await index.search(term, hidden: hidden, favorites: favorites, now: now)
    }

    @Test func aSearchFindsChannelsAndPrograms() async {
        let index = index(Server(channels, programs: programs))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        #expect(await index.isComplete)

        let vorn = await search(index, "vorn")
        // the copies are one, its program is under the name, and the slot without an event is last.
        #expect(vorn.channels.map(\.channel.id) == ["1", "4", "8", "9"])
        #expect(vorn.channels[0].channel.versions.map(\.id) == ["1", "3"])
        #expect(vorn.channels[0].channel.current?.name == "SportsBench")

        let lakers = await search(index, "lakers")
        #expect(lakers.channels.map(\.channel.id) == ["8"])
        #expect(lakers.airing.map(\.channel.id) == ["2"])
        #expect(lakers.airing[0].channel.current?.name == "NBA: Pistons at Lakers")
        #expect(lakers.later.map(\.program?.name) == ["Lakers Tonight", "Movie"])
        #expect(lakers.timetable.map(\.program?.name) == ["Lakers Tonight", "Movie"])
        // a word in a description stays out of the row over the titles.
        // the next program comes before a channel that only has the word in its name.
        #expect(lakers.best(3, now: now).map(\.channel.id) == ["2", "1", "8"])
        #expect(lakers.best(1, now: now).map(\.channel.id) == ["2"])
        #expect(await search(index, "1987").best(3, now: now).map(\.program?.name) == ["Movie"])
        #expect(await search(index, "nothing at all").isEmpty)
    }

    // parity: search.live-games
    /// Every cartoon with "Thunder" in its name starts before the game, and one search has only sixty of them.
    @Test func aTeamsGameHasRoomBesideCartoons() async {
        let channels = (1...90).map { LiveChannel(id: "\($0)", name: "US: STATION \($0)") }
        let index = index(Server(channels, programs: (1...90).map { program("Movie", 0, 1, on: "\($0)") } + (1...89).map { program("Thundercubs \($0)", 1, 2, on: "\($0)") } + [program("NBA: Nets at Thunder", 20, 22, on: "90")]))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        let found = await search(index, "thunder")
        #expect(found.later.count == LiveSearchResults.limit + 1 && found.later.first?.program?.name == "NBA: Nets at Thunder")
        #expect(await search(index, "thunderc").later.count == LiveSearchResults.limit)
    }

    // parity: search.live-games
    @Test func aTeamsGameLeadsAndANoteIsNoProgram() async {
        let channels = (1...7).map { LiveChannel(id: "\($0)", name: "US: STATION \(["A", "B", "C", "D", "E", "F", "G"][$0 - 1])") }
        let index = index(Server(channels, programs: [
            program("Lakers Tonight", 0, 1, on: "1"), program("NBA: Pistons at Lakers", 0, 2, on: "2"),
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
        #expect(rows.airing.map(\.title) == ["Pistons at Lakers", "Lakers Tonight"] && rows.channels.map(\.title) == ["Lakers at Suns"])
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
        let idle = hit("1", "NBA: LA LAKERS", on: "No Game Today"), sports = hit("2", "NordNet - Lakers", on: "Business")
        let game = show("3", "Lakers v Pistons"), next = show("4", "Sideline: Lakers", isLater: true)
        #expect(idle.isIdle && !sports.isIdle && !game.isIdle)

        // a channel without a game comes last.
        var lakers = LiveSearchResults(channels: [idle, sports], airing: [game, show("5", "A Dog", isMention: true)], later: [next])
        lakers.term = "lakers"
        #expect(lakers.best(3, now: now).map(\.channel.id) == ["3", "2", "4"])
        #expect(lakers.best(9, now: now).map(\.channel.id) == ["3", "2", "4", "1"])
        #expect(lakers.isOnNow && lakers.startsWithPrograms)

        // no game is on: the name that starts with the search, and then the next program.
        var quiet = LiveSearchResults(channels: [idle, sports, hit("6", "Lakers 2", on: "Business")], later: [next])
        quiet.term = "lakers"
        #expect(quiet.best(4, now: now).map(\.channel.id) == ["6", "2", "4", "1"])

        var vorn = LiveSearchResults(channels: [hit("7", "VORN", on: "SportsBench", isNamesake: true)], airing: [game])
        vorn.term = "vorn"
        #expect(vorn.best(3, now: now).map(\.channel.id) == ["7", "3"])
        #expect(!vorn.startsWithPrograms)
        // a channel called what was typed has one row, and not one more for each of its shows with its name in them.
        func dayside(_ channel: LiveChannel) -> LiveSearchHit {
            LiveSearchHit(channel: channel, program: program("MP31 Midday", 3, 4, on: channel.id), isLater: true)
        }
        let mp31 = hit("8", "MP 31", isNamesake: true)
        let own = LiveSearchResults(channels: [mp31]).adding(LiveSearchResults(later: [dayside(mp31.channel), dayside(LiveChannel(id: "9", name: "QUV"))]))
        #expect(own.best(3, now: now).map(\.channel.id) == ["8", "9"] && own.count == 2)

        // only later, or only a channel without a game: a film of that name leads.
        #expect(!LiveSearchResults(channels: [idle], later: [next]).isOnNow)
        #expect(!LiveSearchResults(airing: [show("5", "A Dog", isMention: true)]).isOnNow)
        // one show on many stations has one row before it has two.
        #expect(LiveSearchResults(airing: ["1", "2", "3"].map { show($0, "News") } + [game]).best(3, now: now).map(\.program?.name) == ["News", "Lakers v Pistons", "News"])

        // a guide that calls every game the same name has the teams in the episode's title, so two games are two shows.
        func basketball(_ id: String, _ episode: String, isEpisode: Bool = true) -> LiveSearchHit {
            LiveSearchHit(channel: LiveChannel(id: id, name: "TV \(id)"), program: program("NBA Basketball", 0, 4, on: id, episode: episode), isEpisode: isEpisode)
        }
        let games = LiveSearchResults(airing: [basketball("1", "Pistons at Lakers"), basketball("2", "Pistons at Lakers"), basketball("3", "Lakers at Suns")])
        #expect(games.best(3, now: now).map(\.title) == ["NBA Basketball: Pistons at Lakers", "NBA Basketball: Lakers at Suns", "NBA Basketball: Pistons at Lakers"])
        #expect(basketball("1", "Pistons at Lakers", isEpisode: false).title == "NBA Basketball")
        #expect(idle.title == nil)
    }

    @Test func channelsOfOneNameSayWhereTheyAreFrom() async throws {
        let index = index(Server([LiveChannel(id: "1", name: "US: VORN"), LiveChannel(id: "2", name: "UK: VORN HD"),
                                  LiveChannel(id: "3", name: "US: VORN News"), LiveChannel(id: "4", name: "Carib-Hub | VORN (Caribbean)")]))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        let found = await search(index, "vorn")
        let named = Dictionary(grouping: found.channels.map(\.channel), by: \.name).filter { $0.value.count > 1 }
        #expect(found.sharedNames == Set(named.keys))
        let home = Locale(identifier: "en_US")
        #expect(LiveChannel(id: "1", name: "US: VORN").country(in: home) == nil)
        #expect(LiveChannel(id: "2", name: "UK: VORN").country(in: home) == "United Kingdom")
        #expect(LiveChannel(id: "2", name: "UK: VORN").country(in: Locale(identifier: "en_GB")) == nil)
        #expect(LiveChannel(id: "4", name: "Carib-Hub | VORN (Caribbean)").country(in: home) == "Caribbean")
    }

    @Test func aFeedForOneEventHasBothNames() throws {
        let feed = try #require(LiveChannel(id: "1", name: "NHL 11: 10pm Red Wings @ Kings").event)
        #expect(feed == ("NHL 11", "10pm Red Wings @ Kings"))
        #expect(LiveChannel(id: "3", name: "NFL SD 09: 1pm Texans at Colts").event?.feed == "NFL SD 09")
        #expect(LiveChannel(id: "4", name: "US (VORN+ 177) | Titans vs. Raiders (2026-12-30 20:00:30)").event?.feed == "US (VORN+ 177)")
        #expect(LiveChannel(id: "2", name: "US: VORN").event == nil)
    }

    @Test func hiddenGroupsStayOutAndFavoritesLead() async {
        let index = index(Server(channels, programs: programs))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        #expect(await search(index, "vorn", hidden: ["SPORTS"]).channels.map(\.channel.id) == ["4", "8", "9"])
        #expect(await search(index, "sportsbench", hidden: ["SPORTS"]).isEmpty)
        let second = LiveChannel(id: "x", name: "US: VORN2").identity
        // the exact name is still first.
        #expect(await search(index, "vorn", favorites: [second]).channels.first?.channel.id == "1")
        #expect(await search(index, "vor", favorites: [second]).channels.first?.channel.id == "4")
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
        let found = await search(next, "vorn")
        #expect(found.channels[0].channel.versions.map(\.id) == ["1", "3"])
        #expect(found.channels[0].channel.current?.name == "SportsBench")
        #expect(await search(next, "lakers").later.first?.program?.name == "Lakers Tonight")

        await next.close()
        #expect(try FileManager.default.contentsOfDirectory(atPath: file.deletingLastPathComponent().path(percentEncoded: false)).isEmpty)
        #expect(await search(next, "vorn").isEmpty)
    }

    @Test func anOldListAnswersUntilTheNewOneIsWhole() async {
        let server = Server(channels, programs: programs)
        let index = index(server)
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        await server.change([LiveChannel(id: "10", name: "US: DNW")])
        let tomorrow = Date.now.addingTimeInterval(25 * 3600)
        await index.prepare(forSearch: true, now: tomorrow)
        await index.wait()
        #expect(await search(index, "vorn").isEmpty)
        #expect(await search(index, "dnw").channels.map(\.channel.id) == ["10"])
    }

    @Test func aNameThatStartsWithTheSearchComesFirst() async {
        let names = ["SPARTSNET ONE", "UK: TSN 3", "CA | TSN 2 [FHD]", "TSN 1 HD", "Splendor Spartsnet", "TSN+", "CA: Tsn 4K"]
        let found = await index(Server([])).results("tsn ", channels: names.map { LiveChannel(id: $0, name: $0) }, programs: [], hidden: [], favorites: [], now: now)
        // another country's channel comes after those from home. the server finds letters in the middle of a word too, and those go last.
        #expect(found.channels.map(\.channel.id) == ["CA | TSN 2 [FHD]", "TSN 1 HD", "CA: Tsn 4K", "UK: TSN 3", "TSN+", "SPARTSNET ONE", "Splendor Spartsnet"])
    }

    @Test func aServerThatStopsLeavesWhatWasRead() async {
        let server = Server(channels, programs: programs)
        let index = index(server)
        await server.go(down: true)
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        #expect(await !index.isComplete)
        #expect(await search(index, "vorn").isEmpty)
    }
}

/// What makes a search over a whole guide fast, and the games that guides write in a short way.
struct LiveSearchPartsTests {
    private func index(_ programs: [LiveProgram], channels: Int) async -> LiveSearchIndex {
        // only a channel with something on has a guide to read.
        let list = (0..<channels).map { LiveChannel(id: "\($0)", name: "US: Channel \($0)", current: program("Weather", -1, 0.5, on: "\($0)")) }
        let index = LiveSearchIndex(source: Server(list, programs: programs), file: nil, ages: .init(), rests: [])
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        return index
    }

    @Test func thePartsComeBackInOrder() async {
        for count in [0, 1, 999, 1000, 1001, 4321] {
            let numbers = Array(0..<count)
            #expect(await sideBySide(numbers) { $0.map { $0 * 2 } } == numbers.map { $0 * 2 })
        }
    }

    @Test func aLargeGuideFindsTheSameOnEachCore() async {
        var book = LiveProgramBook()
        for at in 0..<3000 { book.put([program(at % 7 == 0 ? "Lakers Tonight" : "News", 0, 1, on: "\(at)")], for: "\(at)") }
        let keys = (0..<3000).map(String.init), query = LiveQuery("lakers")!, end = now.addingTimeInterval(86400)
        let found = await book.search(query, on: keys, now: now, until: end)
        #expect(found.count == 429)
        #expect(found.map(\.key) == book.matches(query, on: keys, now: now, until: end).map(\.key))
    }

    @Test func oneOrTwoLettersLookOnlyInNames() async {
        let index = await index([program("Lakers Tonight", 0, 1, on: "1"), program("News", 0, 1, on: "2", about: "A look at Los Angeles."),
                                 program("Drama", 0, 1, on: "3", episode: "Lagoon")], channels: 4)
        for term in ["l", "la"] {
            #expect(Set(await index.search(term, hidden: [], favorites: [], now: now).airing.map(\.channel.id)) == ["1", "3"], "\(term)")
        }
        #expect(await index.search("los", hidden: [], favorites: [], now: now).airing.map(\.channel.id) == ["2"])
        // two signs can be a whole word.
        #expect(LiveQuery("f1")?.isShort == false && LiveQuery("相撲")?.isShort == false && LiveQuery("é")?.isShort == true)
    }

    @Test func aTeamsWholeNameFindsItsShortOne() async {
        let index = await index([
            program("College Football: Arkansas vs. Florida", 3, 6, on: "1"), program("Florida Sunrise", 3, 6, on: "2"),
            program("College Football: Arkansas vs. Florida", 3, 6, on: "3", about: "The Florida Gators play the Razorbacks."),
            program("NBA Basketball: Lakers at Grizzlies", 4, 6, on: "1"), program("NBA Basketball: Kings at Sharks", 7, 9, on: "2"),
        ], channels: 4)
        let gators = await index.search("florida gators", hidden: [], favorites: [], now: now).grouped(now: now)
        #expect(gators.later.count == 1)
        #expect(gators.later.first?.channels.map(\.id).sorted() == ["1", "3"])
        #expect(gators.later.first?.isMention == false && gators.hasTeamGame)
        let lakers = await index.search("los angeles lakers", hidden: [], favorites: [], now: now).grouped(now: now)
        #expect(lakers.later.map(\.title) == ["Lakers at Grizzlies"])
        // one word can be a film's name, so its later game waits for the titles.
        #expect(await index.search("lakers", hidden: [], favorites: [], now: now).grouped(now: now).hasTeamGame == false)
        #expect(await index.search("florida", hidden: [], favorites: [], now: now).grouped(now: now).hasTeamGame == false)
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
        let server = Server([LiveChannel(id: "1", name: "US: VORN"), LiveChannel(id: "2", name: "US: ZUM")])
        await server.find([LiveChannel(id: "1", name: "US: VORN"), LiveChannel(id: "3", name: "US: VORN News")], [program("VORN Special", 0, 1, on: "2")])
        let store = store(server)
        await store.index.prepare(forSearch: true, now: now)
        await store.index.wait()
        let task = Task { await store.search("vorn", hidden: [], favorites: [], now: { now }) }
        await until { store.results.channels.count == 1 }
        #expect(!store.isWaiting)
        await until { store.results.channels.count == 2 }
        #expect(store.results.channels.map(\.channel.id) == ["1", "3"])
        #expect(store.results.airing.map(\.channel.id) == ["2"])
        #expect(!store.isLate)
        task.cancel()
    }

    @Test func nothingOpensOverASettledPage() async {
        let server = Server([LiveChannel(id: "2", name: "US: ZUM")])
        await server.find([LiveChannel(id: "3", name: "US: VORN News")])
        let store = store(server)
        await store.index.prepare(forSearch: true, now: now)
        await store.index.wait()
        let task = Task { await store.search("vorn", hidden: [], favorites: [], now: { now }) }
        await until { !store.results.isEmpty }
        #expect(store.isLate)
        task.cancel()
    }

    @Test func typingOnDoesNotOpenAndCloseThePlace() async {
        let store = store(Server([LiveChannel(id: "1", name: "US: ZUM")]))
        await store.index.prepare(forSearch: true, now: now)
        await store.index.wait()
        #expect(store.isWaiting(for: "z"))
        let task = Task { await store.search("zum", hidden: [], favorites: [], now: { now }) }
        await until { !store.results.isEmpty }
        // the last answer stays until the next one.
        #expect(!store.isWaiting(for: "zum") && !store.isWaiting(for: "zu"))
        task.cancel()
        let other = Task { await store.search("vorn", hidden: [], favorites: [], now: { now }) }
        await until { store.results.term == "vorn" }
        #expect(!store.isWaiting(for: "vorn") && !store.isWaiting(for: "VORN2") && store.isWaiting(for: "zum"))
        other.cancel()
        // a search without a letter has an answer too.
        let last = Task { await store.search("!", hidden: [], favorites: [], now: { now }) }
        await until { store.results.term == "!" }
        #expect(!store.isWaiting(for: "!"))
        last.cancel()
    }

    @Test func theFilterStaysWhileTheViewerTypes() async {
        let titles = SearchStore()
        for filter in SearchFilter.allCases {
            titles.selectFilter(filter)
            // ends before anything is asked.
            let task = Task { await titles.search("lake") }
            await until { titles.results.term == "lake" }
            #expect(titles.filter == filter)
            task.cancel()
            await task.value
            await titles.search("")
            #expect(titles.filter == filter)
        }
    }

    @Test func aFirstSearchWaitsForTheServer() async {
        let server = Server([LiveChannel(id: "3", name: "US: VORN News")], programs: [program("Tennis", -1, 1, on: "3")])
        await server.find([LiveChannel(id: "3", name: "US: VORN News")])
        // low data mode: the index never fills.
        let store = store(server) { .nothing }
        let task = Task { await store.search("vorn", hidden: [], favorites: [], now: { now }) }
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
        let channels = ["VORN", "ZUM", "OKO", "Pavo"].enumerated().map { place, name in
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

    @Test func browsingAllPagesTheIndexWithoutChangingTheGuide() async throws {
        let defaults = try #require(UserDefaults(suiteName: "browse-\(UUID().uuidString)"))
        defaults.set("favorites", forKey: "livetv.group.test")
        var channels = [LiveChannel(id: "1", name: "US: VORN", group: "SPORTS"), LiveChannel(id: "2", name: "US: ZUM"),
                        LiveChannel(id: "3", name: "US: OKO"), LiveChannel(id: "4", name: "US: ZUM HD")]
        channels[1].airs = true
        let clock = Date.now
        let server = Server(channels, programs: [LiveProgram(id: "game", channelID: "2", name: "Tennis",
                                                             start: clock.addingTimeInterval(-60), end: clock.addingTimeInterval(60))])
        let model = LiveTVModel(source: server, accountKey: "test", defaults: defaults)
        model.setHidden(true, [.named("SPORTS")])
        let selected = model.guide
        await model.prepareSearch(opened: true)
        await model.finder.index.wait()
        await server.go(down: true)
        let pages = await model.finder.index.channelPages()
        let later = await pages?(2, 2)
        #expect(later?.channels.map(\.id) == ["3", "4"])
        let browser = model.channelsForSearch()
        await browser.start()
        #expect(names(browser) == ["US: ZUM", "US: OKO"])
        let hit = try #require(browser.searchHit(at: 0))
        #expect(hit.channel.versions.map(\.id) == ["2", "4"])
        #expect(hit.channel.current?.name == "Tennis" && !hit.isLater && hit.program == nil)
        #expect(model.selected == .favorites && model.guide === selected && model.found == nil)
        model.setHidden(false, [.named("SPORTS")])
        let visible = model.channelsForSearch()
        await visible.start()
        #expect(visible.searchHit(at: 0)?.channel.id == "1")
    }

    @Test func browsingWithoutAnIndexCanRetryTheAllList() async throws {
        let defaults = try #require(UserDefaults(suiteName: "browse-\(UUID().uuidString)"))
        let server = Server([LiveChannel(id: "1", name: "US: VORN")])
        let model = LiveTVModel(source: server, accountKey: "test", defaults: defaults, index: LiveSearchIndex(source: server, network: { .nothing }))
        await model.prepareSearch(opened: true)
        let browser = model.channelsForSearch()
        await server.go(down: true)
        await browser.start()
        #expect(browser.phase == .failed)
        await server.go(down: false)
        await browser.start()
        #expect(browser.phase == .loaded && browser.searchHit(at: 0)?.channel.id == "1")
    }

    @Test func aSearchLeavesWhatFitsInTheGuide() async throws {
        let model = try await model([("VORN Special", -1, 1, "2"), ("Movie", -1, 1, "3"), ("VORN Classics", 3, 4, "4")])
        #expect(model.found == nil)
        let task = Task { await model.filterGuide("vorn") }
        await until { model.found != nil }
        let found = try #require(model.found)
        // the channel and what is on now. a program of tonight is not on the first screen.
        #expect(names(found) == ["US: VORN", "US: ZUM"])
        #expect(found.hasLater)
        #expect(found.phase == .loaded)
        #expect(found.opensAt == nil)
        // what is on is there before any schedule.
        let special = try #require(found.program(on: "2", at: .now))
        #expect(special.name == "VORN Special" && found.isMatch(special))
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
        let model = try await model([("News", -1, 1, "2"), ("VORN Classics", 0.1, 1, "3")])
        let task = Task { await model.filterGuide("vorn") }
        await until { model.found != nil }
        #expect(names(model.found) == ["US: VORN", "US: OKO"])
        #expect(model.found?.hasLater == false)
        task.cancel()
    }

    @Test func aGuideWithOnlyLaterProgramsOpensAtTheFirst() async throws {
        let model = try await model([("News", -1, 1, "2"), ("Quizzard!", 5.5, 6, "3"), ("Quizzard!", 5, 5.5, "2"), ("Quizzard!", 9, 10, "4")])
        let task = Task { await model.filterGuide("quizzard") }
        await until { model.found != nil }
        let found = try #require(model.found)
        #expect(names(found) == ["US: ZUM", "US: OKO"])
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
            for hit in found.best(3, now: now) { print("   \(hit.channel.name) | \(hit.program.map { ($0.start > now ? "LATER " : "NOW ") + $0.name } ?? hit.channel.current?.name ?? "-")") }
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
