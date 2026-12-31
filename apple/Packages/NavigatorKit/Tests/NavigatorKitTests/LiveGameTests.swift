import Foundation
@testable import NavigatorKit
import Testing

/// Friday 15 January 2027, 08:00 UTC.
private let now = Date(timeIntervalSince1970: 1_800_000_000)

struct LiveMatchupTests {
    private func title(_ text: String, isFeed: Bool = false) -> String? { LiveMatchup(text, isFeed: isFeed, year: 2027)?.title }
    private func title(_ name: String, about overview: String) -> String? { LiveMatchup(name, about: overview, year: 2027)?.title }

    @Test func aGuidesTitleHasTheTwoSides() {
        #expect(title("NBA Basketball: Houston Rockets at Los Angeles Lakers") == "Rockets at Lakers")
        #expect(title("NHL Hockey : Edmonton Oilers at Boston Bruins ᴸᶦᵛᵉ") == "Oilers at Bruins")
        #expect(title("LaLiga 26/27 : FC Barcelona - Real Madrid") == "Barcelona vs Real Madrid")
        #expect(title("PL: C Palace v B'mouth") == "Crystal Palace vs Bournemouth")
        #expect(title("NFL : Week 16: Patriots @ Jets") == "Patriots at Jets")
        #expect(title("Nogomet - Španjolska liga: Real Madrid - Sevilla") == "Real Madrid vs Sevilla")
        #expect(title("Futebol - Liga dos Campeões: Final - PSG x Arsenal") == "PSG vs Arsenal")
        #expect(title("CFP Quarterfinal at the VRBO Fiesta Bowl : Miami vs. Utah") == "Miami vs Utah")
        // the sides that no list has keep their names.
        #expect(title("Fútbol Argentino Primera División : Boca Juniors vs. Lanús") == "Boca Juniors vs Lanús")
        #expect(title("ATP Tour: Y. Hanfmann v V. Gaubas") == "Y. Hanfmann vs V. Gaubas")
        #expect(title("Pay Per View 1 Boxing Tyson Fury Vs Oleksandr Usyk UnderCard") == "Tyson Fury vs Oleksandr Usyk")
    }

    @Test func aGuideInFrenchHasTheCityLast() {
        #expect(title("Basketball NBA : Wizards de Washington c. Raptors de Toronto") == "Wizards vs Raptors")
        #expect(title("Hockey LNH : Oilers d'Edmonton c. Devils du New Jersey") == "Oilers vs Devils")
    }

    @Test func aFeedHasOneGameInItsName() {
        #expect(title("NHL 05: 10pm Maple Leafs @ Kings", isFeed: true) == "Maple Leafs at Kings")
        #expect(title("US (ESPN+ 009) | Dayton vs. George Mason (2027-01-15 12:00:10)", isFeed: true) == "Dayton vs George Mason")
        #expect(title("Rugby 1: Bath  vs Bristol  7:45pm", isFeed: true) == "Bath vs Bristol")
        #expect(title("NCAAF03: 7:30PM  7 Miami vs. 2 Utah", isFeed: true) == "Miami vs Utah")
        #expect(title("FOX ONE 08: College Basketball - Colorado State at Wisconsin (Big Ten Network) @ 30 Dec 08:00 PM ET", isFeed: true) == "Colorado State at Wisconsin")
        #expect(title("CA (TSN+ 001) | 2027 Spengler Cup: Semifinal _ Frolunda HC vs. Ilves Tampere (2027-01-15 09:00:00)", isFeed: true) == "Frolunda HC vs Ilves Tampere")
        #expect(title("US (ESPN+ 215) | Hou Christian vs. Texas A&M_CC Dec 30 7:00PM ET", isFeed: true) == "Houston Christian vs Texas A&M-Corpus Christi")
        #expect(LiveMatchup("NHL 05: 10pm Maple Leafs @ Kings", isFeed: true, year: 2027)?.clock == "10pm")
        #expect(LiveMatchup("Rugby 1: Bath vs Bristol 7:45 pm", isFeed: true, year: 2027)?.clock == "7:45pm")
        #expect(LiveMatchup("Dayton vs. George Mason (2027-01-15 12:00:10)", isFeed: true, year: 2027)?.clock == nil)
        #expect(title("End | 76ers vs. Kings | 15-01-2027", isFeed: true) == nil)
        // two feeds that are no game, and a slot without one.
        #expect(title("MAX USA 01: Women: Superprestige | Diegem @ 30 Dec 12:27 PM ET", isFeed: true) == nil)
        #expect(title("Tennis 06: TBD vs TBD - Dic 13 - 12:30 pm", isFeed: true) == nil)
    }

    @Test func aTitleThatOnlyLooksLikeAGameIsNone() {
        for text in ["News at Ten", "Harvey Birdman Attorney At Law", "Night at the Museum", "Kramer vs. Kramer", "Batman v Superman: Dawn of Justice", "Sky Sports - Premier League",
                     "Grey's Anatomy - Pilot", "NL| V ACTION", "NBA Tonight", "The World At War", "Law & Order: Special Victims Unit"] {
            #expect(title(text) == nil, "\(text)")
        }
    }

    @Test func aGameThatIsOverIsNone() {
        #expect(title("Premier League : PL: Fulham v Arsenal Hls") == nil)
        #expect(title("NBA Classics: Celtics v Lakers") == nil)
        #expect(title("LaLiga 21/22: Levante v Barcelona") == nil)
        #expect(title("UEFA Champions League: Final 2008: Manchester United v Chelsea") == nil)
        #expect(title("Next Game: Boston Celtics @ Chicago Bulls on 2027-01-15 at 08:00PM EST") == nil)
        // a name with its year in it, and a time that looks like one.
        #expect(title("Serie A: Como 1907 - AS Roma") == "Como vs Roma")
        #expect(title("Premier League: Fulham vs. Arsenal 20:12") == "Fulham vs Arsenal")
    }

