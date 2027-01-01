import Foundation
@testable import NavigatorKit
import Testing

/// Friday 15 January 2027, 08:00 UTC.
private let now = Date(timeIntervalSince1970: 1_800_000_000)

struct LiveMatchupTests {
    private func title(_ text: String, isFeed: Bool = false) -> String? { LiveMatchup(text, isFeed: isFeed, year: 2027)?.title }
    private func title(_ name: String, about overview: String) -> String? { LiveMatchup(name, about: overview, year: 2027)?.title }

    @Test func aGuidesTitleHasTheTwoSides() {
        #expect(title("NBA Basketball: Detroit Pistons at Los Angeles Lakers") == "Pistons at Lakers")
        #expect(title("NHL Hockey : Calgary Flames at Nashville Predators ᴸᶦᵛᵉ") == "Flames at Predators")
        #expect(title("LaLiga 26/27 : FC Barcelona - Valencia") == "Barcelona vs Valencia")
        #expect(title("PL: Nott'm Forest v Sund'land") == "Nottingham Forest vs Sunderland")
        #expect(title("NFL : Week 11: Colts @ Browns") == "Colts at Browns")
        #expect(title("Nogomet - Španjolska liga: Real Madrid - Getafe") == "Real Madrid vs Getafe")
        #expect(title("Futebol - Liga dos Campeões: Final - Juventus x Liverpool") == "Juventus vs Liverpool")
        #expect(title("CFP Quarterfinal at the Harvest Bowl : Memphis vs. Minnesota") == "Memphis vs Minnesota")
        // the sides that no list has keep their names.
        #expect(title("Fútbol Andino Primera División : Río Norte vs. San Julián") == "Río Norte vs San Julián")
        #expect(title("ATP Tour: R. Delvaro v T. Ostrand") == "R. Delvaro vs T. Ostrand")
        #expect(title("Pay Per View 1 Boxing Marco Dell Vs Anton Ruzic UnderCard") == "Marco Dell vs Anton Ruzic")
    }

    @Test func aTournamentCanNameTheSport() {
        for name in ["Big Bash League", "BBL", "WBBL", "T20I", "ICC"] {
            let game = LiveMatchup("\(name): Norwood v Truro", year: 2027)
            #expect(game?.sport == .cricket, "\(name)")
            #expect(game?.isWomen == (name == "WBBL"))
        }
        for name in ["Wimbledon", "Davis Cup", "ATP Tour", "WTA"] {
            let game = LiveMatchup("\(name): R. Delvaro v T. Ostrand", year: 2027)
            #expect(game?.sport == .tennis, "\(name)")
            #expect(game?.title == "R. Delvaro vs T. Ostrand")
        }
        let cup = LiveMatchup("United Cup R. Delvaro v T. Ostrand Group A", year: 2027)
        #expect(cup?.sport == .tennis && cup?.title == "R. Delvaro vs T. Ostrand")
        #expect(LiveMatchup("Table Tennis: R. Delvaro v T. Ostrand", year: 2027)?.sport == .tableTennis)
        #expect(LiveMatchup("BBL Basketball: Norwood v Truro", year: 2027)?.sport == .basketball)
    }

    @Test func aCourtIsNotAPlayer() {
        let session = "Live Wimbledon: Centre Court - Day One"
        #expect(title(session) == nil)
        #expect(LiveMatchup.broadcastSport(session, year: 2027) == .tennis)
        #expect(LiveMatchup.broadcastSport("Live Big Bash League", year: 2027) == .cricket)
        #expect(LiveMatchup.broadcastSport("Table Tennis", year: 2027) == .tableTennis)
        for name in ["Live Big Bash", "Wimbledon Hls", "ICC 2011"] {
            #expect(LiveMatchup.broadcastSport(name, year: 2027) == nil, "\(name)")
        }
    }

    @Test func aGuideInFrenchHasTheCityLast() {
        #expect(title("Basketball NBA : Kings de Sacramento c. Spurs de San Antonio") == "Kings vs Spurs")
        #expect(title("Hockey LNH : Ducks d'Anaheim c. Avalanche du Colorado") == "Ducks vs Avalanche")
    }

