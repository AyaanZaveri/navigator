import Foundation
@testable import NavigatorKit
import Testing

/// Friday 15 January 2027, 08:00 UTC, which is three at night in New York.
private let now = Date(timeIntervalSince1970: 1_800_000_000)

private func program(_ name: String, _ from: Double, _ to: Double, on channel: String, episode: String? = nil) -> LiveProgram {
    LiveProgram(id: "\(channel) \(name) \(from)", channelID: channel, name: name, episodeTitle: episode, start: now.addingTimeInterval(from * 3600), end: now.addingTimeInterval(to * 3600))
}

private actor Server: LiveTVSource {
    let channels: [LiveChannel], programs: [LiveProgram]

    init(_ names: [String], _ programs: [LiveProgram], hidden: Set<String> = []) {
        channels = names.enumerated().map { place, name in
            var channel = LiveChannel(id: "\(place + 1)", name: name)
            channel.airs = true
            if hidden.contains(channel.id) { channel.group = "Hidden" }
            return channel
        }
        self.programs = programs
    }

    func hasLiveTV() async throws -> Bool { true }
    func liveGroups() async throws -> [LiveChannelGroup] { [] }
    func liveChannels(in group: LiveChannelGroup, startIndex: Int, limit: Int) async throws -> LiveChannelPage {
        LiveChannelPage(channels: Array(channels.dropFirst(startIndex).prefix(limit)), total: channels.count)
    }
    func livePrograms(channelIDs: [String], from: Date, to: Date) async throws -> [LiveProgram] {
        programs.filter { channelIDs.contains($0.channelID) && $0.end > from && $0.start < to }
    }
    func setLiveFavorite(_ favorite: Bool, channelID: String) async throws {}
    func searchLiveChannels(_ term: String) async throws -> [LiveChannel] { [] }
    func searchLivePrograms(_ term: String) async throws -> [LiveProgram] { [] }
}

private let stations = ["US: VORN", "US: ZUM", "CA: OKO", "UK: PAVO", "US: QUILL"]