    @Test func aDescriptionNamesTheTeams() {
        #expect(title("Live NHL Ice Hockey", about: "Boston Bruins v Edmonton Oilers (Face-off 12.30am). Coverage from TD Garden.") == "Bruins vs Oilers")
        #expect(title("NBA", about: "Verslag van de wedstrijd Phoenix Suns - Philadelphia 76ers, gespeeld in de NBA.") == "Suns vs 76ers")
        #expect(title("Premier League", about: "Fulham play host to Arsenal at Craven Cottage. Chelsea are next.") == "Fulham vs Arsenal")
        // a show about them, an old final, and two teams that share a last name with others.
        #expect(title("Inside the NBA", about: "The Lakers and the Celtics, by the numbers.") == nil)
        #expect(title("UEFA Champions League", about: "De finale van 17 mei 2006 tussen FC Barcelona en Arsenal.") == nil)
        #expect(title("Elite Ice Hockey League", about: "Dundee Stars host Fife Flyers.") == nil)
        #expect(title("Bundesliga", about: "Aus der VELTINS-Arena, Gelsenkirchen, Deutschland.") == nil)
    }

    @Test func aTeamIsTheOneOfItsSport() throws {
        func teams(_ text: String) -> [String?] {
            let found = LiveMatchup(text, isFeed: true, year: 2027)
            return [found?.first.team?.id, found?.second.team?.id]
        }
        #expect(teams("NBA liga: New York - San Antonio") == ["NBA NYK", "NBA SAS"])
        #expect(teams("NHL: Los Angeles at Winnipeg") == ["NHL LAK", "NHL WPG"])
        #expect(teams("Premier League: Spurs v Brighton") == ["EPL TOT", "EPL BHA"])
        #expect(teams("NHL: LA vs. MIN") == ["NHL LAK", "NHL MIN"])
        #expect(teams("Int CRI (W) '26: RSA v IND 3rd T20") == ["INT RSA", "INT IND"])
        // "SOCCER PPV 9" is a provider's channel, and it can have any sport.
        #expect(teams("Next | Warriors vs. Rockets | all | 15-01-2027 | 03:57 (GMT) | 8K EXCLUSIVE | ES: SOCCER PPV 9") == ["NBA GSW", "NBA HOU"])
        #expect(teams("Next | Fulham vs. Arsenal | all | 15-01-2027 | 20:12 (GMT) | 8K EXCLUSIVE | ES: SOCCER PPV 9") == ["EPL FUL", "EPL ARS"])
        #expect(teams("NRL 04: Sharks vs. Panthers") == [nil, nil])
        // a cricket team and a club of rugby with the name of a known team.
        #expect(teams("BBL : Hurricanes v Stars") == [nil, nil])
        #expect(teams("NRL : R6 Broncos v Cowboys") == [nil, nil])
        #expect(teams("Euroleague: Efes - Barcelona") == [nil, nil])
    }

    @Test func aCollegeIsNotTheTeamOfItsCity() {
        func teams(_ text: String, isFeed: Bool = false) -> [String?] {
            let found = LiveMatchup(text, isFeed: isFeed, year: 2027)
            return [found?.first.team?.id, found?.second.team?.id]
        }
        #expect(teams("NCAA Men's Basketball: East Carolina vs. Memphis") == ["NCAA ECU", "NCAA MEM"])
        #expect(teams("US (ESPN+ 044) | Houston vs. Utah Dec 30 4:00PM ET", isFeed: true) == ["NCAA HOU", "NCAA UTAH"])
        #expect(teams("NBA: Houston at Utah") == ["NBA HOU", "NBA UTA"])
        #expect(teams("NFL Football: Miami at Buffalo") == ["NFL MIA", "NFL BUF"])
        // three guides and a feed with one game, and none of them names the sport in the same way.
        for text in ["Miami vs. Utah", "Miami Hurricanes v Utah Utes (2027-01-15 19:30:00)", "CFP Quarterfinal at the VRBO Fiesta Bowl : Miami vs. Utah", "College Football Playoff Bowl : Miami vs. Utah (Quarterfinal #1) ᴸᶦᵛᵉ"] {
            #expect(teams(text) == ["NCAA MIA", "NCAA UTAH"], "\(text)")
        }
        #expect(teams("DAZN UK | Event 1: Gator bowl louisville vs. Auburn // UK Wed 30 Dec 4:28pm", isFeed: true) == ["NCAA LOU", "NCAA AUB"])
        #expect(teams("NCAA Men`s Basketball: Miami (OH) vs. Ohio St.") == ["NCAA M-OH", "NCAA OSU"])
        #expect(teams("ESPN+ 195: NCAA Men`s Basketball: OU vs. SMU  CHST vs. MIZ (OU vs. SMU )", isFeed: true) == ["NCAA OU", "NCAA SMU"])
        // the codes are only for a text that says college, and the names are no fighters.
        #expect(teams("OU vs. SMU") == [nil, nil])
        #expect(teams("UFC: Butler vs. Marshall") == [nil, nil])
        #expect(teams("Georgia - Florida") == [nil, nil])
        #expect(LiveMatchup("College Football", about: "The SMU Mustangs host the Wake Forest Demon Deacons in Dallas, Texas.", year: 2027)?.title == "SMU vs Wake Forest")
        #expect(LiveMatchup("College Football Live", about: "The Florida Gators and the Nebraska Cornhuskers, by the numbers.", year: 2027) == nil)
        #expect(LiveMatchup("Miami vs. Utah College Football Playoff In-Game Live Gameday", year: 2027) == nil)
    }