    @Test func aFeedHasOneGameInItsName() {
        #expect(title("NHL 11: 10pm Red Wings @ Kings", isFeed: true) == "Red Wings at Kings")
        #expect(title("US (VORN+ 017) | Akron vs. Drake (2027-01-15 12:00:25)", isFeed: true) == "Akron vs Drake")
        #expect(title("Rugby 4: Truro  vs Exeter  7:45pm", isFeed: true) == "Truro vs Exeter")
        #expect(title("NCAAF06: 7:30PM  7 Memphis vs. 2 Minnesota", isFeed: true) == "Memphis vs Minnesota")
        #expect(title("OVAL ONE 14: College Basketball - Oregon State at Purdue (Oval Ten Network) @ 30 Dec 08:00 PM ET", isFeed: true) == "Oregon State at Purdue")
        #expect(title("CA (MAPLE+ 003) | 2027 Alpine Cup: Semifinal _ Norrvik HC vs. Lumi Oulanka (2027-01-15 09:00:00)", isFeed: true) == "Norrvik HC vs Lumi Oulanka")
        #expect(title("US (VORN+ 233) | Texas A&M_CC vs. Hou Christian Dec 28 6:30PM ET", isFeed: true) == "Texas A&M-Corpus Christi vs Houston Christian")
        #expect(LiveMatchup("NHL 11: 10pm Red Wings @ Kings", isFeed: true, year: 2027)?.clock == "10pm")
        #expect(LiveMatchup("Rugby 4: Truro vs Exeter 7:45 pm", isFeed: true, year: 2027)?.clock == "7:45pm")
        #expect(LiveMatchup("Akron vs. Drake (2027-01-15 12:00:25)", isFeed: true, year: 2027)?.clock == nil)
        #expect(title("End | Hawks vs. Magic | 15-01-2027", isFeed: true) == nil)
        // two feeds that are no game, and a slot without one.
        #expect(title("RIA USA 03: Women: Hillcrest Cup | Norwood @ 30 Dec 12:27 PM ET", isFeed: true) == nil)
        #expect(title("Tennis 09: TBD vs TBD - Dic 17 - 11:30 am", isFeed: true) == nil)
    }

    @Test func aTitleThatOnlyLooksLikeAGameIsNone() {
        for text in ["Notes at Nine", "Harold Finch Lawyer At Large", "Night at the Lighthouse", "Keller vs. Keller", "Starling v Magpie: Dawn of Feathers", "Oval Sports - Premier League",
                     "Mara's Harbour - Pilot", "NL| V HARBOR", "NBA Tonight", "The Valley At War", "Rule & Reason: Special Cases Unit"] {
            #expect(title(text) == nil, "\(text)")
        }
    }

    @Test func aGameThatIsOverIsNone() {
        #expect(title("Premier League : PL: Brentford v Everton Hls") == nil)
        #expect(title("NBA Classics: Nets v Lakers") == nil)
        #expect(title("LaLiga 20/21: Getafe v Barcelona") == nil)
        #expect(title("UEFA Champions League: Final 2009: Manchester United v Liverpool") == nil)
        #expect(title("Next Game: Brooklyn Nets @ Miami Heat on 2027-01-15 at 08:00PM EST") == nil)
        // a name with its year in it, and a time that looks like one.
        #expect(title("Serie A: Como 1907 - Torino") == "Como vs Torino")
        #expect(title("Premier League: Brentford vs. Everton 20:14") == "Brentford vs Everton")
    }

    @Test func aDescriptionNamesTheTeams() {
        #expect(title("Live NHL Ice Hockey", about: "Nashville Predators v Calgary Flames (Face-off 12.30am). Coverage from Bridge Hall.") == "Predators vs Flames")
        #expect(title("NBA", about: "Samenvatting van Denver Nuggets - Indiana Pacers, gespeeld in de NBA.") == "Nuggets vs Pacers")
        #expect(title("Premier League", about: "Brentford play host to Everton at the River Stand. Chelsea are next.") == "Brentford vs Everton")
        // a show about them, an old final, and two teams that share a last name with others.
        #expect(title("Around the NBA", about: "The Lakers and the Celtics, by the numbers.") == nil)
        #expect(title("UEFA Champions League", about: "De finale van 28 mei 2011 tussen FC Barcelona en Everton.") == nil)
        #expect(title("Northern Ice Hockey League", about: "Harbour Stars host Dale Flyers.") == nil)
        #expect(title("Bundesliga", about: "Aus der Nordlicht-Arena, Bremerhaven, Deutschland.") == nil)
    }

    @Test func aTeamIsTheOneOfItsSport() throws {
        func teams(_ text: String) -> [String?] {
            let found = LiveMatchup(text, isFeed: true, year: 2027)
            return [found?.first.team?.id, found?.second.team?.id]
        }
        #expect(teams("NBA liga: New York - Portland") == ["NBA NYK", "NBA POR"])
        #expect(teams("NHL: Los Angeles at Vancouver") == ["NHL LAK", "NHL VAN"])
        #expect(teams("Premier League: Spurs v Sunderland") == ["EPL TOT", "EPL SUN"])
        #expect(teams("NHL: LA vs. BUF") == ["NHL LAK", "NHL BUF"])
        #expect(teams("Int CRI (W) '26: ENG v PAK 2nd T20") == ["INT ENG", "INT PAK"])
        // "SOCCER PPV 4" is a provider's channel, and it can have any sport.
        #expect(teams("Next | Warriors vs. Pistons | all | 15-01-2027 | 03:41 (GMT) | 8K SPECIAL | ES: SOCCER PPV 4") == ["NBA GSW", "NBA DET"])
        #expect(teams("Next | Brentford vs. Everton | all | 15-01-2027 | 20:14 (GMT) | 8K SPECIAL | ES: SOCCER PPV 4") == ["EPL BRE", "EPL EVE"])
        #expect(teams("NRL 07: Sharks vs. Raiders") == [nil, nil])
        // a cricket team and a club of rugby with the name of a known team.
        #expect(teams("BBL : Thunder v Hurricanes") == ["BBL SYT", "BBL HBH"])
        #expect(teams("NRL : R9 Cowboys v Titans") == [nil, nil])
        #expect(teams("Euroleague: Partizan - Barcelona") == [nil, nil])
    }

