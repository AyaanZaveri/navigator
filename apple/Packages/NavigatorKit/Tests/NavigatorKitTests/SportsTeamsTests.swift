import Foundation
@testable import NavigatorKit
import Testing

struct SportsTeamsTests {
    @Test func bigBashNamesAndCodesUseTheSameClubArt() throws {
        let teams = SportsTeams.shared
        let clubs = [
            ("ADS", "Adelaide Strikers"), ("BRH", "Brisbane Heat"), ("HBH", "Hobart Hurricanes"),
            ("MLR", "Melbourne Renegades"), ("MLS", "Melbourne Stars"), ("PRS", "Perth Scorchers"),
            ("SYS", "Sydney Sixers"), ("SYT", "Sydney Thunder"),
        ]
        var crests = Set<String>()
        for (code, name) in clubs {
            let club = try #require(teams.team(name, sport: .cricket))
            #expect(club.id == "BBL \(code)")
            #expect(teams.team(code, sport: .cricket) == club)
            #expect(teams.team(club.short, sport: .cricket, isWomen: true) == club)
            #expect(club.colors.count == 2)
            let crest = try #require(club.icon)
            #expect(crest.scheme == "https")
            crests.insert(crest.absoluteString)
        }
        #expect(crests.count == clubs.count)
    }

    @Test func guideNamesChooseBothClubsInTheRightCompetition() throws {
        for (text, first, second) in [
            ("PWHL: Boston Fleet vs Ottawa Charge", "PWHL BOSF", "PWHL OTTC"),
            ("Vancouver Goldeneyes vs New York Sirens", "PWHL VANG", "PWHL NYS"),
            ("AHL: Chicago Wolves vs Iowa Wild", "AHL CHW", "AHL IAW"),
            ("Leicester Riders vs Liverpool", "SLB LEI", "SLB LIV"),
            ("Sheffield Sharks vs London Lions", "SLB SHE", "SLB LON"),
            ("Korfez vs Bandirma", "TBL KRF", "TBL BND"),
            ("BBL: Heat vs Hurricanes", "BBL BRH", "BBL HBH"),
            ("Cricket: Brisbane Heat vs Hobart Hurricanes", "BBL BRH", "BBL HBH"),
            ("WBBL: BRH vs HBH", "BBL BRH", "BBL HBH"),
            ("Heat vs Thunder", "NBA MIA", "NBA OKC"),
            ("Hurricanes vs Stars", "NHL CAR", "NHL DAL"),
            ("Newcastle vs Wellington", "AUS NEW", "AUS WEL"),
            ("Wellington Phoenix vs Newcastle Jets", "AUS WEL", "AUS NEW"),
            ("Newcastle vs Arsenal", "EPL NEW", "EPL ARS"),
            ("Wanderers vs Macarthur FC", "AUS WSW", "AUS MAC"),
            ("Mighty Blackpool FC vs Diamond Stars FC", "SLE MBP", "SLE DIA"),
            ("Wellington Blaze vs Otago Sparks", "NZW WBL", "NZW OTS"),
            ("Wellington Firebirds vs Otago Volts", "NZC WEL", "NZC OTA"),
            ("Canterbury Kings vs Auckland Aces", "NZC CAN", "NZC AUC"),
            ("Central Hinds vs Canterbury Magicians", "NZW CDH", "NZW CMG"),
            ("Gloucester vs Bristol Bears", "PREMR GLO", "PREMR BRI"),
            ("Saracens vs Bath", "PREMR SAR", "PREMR BAT"),
            ("Leicester Tigers vs Exeter Chiefs", "PREMR LEI", "PREMR EXE"),
            ("SSC Palmberg Schwerin vs VfB Suhl LOTTO Thüringen", "VBL SSC", "VBL SUH"),
            ("Schweriner SC vs VfB Suhl Lotto Thueringen", "VBL SSC", "VBL SUH"),
            ("ASC Gendrim vs ASC SNIM", "MTN GEN", "MTN SNIM"),
            ("Nouakchott Académie vs AS Douanes", "MTN NAF", "MTN DOU"),
            ("Nouakchott Academy vs AS Douanes Nouakchott", "MTN NAF", "MTN DOU"),
        ] {
            let game = try #require(LiveMatchup(text, isFeed: true, year: 2027), "\(text)")
            let left = try #require(game.first.team, "\(text)")
            let right = try #require(game.second.team, "\(text)")
            #expect([left.id, right.id] == [first, second], "\(text)")
            let tile = try #require(MatchupTile(left, right))
            #expect(tile.leading.icon != nil && tile.trailing.icon != nil)
            #expect(tile.leading.icon != tile.trailing.icon)
        }
    }
}