    @Test func twoTextsAboutOneGameAreTheSame() throws {
        func game(_ text: String) throws -> LiveMatchup { try #require(LiveMatchup(text, isFeed: true, year: 2027)) }
        let guide = try game("NBA Basketball: Houston Rockets at Los Angeles Lakers")
        #expect(guide.isSame(as: try game("NBA 26/27: Lakers v Rockets")))
        #expect(guide.isSame(as: try game("Košarka - NBA liga: LA Lakers - Houston")))
        #expect(!guide.isSame(as: try game("NBA: Suns at Lakers")))
        // no list has these, so their words tell.
        #expect(try game("Fútbol: Boca Juniors vs. Gimnasia La Plata").isSame(as: try game("Liga: Gimnasia - Boca")))
        // the women of a club, and two sports of a city.
        let men = try game("Premier League: Chelsea v Arsenal"), women = try game("Women's Super League Football: Chelsea v Arsenal")
        #expect(!men.isSame(as: women))
        #expect((men.title, women.title) == ("Chelsea vs Arsenal", "Chelsea vs Arsenal (W)"))
        #expect(!(try game("College Basketball: Duke at Virginia")).isSame(as: try game("College Football: Duke at Virginia")))
    }

    @Test func theTeamListIsWhole() {
        let rows = (SportsTeams.bundle.url(forResource: "SportsTeams", withExtension: "tsv").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "")
            .split(separator: "\n").filter { !$0.hasPrefix("#") }.map { $0.split(separator: "\t", omittingEmptySubsequences: false) }
        #expect(rows.count > 300)
        #expect(rows.allSatisfy { $0.count == 7 && $0[4].split(separator: " ").count == 2 && $0[4].split(separator: " ").allSatisfy { $0.count == 6 && UInt32($0, radix: 16) != nil } })
        #expect(Set(rows.map { "\($0[0]) \($0[1])" }).count == rows.count)
        #expect(rows.allSatisfy { (2...4).contains($0[1].count) })
    }
}

struct LiveGameTests {
    private func program(_ name: String, _ from: Double, _ to: Double, on channel: String) -> LiveProgram {
        LiveProgram(id: "\(channel) \(name) \(from)", channelID: channel, name: name, start: now.addingTimeInterval(from * 3600), end: now.addingTimeInterval(to * 3600))
    }

    private func matchup(_ text: String, isFeed: Bool = false) -> LiveMatchup? { LiveMatchup(text, isFeed: isFeed, year: 2027) }

    private func show(_ id: String, _ channel: String, _ name: String, _ from: Double = -1, _ to: Double = 2, isMention: Bool = false, about: String? = nil) -> LiveSearchHit {
        let program = program(name, from, to, on: id)
        var channel = LiveChannel(id: id, name: channel)
        if from <= 0 { channel.current = program }
        return LiveSearchHit(channel: channel, program: program, isLater: from > 0, isMention: isMention,
                             matchup: matchup(name) ?? about.flatMap { LiveMatchup(name, about: $0, year: 2027) })
    }

    private func channel(_ id: String, _ name: String, on current: String? = nil, isNamesake: Bool = false) -> LiveSearchHit {
        var channel = LiveChannel(id: id, name: name)
        channel.current = current.map { program($0, -1, 2, on: id) }
        return LiveSearchHit(channel: channel, isNamesake: isNamesake, matchup: matchup(name, isFeed: true) ?? current.flatMap(LiveEventName.notice).flatMap { matchup($0, isFeed: true) },
                             airs: current.flatMap { matchup($0) })
    }

    private func grouped(_ term: String, channels: [LiveSearchHit] = [], airing: [LiveSearchHit] = [], later: [LiveSearchHit] = []) -> LiveSearchResults {
        var results = LiveSearchResults(channels: channels, airing: airing, later: later)
        results.term = term
        return results.grouped(now: now, home: Locale(identifier: "en_US"))
    }

    @Test func aGameIsOneRowWithItsChannels() {
        let found = grouped("lakers", airing: [
            show("1", "US: TNT", "NBA: Rockets at Lakers"), show("2", "US: ESPN", "NBA: Suns at Clippers"), show("3", "UK: Sky Sports FHD", "NBA 26/27: Lakers v Rockets", -0.5, 2.5),
            show("4", "US: ESPN2 FHD", "NBA Basketball: Houston Rockets at Los Angeles Lakers"), show("5", "US: TBS", "Lakers Tonight"),
        ])
        #expect(found.airing.map(\.title) == ["Rockets at Lakers", "Suns at Clippers", "Lakers Tonight"])
        #expect(found.count == 3)
        // the one from home with the best picture first.
        #expect(found.airing[0].channels.map(\.id) == ["4", "1", "3"])
        #expect(found.airing[0].channel.id == "4")
        #expect(found.airing[0].channel.game?.sides.map { $0.team?.code } == ["HOU", "LAL"])
        #expect(found.airing[2].channel.game == nil)
        #expect(found.airing[0].id == grouped("lakers", airing: [show("1", "US: TNT", "NBA: Rockets at Lakers")]).airing[0].id)
    }