    @Test func aCollegeIsNotTheTeamOfItsCity() {
        func teams(_ text: String, isFeed: Bool = false) -> [String?] {
            let found = LiveMatchup(text, isFeed: isFeed, year: 2027)
            return [found?.first.team?.id, found?.second.team?.id]
        }
        #expect(teams("NCAA Men's Basketball: East Carolina vs. Temple") == ["NCAA ECU", "NCAA TEM"])
        #expect(teams("US (VORN+ 271) | Minnesota vs. Indiana Dec 28 5:30PM ET", isFeed: true) == ["NCAA MINN", "NCAA IU"])
        #expect(teams("NBA: Minnesota at Indiana") == ["NBA MIN", "NBA IND"])
        #expect(teams("NFL Football: Houston at Denver") == ["NFL HOU", "NFL DEN"])
        // three guides and a feed with one game, and none of them names the sport in the same way.
        for text in ["Memphis vs. Minnesota", "Memphis Tigers v Minnesota Golden Gophers (2027-01-15 19:30:00)", "CFP Quarterfinal at the Harvest Bowl : Memphis vs. Minnesota", "College Football Playoff Bowl : Memphis vs. Minnesota (Quarterfinal #1) ᴸᶦᵛᵉ"] {
            #expect(teams(text) == ["NCAA MEM", "NCAA MINN"], "\(text)")
        }
        #expect(teams("OVAL UK | Event 6: Harvest bowl clemson vs. Auburn // UK Wed 30 Dec 5:45pm", isFeed: true) == ["NCAA CLEM", "NCAA AUB"])
        #expect(teams("NCAA Men`s Basketball: Miami (OH) vs. Kent St.") == ["NCAA M-OH", "NCAA KENT"])
        #expect(teams("VORN+ 166: NCAA Men`s Basketball: KU vs. TCU  UNLV vs. ORE (KU vs. TCU )", isFeed: true) == ["NCAA KU", "NCAA TCU"])
        // the codes are only for a text that says college, and the names are no fighters.
        #expect(teams("KU vs. TCU") == [nil, nil])
        #expect(teams("UFC: Temple vs. Marshall") == [nil, nil])
        #expect(teams("Georgia - Florida") == [nil, nil])
        #expect(LiveMatchup("College Football", about: "The SMU Mustangs host the Iowa State Cyclones in Dallas, Texas.", year: 2027)?.title == "SMU vs Iowa State")
        // "NCAA" is a sport's word too, in each form that guides have.
        for name in ["NCAA Football", "NCAAF", "NCAA College Football"] {
            #expect(LiveMatchup(name, about: "Samenvatting van Arkansas Razorbacks - Florida Gators, gespeeld in de Harvest Bowl.", year: 2027)?.title == "Arkansas vs Florida", "\(name)")
        }
        #expect(LiveMatchup("College Football Live", about: "The Florida Gators and the Arkansas Razorbacks, by the numbers.", year: 2027) == nil)
        #expect(LiveMatchup("Memphis vs. Minnesota College Football Playoff In-Game Live Gameday", year: 2027) == nil)
    }

    @Test func collegeHockeyUsesTheSchoolCrests() throws {
        let game = try #require(LiveMatchup("College Hockey: Bemidji St. vs Boston College", year: 2027))
        let schools = try #require(LiveMatchup("Bemidji St vs Boston College", year: 2027))
        #expect(schools.key == game.key)
        #expect(schools.sport == nil)
        #expect(game.sport == .hockey)
        #expect(game.title == "Bemidji State vs Boston College")
        #expect(game.first.team?.icon?.lastPathComponent == "132.png")
        #expect(game.second.team?.icon?.lastPathComponent == "103.png")
        #expect(LiveMatchup("NCAAH: BC v BST", year: 2027)?.key == game.key)
        #expect(LiveMatchup("NCAA Women's Ice Hockey: St. Cloud St vs Minnesota Duluth", year: 2027)?.hasTeams == true)
    }

    @Test func theGLeagueKeepsItsOwnTeams() throws {
        let game = try #require(LiveMatchup("Osceola Magic at Westchester Knicks", year: 2027))
        #expect(game.sport == .basketball)
        #expect(game.title == "Osceola Magic at Westchester Knicks")
        #expect(game.first.team?.icon?.lastPathComponent == "osc.png")
        #expect(game.second.team?.icon?.lastPathComponent == "wes.png")
        for text in ["NBA G League: Magic at Knicks", "G-League: OSC vs WES", "G League: Osceola at Westchester"] {
            #expect(LiveMatchup(text, year: 2027)?.key == game.key, "\(text)")
        }
        #expect(LiveMatchup("NBA: Magic at Knicks", year: 2027)?.key == "NBA NYK-NBA ORL")
        #expect(LiveMatchup("College Park Skyhawks vs Maine Celtics", year: 2027)?.key == "GLEAGUE CPS-GLEAGUE MNE")
    }