struct SportsLeagueTests {
    @Test func onlyALeaguesNameIsALeague() {
        #expect(SportsLeague.named("nba")?.id == "NBA")
        #expect(SportsLeague.named(" NBA games tonight ")?.id == "NBA")
        #expect(SportsLeague.named("Premier League")?.id == "EPL")
        #expect(SportsLeague.named("la liga")?.id == "LALIGA" && SportsLeague.named("LaLiga")?.id == "LALIGA")
        #expect(SportsLeague.named("champions league")?.name == "Champions League")
        #expect(SportsLeague.named("college football")?.id == "NCAAF")
        // a channel, a film, the start of a word and a word that is no name.
        for term in ["nba tv", "nba 2k", "nb", "games", "live", "", "lakers"] { #expect(SportsLeague.named(term) == nil, "\(term)") }
    }

    @Test func leagueTeamsAndLogosAreConsistent() {
        #expect(SportsLeague.all.filter { !$0.league.wholeSport }.count == 55)
        let local: [String: Lucide] = [
            "ASHES": .amphora, "BOXING": .boxingGlove, "MMA": .handFist, "KICKBOXING": .boxingGlove,
            "WRESTLING": .handFist, "JUDO": .handFist, "KARATE": .handFist, "TAEKWONDO": .handFist,
        ]
        for (league, _) in SportsLeague.all {
            if let teams = league.teams { #expect(SportsTeams.shared.starts[teams] != nil, "\(league.id)") }
            let sport = SportsLeague.all.first { $0.league.wholeSport && $0.league.sport == league.sport }
            #expect(league.fallbackIcon == (local[league.id] ?? sport?.league.sportIcon), "\(league.id)")
            if !league.wholeSport { #expect(league.sportIcon == local[league.id]) }
            #expect((league.icon != nil) == (league.sportIcon == nil), "\(league.id)")
            #expect((league.darkIcon != nil) == (league.sportIcon == nil), "\(league.id)")
            for logo in [league.icon, league.darkIcon].compactMap({ $0 }) {
                #expect(logo.url.scheme == "https")
                let size = logo.size(tallest: 24)
                #expect(size.width > 0 && size.height > 0 && size.side.isFinite)
            }
        }
    }

    @Test func aSportHasAnOutlineIcon() {
        let sports: [String: Lucide] = [
            "cricket": .cricketWicket, "tennis": .tennisRacket, "rugby": .rugbyBall, "volleyball": .volleyball,
            "handball": .goalNet, "soccer": .football, "basketball": .basketball, "baseball": .baseball,
            "hockey": .hockeyStick, "american football": .footballHelmet, "combat sports": .boxingGlove,
        ]
        for (term, symbol) in sports {
            let section = SportsLeague.named("Live \(term) matches today")
            #expect(section?.sportIcon == symbol, "\(term)")
            #expect(section?.wholeSport == true && section?.icon == nil && section?.darkIcon == nil, "\(term)")
        }
        for term in ["tennis channel", "cricket news", "tennis court", "football"] { #expect(SportsLeague.named(term) == nil) }
    }

    @Test func logosOfAnyShapeLookEquallyLarge() throws {
        func size(_ term: String) throws -> (width: Double, height: Double, side: Double) { try #require(SportsLeague.named(term)?.icon).size(tallest: 24) }
        let narrow = try size("nba"), round = try size("bundesliga"), wide = try size("mlb")
        // the box is as narrow as the logo, so the name is right beside it.
        #expect(narrow.height == 24 && abs(narrow.width - 10.7) < 0.1 && abs(narrow.side - 26.1) < 0.1)
        #expect(round.width == 21 && round.height == 21)
        #expect(wide.width > 28 && wide.height < 16)
    }

    @Test func aQuickLookPassesOverWhatIsNoGameOfTheLeague() throws {
        let nba = try #require(SportsLeague.named("nba"))
        func can(_ text: String) -> Bool { Array(text.utf8).withUnsafeBytes(nba.canBe) }
        for text in ["Pistons at Lakers", "NBA: Detroit Pistons v LA Lakers", "76ers @ Bucks", "Kings de Sacramento c. Spurs de San Antonio", "Denver Nuggets - Indiana Pacers", "Pístons x Lákers"] {
            #expect(can(text), "\(text)")
        }
        for text in ["Pistons and Lakers", "Mara's Harbour - Pilot", "Quizzard! at Nine", "Flyers at Penguins"] { #expect(!can(text), "\(text)") }
    }

    @Test func bothTeamsAreInTheLeague() throws {
        func has(_ league: String, _ text: String) throws -> Bool {
            let league = try #require(SportsLeague.named(league))
            return LiveMatchup(text, year: 2027).map(league.has) == true
        }
        #expect(try has("nba", "Pistons at Lakers"))
        #expect(try !has("nba", "NHL: Flyers at Penguins") && has("nhl", "NHL: Flyers at Penguins"))
        // a college plays more than one sport, and only the text says which.
        #expect(try has("college football", "College Football: Arkansas vs. Florida") && !has("college basketball", "College Football: Arkansas vs. Florida"))
    }

    @Test func aCupIsNoGameOfTheLeague() throws {
        let league = try #require(SportsLeague.named("premier league")), cup = try #require(SportsLeague.named("champions league"))
        let texts = try ["Football: Everton v Brentford", "FA Cup: Everton v Brentford", "Premier League: Leeds v Chelsea", "UEFA Champions League: Arsenal v Barcelona", "Arsenal v Barcelona"].map {
            ($0, try #require(LiveMatchup($0, year: 2027)))
        }
        #expect(league.games(among: texts) == [texts[2].1.key])
        #expect(cup.games(among: texts) == [texts[3].1.key])
    }
}

struct LiveLeagueGamesTests {
    private func games(_ term: String, _ programs: [LiveProgram], names: [String] = stations) async throws -> LiveLeagueGames? {
        let index = LiveSearchIndex(source: Server(names, programs), file: nil, ages: .init(), rests: [])
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        let league = try #require(SportsLeague.named(term))
        return LiveLeagueGames(league, in: await index.games(of: league, hidden: [], favorites: [], now: now).grouped(now: now), now: now)
    }

    private func sports(_ rows: [LiveProgram], hidden: Set<String> = []) async -> LiveSports {
        let index = LiveSearchIndex(source: Server(stations, rows, hidden: hidden))
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        return LiveSports(in: await index.games(of: nil, hidden: ["Hidden"], favorites: [], now: now), now: now)
    }

    @Test func individualMatchupsKeepTheirNamesAndUseOnlyTheirOwnRoster() throws {
        let labels = [
            "UFC": "MMA", "PFL": "MMA", "Bellator MMA": "MMA", "Mixed Martial Arts": "MMA",
            "Professional Fighters League": "MMA", "Ultimate Fighting Championship": "MMA",
            "Boxing": "BOXING", "BKFC": "BOXING", "Kickboxing": "KICKBOXING", "Wrestling": "WRESTLING",
            "Judo": "JUDO", "Taekwondo": "TAEKWONDO", "Karate": "KARATE", "Fencing": "FENCING",
            "Badminton": "BADMINTON", "Table Tennis": "TABLETENNIS", "Squash": "SQUASH", "Darts": "DARTS",
            "Snooker": "SNOOKER", "Pool": "POOL", "Chess": "CHESS", "Golf": "GOLF", "Surfing": "SURFING",
        ]
        for (label, roster) in labels {
            let game = try #require(LiveMatchup("Live \(label): Marco Dell vs Anton Ruzic", year: 2027))
            #expect(game.athleteSport == roster && !game.tennisSingles, "\(label)")
            #expect(game.title == "Marco Dell vs Anton Ruzic")
            #expect(SportsLeague.named(label)?.has(game) == true, "\(label)")
        }
        for label in ["ATP Tennis", "Mixed Doubles Badminton", "UFC Boxing", "Golf Chess", "UFC Tennis", "WWE Tag Team", "Rugby Pool A"] {
            let game = try #require(LiveMatchup("Live \(label): Marco Dell vs Anton Ruzic", year: 2027))
            #expect(game.athleteSport == nil, "\(label)")
        }
        #expect(LiveMatchup("Live Badminton: Vale / Dell vs Hart / Ruzic", year: 2027)?.athleteSport == nil)
        #expect(LiveMatchup("Live Wrestling: Vale vs Hart vs Ruzic", year: 2027)?.athleteSport == nil)
        #expect(LiveMatchup("Live Golf: Open at Norwood", year: 2027) == nil)
        #expect(LiveMatchup("Live Table Tennis: Court One - Day Two", year: 2027) == nil)
        #expect(LiveMatchup("Table Tennis", about: "Marco Dell vs Anton Ruzic", year: 2027)?.athleteSport == "TABLETENNIS")
        for event in ["UFC 321", "UFC Fight Night"] {
            let game = try #require(LiveMatchup("\(event) Marco Dell vs Anton Ruzic", year: 2027))
            #expect(game.title == "Marco Dell vs Anton Ruzic" && game.athleteSport == "MMA")
        }
    }

    @Test func individualSportsAppearInBrowseAndSearch() async throws {
        let rows = [
            program("Live Table Tennis: Dell v Ruzic", 1, 3, on: "1"),
            program("Live Tennis: Delvaro v Ostrand", 1, 3, on: "2"),
            program("Live Premier League Darts: Hart v Vale", 1, 3, on: "3"),
            program("Live UFC: Norwood v Truro", 1, 3, on: "4"),
            program("Live Judo: Dale v Bell", 1, 3, on: "5"),
        ]
        let found = await sports(rows)
        let sections = found.sections(matching: "", sport: nil, day: .all, now: now)
        #expect(Set(sections.map(\.id)) == ["TENNIS", "TABLETENNIS", "DARTS", "UFC", "JUDO"])
        #expect(found.sections(matching: "ping pong", sport: nil, day: .all, now: now).map(\.id) == ["TABLETENNIS"])
        #expect(try await games("table tennis", rows)?.hits.map(\.channel.id) == ["1"])
        #expect(try await games("tennis", rows)?.hits.map(\.channel.id) == ["2"])
    }

    @Test func sportsBrowseGroupsGamesAndSkipsReplays() async {
        let found = await sports([
            program("Live Wimbledon", 1, 3, on: "1", episode: "Centre Court"),
            program("Live NBA: Pistons at Lakers", -1, 1, on: "2"),
            program("Pistons at Lakers", -1, 1, on: "3"),
            program("Live Basketball: Norwood v Truro", 2, 4, on: "3"),
            program("Pistons at Lakers (Replay)", 10, 12, on: "4"),
            program("NBA Tonight", -1, 1, on: "4"),
            program("Live NHL: Flyers at Penguins", 1, 3, on: "5"),
        ], hidden: ["5"])
        #expect(found.sports.map(\.id) == ["TENNIS", "BASKETBALL"])
        let sections = found.sections(matching: "", sport: nil, day: .all, now: now)
        #expect(sections.map(\.id) == ["NBA", "WIMBLEDON", "BASKETBALL"])
        #expect(sections.flatMap(\.hits).map(\.title) == ["Pistons at Lakers", "Live Wimbledon: Centre Court", "Norwood vs Truro"])
        #expect(sections.first?.hits.first?.channels.count == 2)
        #expect(sections.flatMap(\.hits).map(\.sportIcon) == [.basketball, .tennisRacket, .basketball])

        var generic = program("NBA Basketball", 16, 18.5, on: "1")
        generic.overview = "Detroit Pistons at Los Angeles Lakers. From the Harbour Arena."
        let games = await sports([generic])
        #expect(games.sections(matching: "Detroit", sport: nil, day: .all, now: now).map(\.id) == ["NBA"])
    }

    @Test func sportsFiltersTeamsAndLeaguesWithinASport() async {
        let found = await sports([
            program("Live Premier League: Tottenham v Liverpool", 1, 3, on: "1"),
            program("Live Pistons at Lakers", 2, 4, on: "2"),
            program("Live Kings at Spurs", 2, 4, on: "3"),
            program("Live UFC: Norwood v Truro", 2, 4, on: "4"),
        ])
        func matches(_ term: String, within sport: String = "") -> [String] {
            found.sections(matching: term, sport: SportsLeague.named(sport), day: .all, now: now).flatMap(\.hits).map(\.channel.id)
        }
        for term in ["epl", "Premier", "futbol", "totten", "Liverpool Tottenham"] { #expect(matches(term) == ["1"], "\(term)") }
        for term in ["NBA pistons", "LA Lakers", "LAL", "Detroit"] { #expect(matches(term) == ["2"], "\(term)") }
        #expect(matches("spurs", within: "Soccer") == ["1"])
        #expect(matches("spurs", within: "Basketball") == ["3"])
        #expect(matches("mma") == ["4"])
        #expect(matches("NBA", within: "Soccer").isEmpty && matches("+++").isEmpty)
    }

    @Test func sportsUsesLocalDaysAndDropsFinishedGames() async throws {
        let tomorrow = try #require(Calendar.current.dateInterval(of: .day, for: now)).end.timeIntervalSince(now) / 3600
        let until = LiveSearchIndex.end(from: now).timeIntervalSince(now) / 3600
        let found = await sports([
            program("Live Pistons at Lakers", -2, 1, on: "1"),
            program("Live Kings at Spurs", tomorrow / 2, tomorrow + 1, on: "2"),
            program("Live Hawks at Magic", tomorrow, tomorrow + 2, on: "3"),
            program("Live Bucks at Bulls", until, until + 2, on: "4"),
            program("Live Flyers at Penguins", -2, 0, on: "5"),
        ])
        func matches(_ day: LiveSports.Day, at time: Date = now) -> [String] {
            found.sections(matching: "", sport: nil, day: day, now: time).flatMap(\.hits).map(\.channel.id)
        }
        #expect(matches(.live) == ["1"])
        #expect(matches(.today) == ["1", "2"])
        #expect(matches(.tomorrow) == ["3"])
        #expect(matches(.all) == ["1", "2", "3"])
        #expect(matches(.live, at: now.addingTimeInterval(tomorrow * 3600)) == ["2", "3"])
    }

    @Test func everyCompetitionIsUnderItsSportAndSearchableDirectly() async throws {
        let examples = [
            "NBA": "Pistons at Lakers", "WNBA": "Indiana Fever at New York Liberty", "NCAAB": "College Basketball: Arkansas vs Florida",
            "GLEAGUE": "Osceola Magic at Westchester Knicks", "NCAAH": "College Hockey: Bemidji St vs Boston College",
            "NFL": "Bills at Jets", "NCAAF": "College Football: Arkansas vs Florida", "NHL": "Flyers at Penguins",
            "MLB": "Yankees at Red Sox", "MLS": "Inter Miami vs LA Galaxy", "EPL": "Everton v Brentford",
            "LALIGA": "Barcelona v Real Madrid", "SERIEA": "Juventus v Napoli", "BUNDESLIGA": "Bayern Munich v Borussia Dortmund",
            "LIGUE1": "Lyon v Marseille", "UCL": "UEFA Champions League: Arsenal v Barcelona",
            "UEL": "UEFA Europa League: Arsenal v Roma", "IPL": "Mumbai Indians v Chennai Super Kings",
            "USOPEN": "US Open Tennis: Norwood v Truro",
        ]
        let sports = SportsLeague.all.map(\.league).filter(\.wholeSport)
        for sport in sports {
            let competitions = SportsLeague.all.map(\.league).filter { !$0.wholeSport && $0.sport == sport.sport }
            for league in competitions.isEmpty ? [sport] : competitions {
                let text = league.wholeSport ? "\(sport.name): Marco Dell v Anton Ruzic" : examples[league.id] ?? "\(league.name): Norwood v Truro"
                let rows = [program("Live \(text)", 1, 3, on: "1")]
                let schedule = await self.sports(rows)
                for term in league.wholeSport ? [sport.name] : [sport.name, league.name] {
                    let filtered = schedule.sections(matching: term, sport: nil, day: .all, now: now)
                    #expect(filtered.map(\.id) == [league.id], "Sports / \(term) / \(text)")
                    let result = try await games(term, rows)
                    #expect(result?.sections.map(\.id) == [league.id], "\(term) / \(text)")
                    if league.wholeSport {
                        #expect(result?.hits.first?.channel.game?.matchup.athleteSport == sport.id, "\(text)")
                    }
                }
            }
        }
    }

    @Test func combatSportsKeepPromotionsInTheirDiscipline() async throws {
        let rows = [
            program("Live UFC: Norwood v Truro", 1, 3, on: "1"),
            program("Live MMA: Hart v Vale", 2, 4, on: "2"),
            program("Live BKFC: Ash v Moore", 3, 5, on: "3"),
            program("Live Boxing: Dale v Bell", 4, 6, on: "4"),
        ]
        #expect(try await games("mma", rows)?.sections.map(\.id) == ["UFC", "MMA"])
        let boxing = try #require(await games("boxing", rows))
        #expect(boxing.sections.map(\.id) == ["BKFC", "BOXING"])
        #expect(boxing.hits.map(\.sportIcon) == [.boxingGlove, .boxingGlove])
        #expect(try await games("ufc", rows)?.hits.map(\.channel.id) == ["1"])
    }

    @Test func tournamentsKeepTheirOwnSessionsAndFallbacks() async throws {
        let rows = [
            program("Live Wimbledon", -1, 2, on: "1", episode: "Court Two"),
            program("Live United Cup", 2, 6, on: "2"),
            program("Live Tennis", 7, 10, on: "3"),
            program("Live US Open Golf", 7, 10, on: "4"),
        ]
        let result = try await games("tennis", rows)
        #expect(result?.sections.map(\.id) == ["WIMBLEDON", "UNITED", "TENNIS"])
        #expect(try await games("wimbledon", rows)?.hits.map(\.channel.id) == ["1"])
        #expect(try await games("us open", rows) == nil)
        let bash = [program("Live Women's Big Bash League", 1, 4, on: "1"), program("Live BBL", 1, 4, on: "2")]
        #expect(try await games("cricket", bash)?.sections.map(\.id) == ["WBBL", "BBL"])
        #expect(try await games("bbl", bash)?.hits.map(\.channel.id) == ["2"])
    }

    @Test func cricketIncludesInternationalAndDomesticGames() async throws {
        let rows = [
            program("T20I: Ireland v Canada", -1, 2, on: "1", episode: "Live"),
            program("WBBL: Norwood v Truro ᴸᶦᵛᵉ", 1, 4, on: "2"),
            program("T20I: Ireland v Canada (Replay)", 5, 8, on: "1"),
            program("Live Big Bash", 1, 3, on: "3"),
            program("Live Rugby: Ireland v Canada", 3, 5, on: "4"),
        ]
        let result = try await games("cricket", rows)
        #expect(result?.hits.map(\.title) == ["Ireland vs Canada", "Norwood vs Truro (W)"])
        #expect(try await games("ipl", rows) == nil)
        #expect(try await games("rugby", rows)?.hits.count == 1)
    }

    @Test func bigBashCodesAndNamesShareOneGame() async throws {
        let result = try await games("cricket", [
            program("Live BBL: MLS vs ADS", 1, 4, on: "1"),
            program("Live Big Bash League: Strikers v Stars", 1.5, 4, on: "2"),
            program("Live Big Bash League", 2, 4, on: "3"),
            program("Live WBBL: MLS vs ADS", 6, 9, on: "1"),
        ])
        #expect(result?.hits.map(\.title) == ["Stars vs Strikers", "Stars vs Strikers (W)"])
        #expect(result?.hits.first?.channels.count == 2)
    }

    @Test func tennisKeepsCourtsApartAndPrefersNamedMatches() async throws {
        let rows = [
            program("Live Wimbledon", -1, 2, on: "1", episode: "Centre Court"),
            program("Live Wimbledon", -1, 2, on: "2", episode: "Centre Court"),
            program("Live Wimbledon", -1, 2, on: "3", episode: "Court Two"),
            program("Live United Cup", 3, 6, on: "1"),
            program("United Cup: R. Delvaro v T. Ostrand ᴸᶦᵛᵉ", 3, 6, on: "2"),
            program("Live United Cup", 6, 9, on: "1"),
            program("Live Table Tennis: Norwood v Truro", 1, 3, on: "4"),
            program("Tennis Live", 1, 1.5, on: "5"),
            program("Live Tennis Highlights", 2, 4, on: "5"),
        ]
        let result = try await games("tennis", rows)
        #expect(result?.hits.map(\.title) == ["Live Wimbledon: Centre Court", "Live Wimbledon: Court Two", "R. Delvaro vs T. Ostrand", "Live United Cup"])
    }

    @Test func onlyTheRequestedSportAppears() async throws {
        let sports = ["Baseball", "Volleyball", "Handball", "Hockey", "Soccer", "American football"]
        let rows = sports.enumerated().map { i, sport in
            program("Live \(sport): Norwood v Truro", 1, 3, on: "\(i + 1)")
        }
        for (i, sport) in sports.enumerated() {
            let games = try await games(sport, rows, names: stations + ["US: PINE"])
            #expect(games?.hits.map(\.channel.id) == ["\(i + 1)"], "\(sport)")
        }
    }

    @Test func basketballIncludesGamesWithoutTheSportInTheTitle() async throws {
        let rows = [program("Pistons at Lakers", 16, 18.5, on: "1"), program("Pistons at Lakers", 33, 35.5, on: "2")]
        #expect(try await games("basketball", rows)?.hits.map(\.title) == ["Pistons at Lakers"])
    }

    @Test func basketballGroupsEachGameOnceByCompetition() async throws {
        let rows = [
            program("Live Basketball: Norwood v Truro", 2, 4, on: "1"),
            program("Live WNBA: Indiana Fever at New York Liberty", 3, 5, on: "2"),
            program("Live College Basketball: Arkansas vs. Florida", 1, 3, on: "3"),
            program("Pistons at Lakers", 16, 18.5, on: "4", episode: "Live"),
            program("Live NBA: Detroit Pistons at Los Angeles Lakers", 16, 18.5, on: "5"),
        ]
        let result = try #require(await games("basketball", rows))
        #expect(result.sections.map(\.id) == ["NBA", "WNBA", "NCAAB", "BASKETBALL"])
        #expect(result.sections.map { $0.hits.count } == [1, 1, 1, 1])
        #expect(result.sections.first?.hits.first?.channels.count == 2)
        #expect(result.sections.last?.hits.first?.title == "Norwood vs Truro")
        #expect(try await games("wnba", rows)?.sections.map(\.id) == ["WNBA"])
        #expect(try await games("nba", rows)?.sections.map(\.id) == ["NBA"])
    }

    @Test func aLiveCompetitionLeadsUpcomingLeagues() async throws {
        let result = try await games("basketball", [
            program("Pistons at Lakers", 16, 18.5, on: "1"),
            program("Live WNBA: Indiana Fever at New York Liberty", -1, 1, on: "2"),
            program("Kings at Spurs", 14, 16.5, on: "3"),
        ])
        #expect(result?.sections.map(\.id) == ["WNBA", "NBA"])
        #expect(result?.sections.last?.hits.map(\.title) == ["Kings at Spurs", "Pistons at Lakers"])
    }

    @Test func soccerKeepsCupGamesOutOfDomesticLeagues() async throws {
        let result = try await games("soccer", [
            program("Live FA Cup: Everton v Brentford", 1, 3, on: "1"),
            program("Live UEFA Champions League: Arsenal v Chelsea", 2, 4, on: "2"),
            program("Live Premier League: Leeds v Liverpool", 3, 5, on: "3"),
        ])
        #expect(result?.sections.map(\.id) == ["EPL", "UCL", "SOCCER"])
        #expect(result?.sections.map { $0.hits.count } == [1, 1, 1])
    }

    @Test func aGameNeedsNoLeagueInItsName() async throws {
        let found = try await games("nba", [
            program("Pistons at Lakers", 16, 18.5, on: "1"), program("NBA Basketball", 16, 18.5, on: "2", episode: "Detroit Pistons at Los Angeles Lakers"),
            program("Kings at Spurs", 14, 16.5, on: "3"), program("Flyers at Penguins", 14, 16.5, on: "1"), program("NBA Tonight", 13, 14, on: "2"),
        ])
        // by the clock, and one row for the two channels.
        #expect(found?.hits.map(\.title) == ["Kings at Spurs", "Pistons at Lakers"])
        #expect(found?.hits.last?.channels.count == 2)
        #expect(try await games("nfl", [program("Pistons at Lakers", 16, 18.5, on: "1")]) == nil)
    }

    @Test func whatIsOnComesFirst() async throws {
        let found = try await games("nba", [program("Pistons at Lakers ᴸᶦᵛᵉ", -1, 1.5, on: "1"), program("Kings at Spurs", 14, 16.5, on: "2"), program("Hawks at Magic", 13, 15.5, on: "3")])
        #expect(found?.hits.map(\.title) == ["Pistons at Lakers", "Hawks at Magic", "Kings at Spurs"])
        #expect(found?.hits.map(\.isLater) == [false, true, true])
    }

    @Test func aReplayIsNoGame() async throws {
        // the game of tonight again at noon the next day.
        #expect(try await games("nba", [program("Pistons at Lakers", 16, 18.5, on: "1"), program("Pistons at Lakers", 33, 35.5, on: "2")])?.hits.count == 1)
        // at night, in half an hour, only far from home, and with the word for it.
        for replay in [program("Pistons at Lakers", 1, 3.5, on: "1"), program("Pistons at Lakers", 16, 16.5, on: "1"), program("Pistons at Lakers", 16, 18.5, on: "4"), program("Pistons at Lakers (Replay)", 16, 18.5, on: "1")] {
            #expect(try await games("nba", [replay]) == nil, "\(replay.id)")
        }
        // a station shows old games of colleges all day, and three channels at one time do not.
        #expect(try await games("college football", [program("College Football: Arkansas vs. Florida", 16, 19, on: "1")]) == nil)
        #expect(try await games("college football", ["1", "2", "3"].map { program("College Football: Arkansas vs. Florida", 16, 19, on: $0) })?.hits.count == 1)
    }

    @Test func aFeedThatEndedMakesTheNextShowingAReplay() async throws {
        let game = program("Pistons at Lakers", 14, 16.5, on: "1")
        #expect(try await games("nba", [game])?.hits.count == 1)
        #expect(try await games("nba", [game], names: stations + ["End | Pistons vs. Lakers | all | 15-01-2027 | 01:00 (GMT)"]) == nil)
    }

    @Test func aLeagueHasItsGamesApart() async throws {
        let index = LiveSearchIndex(source: Server(["US: NBA Extra"] + stations, [
            program("NBA: Pistons at Lakers ᴸᶦᵛᵉ", -1, 1.5, on: "2"), program("NBA: Hawks at Magic", 1, 1.5, on: "3"), program("NBA Tonight", -1, 1, on: "4"),
        ]), file: nil, ages: .init(), rests: [])
        await index.prepare(forSearch: true, now: now)
        await index.wait()
        let league = try #require(SportsLeague.named("nba"))
        let all = await index.search("nba", hidden: [], favorites: [], now: now).grouped(now: now)
        let games = try #require(LiveLeagueGames(league, in: await index.games(of: league, hidden: [], favorites: [], now: now).grouped(now: now), now: now))
        let rest = all.without(games)
        #expect(rest.airing.map(\.title) == ["NBA Tonight"])
        // the short one of tonight is a replay. it stays in the full list, and not in the few rows.
        #expect(rest.later.map(\.title) == ["Hawks at Magic"])
        #expect(rest.best(3, besides: league, now: now).map { $0.title ?? $0.channel.name } .contains("Hawks at Magic") == false)
        #expect(rest.best(3, now: now).map { $0.title ?? $0.channel.name }.contains("Hawks at Magic"))
    }
}

@MainActor
struct LiveLeagueStoreTests {
    private func until(_ condition: () -> Bool) async {
        for _ in 0..<400 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
    }

    @Test func sportsStoreUpdatesAsTheGuideLoads() async {
        for hasGames in [true, false] {
            let server = Server(stations, hasGames ? [program("Live Pistons at Lakers", -1, 1, on: "1")] : [])
            let store = LiveSearchStore(source: server, index: LiveSearchIndex(source: server), settle: .milliseconds(1))
            #expect(store.sports == nil)
            let task = Task { await store.searchSports(hidden: [], favorites: [], now: { now }) }
            await until { store.sports != nil }
            #expect(store.sports?.sports.map(\.id) == (hasGames ? ["BASKETBALL"] : []))
            #expect(store.results.isEmpty && store.games == nil)
            task.cancel()
            await task.value
        }
    }

    @Test func theGamesComeWithTheRowsAndGoWithTheSearch() async {
        let server = Server(["US: NBA Extra"] + stations, [program("Pistons at Lakers ᴸᶦᵛᵉ", -1, 1.5, on: "2")])
        let store = LiveSearchStore(source: server, index: LiveSearchIndex(source: server, file: nil, ages: .init(), rests: []), settle: .milliseconds(20))
        await store.index.prepare(forSearch: true, now: now)
        await store.index.wait()
        for (term, leagues, count) in [("nba", true, 1), ("nba", false, nil), ("nba tv", true, nil)] {
            let task = Task { await store.search(term, hidden: [], favorites: [], leagues: leagues, now: { now }) }
            await until { store.results.term == term && (store.games?.hits.count) == count }
            #expect(store.games?.hits.count == count, "\(term) \(leagues)")
            #expect(!store.isWaiting)
            task.cancel()
            await task.value
        }
        let task = Task { await store.search("nba", hidden: [], favorites: [], leagues: true, now: { now }) }
        await until { store.games != nil }
        #expect(store.results.channels.map(\.channel.id) == ["1"])
        task.cancel()
        await task.value
        await store.search("", hidden: [], favorites: [], leagues: true)
        #expect(store.games == nil && store.results.isEmpty)
    }
}