    @Test func aStationComesBeforeAFeedAndAnEmptyFeed() {
        func slot(_ id: String, _ name: String) -> LiveSearchHit {
            let hit = show(id, name, "NBA: Rockets at Lakers")
            #expect(hit.channel.identity.hasPrefix("id:"))
            return hit
        }
        let found = grouped("lakers", channels: [channel("4", "NBA 05: 10pm Rockets @ Lakers")], airing: [
            slot("1", "TSN+ 10 :"), slot("2", "TSN+ 11 :"), show("3", "US: ESPN", "NBA: Rockets at Lakers"),
        ])
        #expect(found.airing[0].channels.map(\.id) == ["3", "4", "1", "2"])
    }

    /// "62 channels" would be 18 and 44 empty ones.
    @Test func aGameOnEverySlotOfAFeedIsNotOnThem() {
        let slots = (1...20).map { show("\($0)", "Sportsnet+ \($0) :", "NBA: Rockets at Lakers") }
        #expect(grouped("lakers", airing: slots + [show("30", "US: ESPN", "NBA: Rockets at Lakers"), show("31", "TSN+ 10 :", "NBA: Rockets at Lakers")]).airing[0].channels.map(\.id) == ["30", "31"])
        // with nothing else, some of them are better than none.
        #expect(grouped("lakers", airing: slots).airing[0].channels.map(\.id) == ["1", "2", "3"])
    }

    /// 08:00 UTC is three at night in New York.
    @Test func aFeedsClockIsTurnedIntoTheViewersTime() throws {
        let names = LiveEventName(now: now)
        func hours(_ name: String) -> Double? { names.start(in: name).map { $0.timeIntervalSince(now) / 3600 } }
        #expect(hours("US (ESPN+ 096) | Texas Tech vs. Baylor Jan 15 7:00PM ET (2027-01-15 19:01:15)") == 16)
        #expect(hours("DAZN CA | Event 14: Aston Villa vs. Liverpool // UK Fri 15 Jan 8:15pm // ET Fri 15 Jan 3:15pm") == 12.25)
        #expect(hours("USA | NBA 03: Boston Celtics at Chicago Bulls | Sat 16th Jan 12:30AM PT") == 24.5)
        #expect(hours("US (ESPN+ 306) | Football: Baylor vs. Missouri (2027-01-15 19:30:00)") == 16.5)
        #expect(hours("(UK) (Dazn 035) | NCAA Football | Texas Bowl: Baylor vs. Missouri (2027-01-16 00:30:00)") == 16.5)
        // it does not say of which country its clock is.
        #expect(hours("NCAAB01: 12:00 pm Toledo vs Michigan") == nil)
        #expect(hours("(NBA 16) | Jazz vs Knicks (Knicks In_Arena) (2027-01-15 21:00:15)") == nil)
        let row = grouped("baylor", channels: [channel("1", "US (ESPN+ 096) | Texas Tech vs. Baylor Jan 15 7:00PM ET")]).channels[0]
        #expect(row.channel.game?.start == now.addingTimeInterval(16 * 3600))
        // ten hours after it began, nobody plays any more.
        #expect(grouped("baylor", channels: [channel("1", "US (ESPN+ 096) | Texas Tech vs. Baylor Jan 14 5:00PM ET")]).isEmpty)
        #expect(names.days(until: "End | Nets vs. Trail Blazers | all | 15-01-2027") == nil)
    }

    /// One guide has the wrong time zone.
    @Test func aGameStartsWhenMostOfItsChannelsSay() {
        let guide = show("1", "NL: ESPN", "Texas Bowl : Baylor vs. Missouri", 17.5, 19.5)
        let feeds = [channel("2", "US (ESPN+ 306) | Football: Baylor vs. Missouri (2027-01-15 19:30:00)"), channel("3", "(UK) (Dazn 035) | Baylor vs. Missouri (2027-01-16 00:30:00)")]
        func start(_ later: [LiveSearchHit], _ channels: [LiveSearchHit]) -> Double? {
            grouped("baylor", channels: channels, later: later).later[0].program.map { $0.start.timeIntervalSince(now) / 3600 }
        }
        #expect(start([guide], feeds) == 16.5)
        #expect(grouped("baylor", channels: feeds, later: [guide]).later[0].program?.end == now.addingTimeInterval(18.5 * 3600))
        // one against one: the guide knows better than a feed's name.
        #expect(start([guide], [feeds[0], channel("4", "US (ESPN+ 306) | Football: Baylor vs. Missouri (2027-01-15 19:30:00)")]) == 17.5)
        // the talk before the game is a part of it.
        #expect(start([show("1", "US: ESPN", "Texas Bowl : Baylor vs. Missouri", 16.25, 20)], feeds) == 16.25)
        // with no program they are still one row, although it is the next day in london.
        #expect(grouped("baylor", channels: feeds).channels.map { $0.channels.map(\.id) } == [["2", "3"]])
        // two feeds that do not agree: who comes early misses nothing.
        let match = [channel("1", "US (Paramount 015) | Torino vs. Venezia (2027-01-15 09:50:05)"), channel("2", "(CA) (Dazn 038) | Serie A | Torino vs. Venezia (2027-01-15 09:00:00)")]
        #expect(grouped("torino", channels: match).channels.map(\.channel.game?.start) == [now.addingTimeInterval(6 * 3600)])
    }

    @Test func aTeamsNextGameHasAPlaceUnderWhatIsOn() {
        let shows = ["Magical Land of Oz", "Practical Magic", "Magic Mike"].enumerated().map { show("\($0.offset)", "US: CH \($0.offset)", $0.element) }
        let game = show("9", "US: TNT", "NBA: Magic at Pacers", 20, 23)
        #expect(grouped("magic", airing: shows, later: [game]).best(3).map(\.title) == ["Practical Magic", "Magic Mike", "Magic at Pacers"])
        #expect(grouped("oz", airing: shows, later: [game]).best(3).map(\.title) == ["Magical Land of Oz", "Practical Magic", "Magic Mike"])
    }