    @Test func theUnitedCupUsesCountryFlags() throws {
        let game = try #require(LiveMatchup("United Cup: Kroatien gegen Kasachstan", year: 2027))
        #expect(game.sport == .tennis)
        #expect(game.first.team?.id == "INT CRO")
        #expect(game.second.team?.icon?.lastPathComponent == "kaz.png")
        #expect(LiveMatchup("United Cup: Croatia vs Kazakhstan", year: 2027)?.key == game.key)
    }

    @Test func twoTextsAboutOneGameAreTheSame() throws {
        func game(_ text: String) throws -> LiveMatchup { try #require(LiveMatchup(text, isFeed: true, year: 2027)) }
        let guide = try game("NBA Basketball: Detroit Pistons at Los Angeles Lakers")
        #expect(guide.isSame(as: try game("NBA 26/27 : Lakers v Pistons")))
        #expect(guide.isSame(as: try game("Košarka - NBA liga: LA Lakers - Detroit")))
        #expect(!guide.isSame(as: try game("NBA: Suns at Lakers")))
        // no list has these, so their words tell.
        #expect(try game("Fútbol: Norte Juniors vs. Colegiales San Blas").isSame(as: try game("Liga: Colegiales - Norte")))
        // the women of a club, and two sports of a city.
        let men = try game("Premier League: Chelsea v Everton"), women = try game("Women's Super League Football: Chelsea v Everton")
        #expect(!men.isSame(as: women))
        #expect((men.title, women.title) == ("Chelsea vs Everton", "Chelsea vs Everton (W)"))
        #expect(!(try game("College Basketball: Duke at Syracuse")).isSame(as: try game("College Football: Duke at Syracuse")))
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
            show("1", "US: ZUM", "NBA: Pistons at Lakers"), show("2", "US: VORN", "NBA: Suns at Clippers"), show("3", "UK: Oval Sports FHD", "NBA 26/27 : Lakers v Pistons", -0.5, 2.5),
            show("4", "US: VORN2 FHD", "NBA Basketball: Detroit Pistons at Los Angeles Lakers"), show("5", "US: OKO", "Lakers Tonight"),
        ])
        #expect(found.airing.map(\.title) == ["Pistons at Lakers", "Suns at Clippers", "Lakers Tonight"])
        #expect(found.count == 3)
        // the one from home with the best picture first.
        #expect(found.airing[0].channels.map(\.id) == ["4", "1", "3"])
        #expect(found.airing[0].channel.id == "4")
        #expect(found.airing[0].channel.game?.sides.map { $0.team?.code } == ["DET", "LAL"])
        #expect(found.airing[2].channel.game == nil)
        #expect(found.airing[0].id == grouped("lakers", airing: [show("1", "US: ZUM", "NBA: Pistons at Lakers")]).airing[0].id)
    }

    @Test func aStationComesBeforeAFeedAndAnEmptyFeed() {
        func slot(_ id: String, _ name: String) -> LiveSearchHit {
            let hit = show(id, name, "NBA: Pistons at Lakers")
            #expect(hit.channel.identity.hasPrefix("id:"))
            return hit
        }
        let found = grouped("lakers", channels: [channel("4", "NBA 13: 10pm Pistons @ Lakers")], airing: [
            slot("1", "MAPLE+ 10 :"), slot("2", "MAPLE+ 11 :"), show("3", "US: VORN", "NBA: Pistons at Lakers"),
        ])
        #expect(found.airing[0].channels.map(\.id) == ["3", "4", "1", "2"])
    }

    /// "62 channels" would be 18 and 44 empty ones.
    @Test func aGameOnEverySlotOfAFeedIsNotOnThem() {
        let slots = (1...20).map { show("\($0)", "NordNet+ \($0) :", "NBA: Pistons at Lakers") }
        #expect(grouped("lakers", airing: slots + [show("30", "US: VORN", "NBA: Pistons at Lakers"), show("31", "MAPLE+ 10 :", "NBA: Pistons at Lakers")]).airing[0].channels.map(\.id) == ["30", "31"])
        // with nothing else, some of them are better than none.
        #expect(grouped("lakers", airing: slots).airing[0].channels.map(\.id) == ["1", "2", "3"])
    }

    /// 08:00 UTC is three at night in New York.
    @Test func aFeedsClockIsTurnedIntoTheViewersTime() throws {
        let names = LiveEventName(now: now)
        func hours(_ name: String) -> Double? { names.start(in: name).map { $0.timeIntervalSince(now) / 3600 } }
        #expect(hours("US (VORN+ 142) | West Virginia vs. Vanderbilt Jan 15 7:00PM ET (2027-01-15 19:02:20)") == 16)
        #expect(hours("OVAL CA | Event 22: Aston Villa vs. Newcastle // UK Fri 15 Jan 8:15pm // ET Fri 15 Jan 3:15pm") == 12.25)
        #expect(hours("USA | NBA 06: Brooklyn Nets at Miami Heat | Sat 16th Jan 12:30AM PT") == 24.5)
        #expect(hours("US (VORN+ 288) | Football: Vanderbilt vs. Tulane (2027-01-15 19:30:00)") == 16.5)
        #expect(hours("(UK) (Oval 061) | NCAA Football | Harvest Bowl: Vanderbilt vs. Tulane (2027-01-16 00:30:00)") == 16.5)
        // it says gmt and means paris.
        #expect(hours("Next | Pistons vs. Lakers | all | 16-01-2027 | 01:00 (GMT)") == 16)
        // it does not say of which country its clock is.
        #expect(hours("NCAAB04: 12:00 pm Toledo vs Iowa") == nil)
        #expect(hours("(NBA 23) | Jazz vs Magic (Magic In_Arena) (2027-01-15 21:00:15)") == nil)
        let row = grouped("vanderbilt", channels: [channel("1", "US (VORN+ 142) | West Virginia vs. Vanderbilt Jan 15 7:00PM ET")]).channels[0]
        #expect(row.channel.game?.start == now.addingTimeInterval(16 * 3600))
        // ten hours after it began, nobody plays any more.
        #expect(grouped("vanderbilt", channels: [channel("1", "US (VORN+ 142) | West Virginia vs. Vanderbilt Jan 14 5:00PM ET")]).isEmpty)
        #expect(names.days(until: "End | Hawks vs. Trail Blazers | all | 15-01-2027") == nil)
    }

    /// One guide has the wrong time zone.
    @Test func aGameStartsWhenMostOfItsChannelsSay() {
        let guide = show("1", "NL: VORN", "Harvest Bowl : Vanderbilt vs. Tulane", 17.5, 19.5)
        let feeds = [channel("2", "US (VORN+ 288) | Football: Vanderbilt vs. Tulane (2027-01-15 19:30:00)"), channel("3", "(UK) (Oval 061) | Vanderbilt vs. Tulane (2027-01-16 00:30:00)")]
        func start(_ later: [LiveSearchHit], _ channels: [LiveSearchHit]) -> Double? {
            grouped("vanderbilt", channels: channels, later: later).later[0].program.map { $0.start.timeIntervalSince(now) / 3600 }
        }
        #expect(start([guide], feeds) == 16.5)
        #expect(grouped("vanderbilt", channels: feeds, later: [guide]).later[0].program?.end == now.addingTimeInterval(18.5 * 3600))
        // one against one: the guide knows better than a feed's name.
        #expect(start([guide], [feeds[0], channel("4", "US (VORN+ 288) | Football: Vanderbilt vs. Tulane (2027-01-15 19:30:00)")]) == 17.5)
        // the talk before the game is a part of it.
        #expect(start([show("1", "US: VORN", "Harvest Bowl : Vanderbilt vs. Tulane", 16.25, 20)], feeds) == 16.25)
        // with no program they are still one row, although it is the next day in london.
        #expect(grouped("vanderbilt", channels: feeds).channels.map { $0.channels.map(\.id) } == [["2", "3"]])
        // two feeds that do not agree: who comes early misses nothing.
        let match = [channel("1", "US (Zephyr 027) | Torino vs. Lecce (2027-01-15 09:50:20)"), channel("2", "(CA) (Oval 064) | Serie A | Torino vs. Lecce (2027-01-15 09:00:00)")]
        #expect(grouped("torino", channels: match).channels.map(\.channel.game?.start) == [now.addingTimeInterval(6 * 3600)])
    }

    /// A guide has "Florida vs Arkansas" as the name, and the viewer types what the team is called.
    @Test func aTeamsWholeNameFindsItsGame() {
        let game = show("1", "US: VORN U", "College Basketball: Florida vs Arkansas", 5, 7, isMention: true)
        let other = show("2", "US: Meadow", "Tidewater", 20, 21, isMention: true)
        let found = grouped("florida gators", later: [other, game])
        #expect(found.hasNames)
        #expect(found.best(4, now: now).map(\.title) == ["Florida vs Arkansas"])
        // a description that names a team is no answer when the game is another one.
        #expect(!grouped("miami hurricanes", later: [game]).hasNames)
    }

    @Test func aTeamsNextGameHasAPlaceUnderWhatIsOn() {
        let shows = ["Magical Town of Elm", "Everyday Magic", "Magic Milo"].enumerated().map { show("\($0.offset)", "US: CH \($0.offset)", $0.element) }
        let game = show("9", "US: ZUM", "NBA: Magic at Grizzlies", 20, 23)
        #expect(grouped("magic", airing: shows, later: [game]).best(3, now: now).map(\.title) == ["Magic Milo", "Magic at Grizzlies", "Everyday Magic"])
        #expect(grouped("elm", airing: shows, later: [game]).best(3, now: now).map(\.title) == ["Magical Town of Elm", "Everyday Magic", "Magic Milo"])
    }

    /// Tottenham is called "Spurs" too, and one guide has two minutes before a game as a program of their own.
    @Test func aTeamsOtherNameAndTheMinutesBeforeAGame() {
        let match = show("1", "NZ: FIELD SEVEN", "Premier League: Tottenham v Sunderland", 5, 7, isMention: true), recap = show("2", "NZ: FIELD TWO", "Football: Spurs v Sunderland Hls", 1, 1.25)
        #expect(grouped("spurs", later: [recap, match]).best(2, now: now).map(\.channel.id) == ["1", "2"])
        let game = grouped("spurs", later: [show("3", "PT: OVAL TV", "NBA: Bucks x Spurs", 9.96, 10), show("4", "US: VORN", "NBA: Spurs at Bucks", 10, 12.5)])
        #expect(game.later.map(\.title) == ["Spurs at Bucks"] && game.later.map { $0.channels.count } == [2] && game.later[0].program?.start == now.addingTimeInterval(36000))
    }

    /// A replay at night starts before tomorrow's game.
    @Test func theLiveGameComesBeforeAReplay() {
        let replay = show("1", "UK: Oval Sports", "NBA: Pistons v Lakers", 6, 8), game = show("2", "US: VORN", "NBA: Lakers at Grizzlies ᴸᶦᵛᵉ", 21, 24)
        let again = show("3", "US: ZUM", "NBA: Suns at Lakers", 3, 5), onNow = show("4", "US: OLA", "NBA: Suns at Lakers")
        #expect(grouped("lakers", later: [replay, game]).best(1, now: now).map(\.title) == ["Lakers at Grizzlies"])
        #expect(grouped("lakers", airing: [onNow], later: [again, replay, game]).best(3, now: now).map(\.title) == ["Suns at Lakers", "Pistons vs Lakers", "Lakers at Grizzlies"])
        // no guide marks tonight's game, but six channels have it, so it is no replay and comes before tomorrow's.
        let tonight = (1...6).map { show("\($0)", "US: CH \($0)", "NBA: Lakers at Hornets", 8, 10.5) }
        #expect(grouped("lakers", later: [show("9", "US: VORN", "NBA: Lakers at Bucks ᴸᶦᵛᵉ", 36, 39)] + tonight).best(2, now: now).map(\.title) == ["Lakers at Hornets", "Lakers at Bucks"])
        // the list keeps the order of the clock.
        #expect(grouped("lakers", later: [replay, game]).timetable.map(\.title) == ["Pistons vs Lakers", "Lakers at Grizzlies"])
        // a college plays two sports in a day.
        let day = [show("1", "QCN", "College Basketball: SMU at Iowa State ᴸᶦᵛᵉ", 10, 12), show("2", "OLA", "College Football: SMU vs. Tulsa ᴸᶦᵛᵉ", 11, 15)]
        #expect(grouped("smu", channels: [channel("3", "SMU Network")], later: day).best(3, now: now).map(\.channel.id) == ["1", "2", "3"])
    }

    @Test func aTeamsWholeNameLeavesOutLongerWords() {
        let game = show("9", "US: ZUM", "NBA: Heat at Nets ᴸᶦᵛᵉ", 21, 24)
        let others = [channel("1", "24/7 HEATHERTON", isNamesake: true), channel("2", "In the Heat of the Harbour")]
        #expect(grouped("heat", channels: others, later: [game]).best(3, now: now).map(\.channel.id) == ["9", "2", "1"])
        // the viewer is not done: "heath" is no team.
        #expect(grouped("heath", channels: others).best(3, now: now).map(\.channel.id) == ["1", "2"])
        // three radio channels are called that too.
        let radio = (1...3).map { channel("\($0)", "JAZZ DU PORT \($0)", isNamesake: true) }
        #expect(grouped("jazz", channels: radio, airing: [show("4", "US: VORN", "NBA: Nets at Jazz")]).best(3, now: now).map(\.channel.id) == ["4", "1", "2"])
    }

    @Test func aSearchIsATeam() throws {
        func isTeam(_ term: String) throws -> Bool { try #require(LiveQuery(term)).isTeam() }
        for term in ["heat", "Red Wings", "miami utah", "golden state", "man utd", "SMU", "76ers", "iowa state duke"] { #expect(try isTeam(term), "\(term)") }
        for term in ["new", "state", "red", "thunderc", "news", "real", "lakers tonight"] { #expect(try !isTeam(term), "\(term)") }
    }

    @Test func aNameInTheMiddleOfAWordWaits() {
        let found = grouped("hawks", channels: [channel("1", "NFL 07: Seahawks at Browns")], later: [show("2", "US: ZUM", "NBA: Bucks at Hawks", 20, 23)])
        #expect(found.best(3, now: now).map(\.title) == ["Bucks at Hawks", "Seahawks at Browns"])
        let jackets = grouped("blue jackets", airing: [show("1", "US: VORN", "Georgia Tech Yellow Jackets v DePaul Blue Demons (2027-01-15 19:30:00)")], later: [show("2", "US: ZUM", "NHL: Sabres at Blue Jackets", 20, 23)])
        #expect(jackets.best(3, now: now).map(\.title) == ["Sabres at Blue Jackets", "Georgia Tech vs DePaul"])
    }

    @Test func aFeedIsCalledWhatIsNotTheGame() {
        func name(_ name: String) -> String { LiveChannel(id: "1", name: name).feedName }
        #expect(name("NHL 11: 10pm Red Wings @ Kings") == "NHL 11")
        #expect(name("USA | NBA 04: Milwaukee Bucks at Chicago Bulls | Tue 29th Dec 8:30PM ET") == "USA | NBA 04")
        #expect(name("Next | Bulls vs. Bucks | all | 31-12-2026 | 00:36 (GMT) | 8K SPECIAL | ES: SOCCER PPV 3") == "ES: SOCCER PPV 3")
        #expect(name("(NBA 08) | Kings vs Spurs (Kings In_Arena) (2026-12-30 20:30:00)") == "(NBA 08)")
        #expect(name("CA (MAPLE+ 036) | NCAA Men`s Basketball: Utah State vs Vanderbilt (2027-01-02 12:00:00)") == "CA (MAPLE+ 036)")
        #expect(name("(UK) (Oval 061) | NCAA Football | Harvest Bowl: Vanderbilt vs. Tulane (2027-01-01 00:30:00)") == "(UK) (Oval 061)")
        #expect(name("US | VORN+ 08 | Lakers vs Pistons") == "US | VORN+ 08")
        #expect(name("MAPLE+ 10 :") == "MAPLE+ 10")
        #expect(name("US: VORN") == LiveChannel(id: "1", name: "US: VORN").name)
        #expect(name("Bulls vs Bucks") == "Bulls vs Bucks")
    }

    @Test func aFavoriteLeads() {
        var own = show("3", "UK: Oval Sports", "NBA: Pistons at Lakers")
        own.channel.isFavorite = true
        #expect(grouped("lakers", airing: [show("1", "US: ZUM FHD", "NBA: Pistons at Lakers"), own]).airing[0].channels.map(\.id) == ["3", "1"])
    }

    @Test func aFeedForAGameGoesWithIt() {
        let found = grouped("lakers", channels: [
            channel("1", "NBA 13: 10pm Pistons @ Lakers"), channel("2", "US (VORN+ 017) | Pistons vs. Lakers (2027-01-15 01:00:00)"),
            channel("3", "US (VORN+ 018) | Pistons vs. Lakers (2027-01-18 22:00:00)"), channel("4", "NBA 07: 7pm Suns @ Lakers"), channel("5", "NBA 08: 7pm Lakers vs Suns"),
            channel("6", "NordNet - Lakers", on: "NBA: Pistons at Lakers"), channel("7", "NBA: LA LAKERS", on: "No Game Today"),
        ], airing: [show("8", "US: ZUM", "NBA: Pistons at Lakers")])
        // a feed that has no program is after the ones that have.
        #expect(found.airing.map { $0.channels.map(\.id) } == [["8", "6", "1", "2"]])
        #expect(found.channels.map(\.title) == ["Pistons vs Lakers", "Suns at Lakers", nil])
        #expect(found.channels[0].channel.game?.day != nil && found.channels[0].channel.game?.clock == nil)
        #expect(found.channels[1].channels.map(\.id) == ["4", "5"])
        #expect(found.channels[1].channel.game?.clock == "7pm")
        // every row can be in one list.
        #expect(Set((found.channels + found.airing).map(\.id)).count == 4)
    }

    @Test func aNoteAboutALaterGameIsNotOnNow() {
        #expect(LiveEventName.notice("Next Game: Pistons @ Lakers on 2027-01-15 at 10:00PM EST") == "Pistons @ Lakers on 2027-01-15 at 10:00PM EST")
        #expect(LiveEventName.notice("Next EVENT: Serie A - Udinese vs. Parma")?.hasPrefix("Serie A") == true)
        #expect(LiveEventName.notice("Upcoming - MLB Infield Report") != nil)
        #expect(["Next of Kin", "Upcoming Superstars", "NBA: Pistons at Lakers", "Up"].allSatisfy { LiveEventName.notice($0) == nil })

        func note(_ id: String, _ channel: String, _ name: String) -> LiveSearchHit {
            var hit = show(id, channel, name)
            hit = LiveSearchHit(channel: hit.channel, program: hit.program, matchup: LiveEventName.notice(name).flatMap { matchup($0, isFeed: true) })
            return hit
        }
        let tonight = show("1", "US: ZUM", "NBA: Pistons at Lakers", 18, 21)
        let notes = [
            note("2", "NBA 01", "Next Game: Detroit Pistons @ Los Angeles Lakers on 2027-01-15 at 10:00PM EST"),
            note("3", "NBA 02", "Upcoming (Los Angeles Lakers v Detroit Pistons (2027-01-15 22:00:00) | 2027-01-15 10:00:00 PM)"),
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
        let named = grouped("lakers tv", channels: [channel("1", "Lakers TV", on: "Next Game: Pistons @ Lakers on 2027-01-15 at 10:00PM EST", isNamesake: true)])
        #expect(named.channels.map(\.title) == [nil, "Pistons at Lakers"] && named.channels[0].isIdle)
    }

    @Test func theTextThatKnowsTheTeamsNamesTheGame() {
        let found = grouped("lakers", channels: [channel("1", "PPV 7: Detroit vs Lakers (2027-01-15 22:00:00)"), channel("2", "NBA 13: Pistons @ Lakers (2027-01-15 22:00:00)")])
        #expect(found.channels.count == 1)
        #expect(found.channels[0].channel.game?.sides.map { $0.team?.code } == ["DET", "LAL"])
    }

    @Test func aFeedsClockIsOfAnyCountry() {
        let dates = LiveEventName(now: now)
        // the game starts at 02:00 utc on the 16th, which is the evening of the 15th in america.
        let start = now.addingTimeInterval(18 * 3600)
        #expect(dates.isNear("VORN+ 017 | Pistons vs. Lakers (2027-01-15 21:00:00)", to: start))
        #expect(dates.isNear("VORN+ 017 | Pistons vs. Lakers (2027-01-16 03:00:00)", to: start))
        #expect(dates.isNear("Pistons v Lakers | Fri 15th Jan 9:00PM", to: start) && dates.isNear("NBA 13: 10pm Pistons @ Lakers", to: start))
        #expect(!dates.isNear("VORN+ 017 | Pistons vs. Lakers (2027-01-16 21:00:00)", to: start))
        #expect(!dates.isNear("VORN+ 017 | Pistons vs. Lakers (2027-01-14 21:00:00)", to: start))
    }

    @Test func aChannelThatFitsShowsItsGame() {
        // the viewer looks for the team, so the game is the answer.
        let team = grouped("lakers", channels: [channel("1", "NordNet - Lakers", on: "NBA: Pistons at Lakers")])
        #expect(team.airing.map(\.title) == ["Pistons at Lakers"] && team.channels.isEmpty)
        // and here for the channel.
        let named = grouped("zum", channels: [channel("1", "US: ZUM", on: "NBA: Pistons at Lakers", isNamesake: true)])
        #expect(named.channels.map(\.title) == [nil] && named.airing.isEmpty)
        // the channel is about another game now.
        #expect(grouped("lakers", channels: [channel("1", "NordNet - Lakers", on: "NBA: Suns at Clippers")]).channels.map(\.channel.id) == ["1"])
    }

    @Test func eachTimeIsARowOfItsOwn() {
        let found = grouped("lakers", airing: [show("1", "ZUM", "NBA: Pistons at Lakers")], later: [
            show("2", "VORN", "NBA: Pistons at Lakers", 1, 3), show("3", "OKO", "NBA: Pistons at Lakers", 1, 3), show("4", "OKO", "NBA: Pistons at Lakers", 9, 11),
        ])
        #expect(found.airing.map(\.channels.count) == [1])
        #expect(found.later.map { $0.channels.map(\.id) } == [["2", "3"], ["4"]])
        #expect(Set((found.airing + found.later).map(\.id)).count == 3)
    }

    @Test func aGameFromADescriptionIsNoMention() {
        let found = grouped("lakers", airing: [
            show("1", "ZUM", "A Film", isMention: true), show("2", "VORN", "NBA Basketball", isMention: true, about: "Detroit Pistons at Los Angeles Lakers. From the Harbour Arena."),
        ])
        #expect(found.airing.map(\.title) == ["Pistons vs Lakers", "A Film"])
        #expect(found.airing.map(\.isMention) == [false, true] && found.isOnNow)
    }

    @Test func aGameIsWhatIsOnInItsMiddle() throws {
        let game = try #require(grouped("lakers", airing: [show("1", "ZUM", "NBA: Pistons at Lakers", -1, 2)]).airing[0].channel.game)
        #expect(game.isShown(by: program("NBA Basketball", -0.5, 1.5, on: "2")))
        #expect(!game.isShown(by: program("Postgame", 2, 3, on: "1")) && !game.isShown(by: program("Pregame", -2, -0.5, on: "2")))
        // a channel that gives the game less time, and one that cuts it into parts.
        #expect(game.isShown(by: program("NBA Basketball: Lakers vs Pistons", -1, 0.4, on: "2")) && game.isShown(by: program("NBA: Pistons at Lakers", 1, 2, on: "3")))
        #expect(!game.isShown(by: program("Next Game: Pistons @ Lakers", -2, 0, on: "2")) && !game.isShown(by: program("NBA: Suns at Clippers", 1, 2, on: "2")))
        // a feed is for its game only.
        let feed = try #require(grouped("lakers", channels: [channel("1", "NBA 13: 10pm Pistons @ Lakers")]).channels[0].channel.game)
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

    @Test func playerTintsFollowTheTile() throws {
        let game = try tile("Everton", "Leeds", sport: .soccer)
        let colors = game.playerTints
        #expect(colors.count == 4)
        let original = [game.leading.ground, game.leading.trim, game.trailing.trim, game.trailing.ground]
        for (source, tint) in zip(original, colors) {
            #expect(LogoColor.turn(LogoColor(source).hue, LogoColor(tint).hue) < 6)
            #expect(LogoColor.whiteContrast(tint) > 12)
        }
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
        let known = try #require(LiveMatchup("Premier League: Spurs v Sunderland", year: 2027)), half = try #require(LiveMatchup("Copa del Rey: Real Árbol v Real Madrid", year: 2027))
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