    /// A replay at night starts before tomorrow's game.
    @Test func theLiveGameComesBeforeAReplay() {
        let replay = show("1", "UK: Sky Sports", "NBA: Rockets v Lakers", 6, 8), game = show("2", "US: ESPN", "NBA: Lakers at Pelicans ᴸᶦᵛᵉ", 21, 24)
        let again = show("3", "US: TNT", "NBA: Suns at Lakers", 3, 5), now = show("4", "US: ABC", "NBA: Suns at Lakers")
        #expect(grouped("lakers", later: [replay, game]).best(1).map(\.title) == ["Lakers at Pelicans"])
        #expect(grouped("lakers", airing: [now], later: [again, replay, game]).best(3).map(\.title) == ["Suns at Lakers", "Lakers at Pelicans", "Suns at Lakers"])
        // the list keeps the order of the clock.
        #expect(grouped("lakers", later: [replay, game]).timetable.map(\.title) == ["Rockets vs Lakers", "Lakers at Pelicans"])
        // a college plays two sports in a day.
        let day = [show("1", "ACCN", "College Basketball: SMU at Wake Forest ᴸᶦᵛᵉ", 10, 12), show("2", "CBS", "College Football: SMU vs. UCLA ᴸᶦᵛᵉ", 11, 15)]
        #expect(grouped("smu", channels: [channel("3", "SMU Network")], later: day).best(3).map(\.channel.id) == ["1", "2", "3"])
    }

    @Test func aTeamsWholeNameLeavesOutLongerWords() {
        let game = show("9", "US: TNT", "NBA: Heat at Thunder ᴸᶦᵛᵉ", 21, 24)
        let others = [channel("1", "24/7 HEATHCLIFF", isNamesake: true), channel("2", "In the Heat of the Night")]
        #expect(grouped("heat", channels: others, later: [game]).best(3).map(\.channel.id) == ["9", "2", "1"])
        // the viewer is not done: "heath" is no team.
        #expect(grouped("heath", channels: others).best(3).map(\.channel.id) == ["1", "2"])
        // three radio channels are called that too.
        let radio = (1...3).map { channel("\($0)", "JAZZ DE VILLE \($0)", isNamesake: true) }
        #expect(grouped("jazz", channels: radio, airing: [show("4", "US: ESPN", "NBA: Knicks at Jazz")]).best(3).map(\.channel.id) == ["1", "2", "4"])
    }

    @Test func aSearchIsATeam() throws {
        func isTeam(_ term: String) throws -> Bool { try #require(LiveQuery(term)).isTeam() }
        for term in ["heat", "Red Wings", "miami utah", "golden state", "man utd", "SMU", "76ers", "wake forest duke"] { #expect(try isTeam(term), "\(term)") }
        for term in ["new", "state", "red", "thunderc", "news", "real", "lakers tonight"] { #expect(try !isTeam(term), "\(term)") }
    }

    @Test func aNameInTheMiddleOfAWordWaits() {
        let found = grouped("hawks", channels: [channel("1", "NFL 03: Seahawks at Panthers")], later: [show("2", "US: TNT", "NBA: Bucks at Hawks", 20, 23)])
        #expect(found.best(3).map(\.title) == ["Bucks at Hawks", "Seahawks at Panthers"])
        let jackets = grouped("blue jackets", airing: [show("1", "US: ESPN", "Georgia Tech Yellow Jackets v Duke Blue Devils (2027-01-15 19:30:00)")], later: [show("2", "US: TNT", "NHL: Capitals at Blue Jackets", 20, 23)])
        #expect(jackets.best(3).map(\.title) == ["Capitals at Blue Jackets", "Georgia Tech vs Duke"])
    }

    @Test func aFeedIsCalledWhatIsNotTheGame() {
        func name(_ name: String) -> String { LiveChannel(id: "1", name: name).feedName }
        #expect(name("NHL 05: 10pm Maple Leafs @ Kings") == "NHL 05")
        #expect(name("USA | NBA 02: Washington Wizards at Toronto Raptors | Wed 30th Dec 7:30PM ET") == "USA | NBA 02")
        #expect(name("Next | Raptors vs. Wizards | all | 31-12-2026 | 00:27 (GMT) | 8K EXCLUSIVE | ES: SOCCER PPV 8") == "ES: SOCCER PPV 8")
        #expect(name("(NBA 05) | Raptors vs Wizards (Raptors In_Arena) (2026-12-30 19:30:00)") == "(NBA 05)")
        #expect(name("CA (TSN+ 029) | NCAA Men`s Basketball: Kansas State vs Baylor (2027-01-02 12:00:00)") == "CA (TSN+ 029)")
        #expect(name("(UK) (Dazn 035) | NCAA Football | Texas Bowl: Baylor vs. Missouri (2027-01-01 00:30:00)") == "(UK) (Dazn 035)")
        #expect(name("US | ESPN+ 05 | Lakers vs Rockets") == "US | ESPN+ 05")
        #expect(name("TSN+ 10 :") == "TSN+ 10")
        #expect(name("US: ESPN") == LiveChannel(id: "1", name: "US: ESPN").name)
        #expect(name("Raptors vs Wizards") == "Raptors vs Wizards")
    }

    @Test func aFavoriteLeads() {
        var own = show("3", "UK: Sky Sports", "NBA: Rockets at Lakers")
        own.channel.isFavorite = true
        #expect(grouped("lakers", airing: [show("1", "US: TNT FHD", "NBA: Rockets at Lakers"), own]).airing[0].channels.map(\.id) == ["3", "1"])
    }

    @Test func aFeedForAGameGoesWithIt() {
        let found = grouped("lakers", channels: [
            channel("1", "NBA 05: 10pm Rockets @ Lakers"), channel("2", "US (ESPN+ 009) | Rockets vs. Lakers (2027-01-15 01:00:00)"),
            channel("3", "US (ESPN+ 010) | Rockets vs. Lakers (2027-01-18 22:00:00)"), channel("4", "NBA 07: 7pm Suns @ Lakers"), channel("5", "NBA 08: 7pm Lakers vs Suns"),
            channel("6", "Sportsnet - Lakers", on: "NBA: Rockets at Lakers"), channel("7", "NBA: LOS ANGELES LAKERS", on: "No Game Today"),
        ], airing: [show("8", "US: TNT", "NBA: Rockets at Lakers")])
        // a feed that has no program is after the ones that have.
        #expect(found.airing.map { $0.channels.map(\.id) } == [["8", "6", "1", "2"]])
        #expect(found.channels.map(\.title) == ["Rockets vs Lakers", "Suns at Lakers", nil])
        #expect(found.channels[0].channel.game?.day != nil && found.channels[0].channel.game?.clock == nil)
        #expect(found.channels[1].channels.map(\.id) == ["4", "5"])
        #expect(found.channels[1].channel.game?.clock == "7pm")
        // every row can be in one list.
        #expect(Set((found.channels + found.airing).map(\.id)).count == 4)
    }

    @Test func aNoteAboutALaterGameIsNotOnNow() {
        #expect(LiveEventName.notice("Next Game: Rockets @ Lakers on 2027-01-15 at 10:00PM EST") == "Rockets @ Lakers on 2027-01-15 at 10:00PM EST")
        #expect(LiveEventName.notice("Next EVENT: Serie A - Cagliari vs. Genoa")?.hasPrefix("Serie A") == true)
        #expect(LiveEventName.notice("Upcoming - MLB Network Strike Zone") != nil)
        #expect(["Next of Kin", "Upcoming Superstars", "NBA: Rockets at Lakers", "Up"].allSatisfy { LiveEventName.notice($0) == nil })

        func note(_ id: String, _ channel: String, _ name: String) -> LiveSearchHit {
            var hit = show(id, channel, name)
            hit = LiveSearchHit(channel: hit.channel, program: hit.program, matchup: LiveEventName.notice(name).flatMap { matchup($0, isFeed: true) })
            return hit
        }
        let tonight = show("1", "US: TNT", "NBA: Rockets at Lakers", 18, 21)
        let notes = [
            note("2", "NBA 01", "Next Game: Houston Rockets @ Los Angeles Lakers on 2027-01-15 at 10:00PM EST"),
            note("3", "NBA 02", "Upcoming (Los Angeles Lakers v Houston Rockets (2027-01-15 22:00:00) | 2027-01-15 10:00:00 PM)"),
            note("4", "NBA 03", "Next Game: Los Angeles Lakers @ Phoenix Suns on 2027-01-18 at 08:00PM EST"),
            note("5", "NHL 01", "Next Game: NHL Hockey on 2027-01-15 at 08:00PM EST"),
        ]
        let found = grouped("lakers", airing: notes, later: [tonight])
        #expect(found.airing.isEmpty)
        #expect(found.later.map { $0.channels.map(\.id) } == [["1", "2", "3"]])
        // the note is not the program of the game.
        #expect(found.later[0].channels.allSatisfy { $0.current == nil })
        #expect(found.channels.map(\.title) == ["Lakers at Suns", nil] && found.channels.map(\.isIdle) == [false, true])
        #expect(found.channels[0].channel.game?.day != nil)

        // the channel that the viewer named says when it has something.
        let named = grouped("lakers tv", channels: [channel("1", "Lakers TV", on: "Next Game: Rockets @ Lakers on 2027-01-15 at 10:00PM EST", isNamesake: true)])
        #expect(named.channels.map(\.title) == [nil, "Rockets at Lakers"] && named.channels[0].isIdle)
    }

    @Test func theTextThatKnowsTheTeamsNamesTheGame() {
        let found = grouped("lakers", channels: [channel("1", "PPV 3: Houston vs Lakers (2027-01-15 22:00:00)"), channel("2", "NBA 05: Rockets @ Lakers (2027-01-15 22:00:00)")])
        #expect(found.channels.count == 1)
        #expect(found.channels[0].channel.game?.sides.map { $0.team?.code } == ["HOU", "LAL"])
    }

    @Test func aFeedsClockIsOfAnyCountry() {
        let dates = LiveEventName(now: now)
        // the game starts at 02:00 utc on the 16th, which is the evening of the 15th in america.
        let start = now.addingTimeInterval(18 * 3600)
        #expect(dates.isNear("ESPN+ 009 | Rockets vs. Lakers (2027-01-15 21:00:00)", to: start))
        #expect(dates.isNear("ESPN+ 009 | Rockets vs. Lakers (2027-01-16 03:00:00)", to: start))
        #expect(dates.isNear("Rockets v Lakers | Fri 15th Jan 9:00PM", to: start) && dates.isNear("NBA 05: 10pm Rockets @ Lakers", to: start))
        #expect(!dates.isNear("ESPN+ 009 | Rockets vs. Lakers (2027-01-16 21:00:00)", to: start))
        #expect(!dates.isNear("ESPN+ 009 | Rockets vs. Lakers (2027-01-14 21:00:00)", to: start))
    }

    @Test func aChannelThatFitsShowsItsGame() {
        // the viewer looks for the team, so the game is the answer.
        let team = grouped("lakers", channels: [channel("1", "Sportsnet - Lakers", on: "NBA: Rockets at Lakers")])
        #expect(team.airing.map(\.title) == ["Rockets at Lakers"] && team.channels.isEmpty)
        // and here for the channel.
        let named = grouped("tnt", channels: [channel("1", "US: TNT", on: "NBA: Rockets at Lakers", isNamesake: true)])
        #expect(named.channels.map(\.title) == [nil] && named.airing.isEmpty)
        // the channel is about another game now.
        #expect(grouped("lakers", channels: [channel("1", "Sportsnet - Lakers", on: "NBA: Suns at Clippers")]).channels.map(\.channel.id) == ["1"])
    }

    @Test func eachTimeIsARowOfItsOwn() {
        let found = grouped("lakers", airing: [show("1", "TNT", "NBA: Rockets at Lakers")], later: [
            show("2", "ESPN", "NBA: Rockets at Lakers", 1, 3), show("3", "TBS", "NBA: Rockets at Lakers", 1, 3), show("4", "TBS", "NBA: Rockets at Lakers", 9, 11),
        ])
        #expect(found.airing.map(\.channels.count) == [1])
        #expect(found.later.map { $0.channels.map(\.id) } == [["2", "3"], ["4"]])
        #expect(Set((found.airing + found.later).map(\.id)).count == 3)
    }

    @Test func aGameFromADescriptionIsNoMention() {
        let found = grouped("lakers", airing: [
            show("1", "TNT", "A Film", isMention: true), show("2", "ESPN", "NBA Basketball", isMention: true, about: "Houston Rockets at Los Angeles Lakers. From Crypto.com Arena."),
        ])
        #expect(found.airing.map(\.title) == ["Rockets vs Lakers", "A Film"])
        #expect(found.airing.map(\.isMention) == [false, true] && found.isOnNow)
    }

    @Test func aGameIsWhatIsOnInItsMiddle() throws {
        let game = try #require(grouped("lakers", airing: [show("1", "TNT", "NBA: Rockets at Lakers", -1, 2)]).airing[0].channel.game)
        #expect(game.isShown(by: program("NBA Basketball", -0.5, 1.5, on: "2")))
        #expect(!game.isShown(by: program("Postgame", 2, 3, on: "1")) && !game.isShown(by: program("Pregame", -2, -0.5, on: "2")))
        // a channel that gives the game less time, and one that cuts it into parts.
        #expect(game.isShown(by: program("NBA Basketball: Lakers vs Rockets", -1, 0.4, on: "2")) && game.isShown(by: program("NBA: Rockets at Lakers", 1, 2, on: "3")))
        #expect(!game.isShown(by: program("Next Game: Rockets @ Lakers", -2, 0, on: "2")) && !game.isShown(by: program("NBA: Suns at Clippers", 1, 2, on: "2")))
        // a feed is for its game only.
        let feed = try #require(grouped("lakers", channels: [channel("1", "NBA 05: 10pm Rockets @ Lakers")]).channels[0].channel.game)
        #expect(feed.isShown(by: program("NBA", 0, 1, on: "1")))
    }
}

struct MatchupTileTests {
    private func tile(_ one: String, _ other: String, sport: LiveSport) throws -> MatchupTile {
        let first = try #require(SportsTeams.shared.team(one, sport: sport)), second = try #require(SportsTeams.shared.team(other, sport: sport))
        return try #require(MatchupTile(first, second))
    }

    @Test func eachSideHasItsTeamsColor() throws {
        let game = try tile("Rockets", "Lakers", sport: .basketball)
        #expect((game.leading.code, game.trailing.code) == ("HOU", "LAL"))
        #expect(game.leading.ground == LogoTile.RGB(0xCE1141) && game.trailing.ground == LogoTile.RGB(0x552583))
        // the second color is the edge. a gray one is darker than a white crest.
        #expect(LogoColor(game.leading.trim).lightness < 0.75 && LogoColor(game.trailing.trim).lightness > 0.8)
        // yellow keeps its color and has black letters.
        let yellow = try tile("Borussia Dortmund", "Real Madrid", sport: .soccer)
        #expect(yellow.leading.ink == LogoTile.black && yellow.trailing.ink == LogoTile.white)
    }

    @Test func theColorsFlowAroundEachOther() throws {
        let game = try tile("Rockets", "Lakers", sport: .basketball)
        for isDark in [true, false] {
            let ground = MatchupGround(game, .tile, isDark: isDark)
            #expect((ground.width, ground.height, ground.pixels.count) == (160, 90, 160 * 90 * 4))
            #expect(stride(from: 3, to: ground.pixels.count, by: 4).allSatisfy { ground.pixels[$0] == 255 })
            // each side keeps its team's hue where its crest is, and has the second color at its rim.
            for (half, crest, rim) in [(game.leading, (0.255, 0.5), (0.1, 0.97)), (game.trailing, (0.745, 0.5), (0.9, 0.03))] {
                #expect(LogoColor.turn(LogoColor(ground.color(crest.0, crest.1)).hue, LogoColor(half.ground).hue) < 6)
                #expect(LogoColor.distance(ground.color(rim.0, rim.1), half.trim) < 0.08)
            }
        }
        // on a white page nothing is dark.
        let dark = MatchupGround(game, .tile, isDark: true), light = MatchupGround(game, .tile, isDark: false)
        #expect(LogoColor(dark.color(0.95, 0.95)).lightness < 0.4 && LogoColor(light.color(0.95, 0.95)).lightness > 0.5)
    }

    @Test func theColorsEndInTheSheet() throws {
        let ground = MatchupGround(try tile("Rockets", "Lakers", sport: .basketball), .sheet, isDark: false)
        func alpha(_ down: Double) -> UInt8 { ground.pixels[Int(down * Double(ground.height)) * ground.width * 4 + 3] }
        #expect(alpha(0) < 80 && alpha(0.4) == 255 && alpha(0.6) == 255 && alpha(0.95) == 0)
        // a color is multiplied by its alpha.
        #expect(stride(from: 0, to: ground.pixels.count, by: 4).allSatisfy { ground.pixels[$0..<$0 + 3].max()! <= ground.pixels[$0 + 3] })
        // both apps have the same grain.
        #expect(abs(MatchupGround.grain(3, 7) - -0.334386) < 0.00001 && abs(MatchupGround.grain(400, 250) - 0.403143) < 0.00001)
    }

    @Test func twoTeamsInRedDoNotLookLikeOne() throws {
        let game = try tile("Rockets", "Bulls", sport: .basketball)
        #expect(game.leading.ground != LogoTile.RGB(0xCE1141) && game.trailing.ground == LogoTile.RGB(0xCE1141))
    }

    @Test func aSideThatNoListHasLeavesTheLogo() throws {
        let known = try #require(LiveMatchup("Premier League: Spurs v Brighton", year: 2027)), half = try #require(LiveMatchup("Copa del Rey: Real Ávila v Real Madrid", year: 2027))
        #expect(MatchupTile(LiveGame(known, channels: [])) != nil && MatchupTile(LiveGame(half, channels: [])) == nil)
    }

    @Test func aCrestInTheColorOfItsGroundGetsALine() throws {
        /// A square of `size` in the middle of a clear picture, with a rim of its own when that has a color.
        func crest(_ fill: UInt32, rim: UInt32? = nil) throws -> MatchupCrest {
            var pixels = [UInt8](repeating: 0, count: 100 * 100 * 4)
            for y in 30..<70 {
                for x in 20..<80 {
                    let isRim = x < 26 || x >= 74 || y < 36 || y >= 64, color = LogoTile.RGB(isRim ? rim ?? fill : fill), at = (y * 100 + x) * 4
                    (pixels[at], pixels[at + 1], pixels[at + 2], pixels[at + 3]) = (color.red, color.green, color.blue, 255)
                }
            }
            return try #require(MatchupCrest(pixels: pixels, width: 100, height: 100))
        }
        let red = LogoTile.RGB(0xCE1141), plain = try crest(0xC8102E)
        #expect((plain.left, plain.top, plain.width, plain.height) == (0.2, 0.3, 0.6, 0.4))
        // a blue that is as dark hides it too. a yellow does not.
        #expect(plain.needsLine(on: red) && plain.needsLine(on: LogoTile.RGB(0x1D428A)) && !plain.needsLine(on: LogoTile.RGB(0xFDE100)))
        #expect(MatchupCrest.isLight(LogoTile.RGB(0xFDE100)) && !MatchupCrest.isLight(red))
        #expect(try !crest(0xC8102E, rim: 0xFFFFFF).needsLine(on: red))
        #expect(MatchupCrest(pixels: [UInt8](repeating: 0, count: 400), width: 10, height: 10) == nil)
    }

    /// Every two teams of a league have letters that read, sides that differ, and a crest to look for.
    @Test func everyTileReads() throws {
        let file = try #require(SportsTeams.bundle.url(forResource: "SportsTeams", withExtension: "tsv"))
        let rows = try String(contentsOf: file, encoding: .utf8)
            .split(separator: "\n").filter { !$0.hasPrefix("#") }.map { $0.split(separator: "\t", omittingEmptySubsequences: false).map(String.init) }
        #expect(rows.allSatisfy { $0.count == 7 && $0[6].hasPrefix("https://") && URL(string: $0[6]) != nil })
        for league in Dictionary(grouping: rows, by: { $0[0] }).values {
            let teams = league.map { row in
                SportsTeam(id: row[0] + row[1], league: row[0], code: row[1], name: row[2], short: row[3], colors: row[4].split(separator: " ").compactMap { UInt32($0, radix: 16) }, sport: nil)
            }
            for (at, one) in teams.enumerated() {
                for (next, other) in teams[(at + 1)...].enumerated() {
                    let game = try #require(MatchupTile(one, other))
                    if next == 0 {
                        // white letters on the lighter colors of a white page.
                        let ground = MatchupGround(game, .tile, isDark: false)
                        for (half, place) in [(game.leading, 0.255), (game.trailing, 0.745)] {
                            let white = LogoColor.whiteContrast(ground.color(place, 0.5))
                            #expect(half.ink == LogoTile.white ? white > 2.5 : 18 / white > 4.5, "\(one.id) \(other.id) \(half.code) \(white)")
                        }
                    }
                    #expect(LogoColor.distance(game.leading.ground, game.trailing.ground) > 0.09, "\(one.id) \(other.id)")
                    for half in [game.leading, game.trailing] {
                        let white = LogoColor.whiteContrast(half.ground)
                        #expect(half.ink == LogoTile.white ? white > 2.95 : 18 / white > 4.5, "\(half.code)")
                    }
                }
            }
        }
    }
}
