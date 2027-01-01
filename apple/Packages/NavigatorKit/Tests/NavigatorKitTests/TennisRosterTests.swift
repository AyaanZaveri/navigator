@testable import NavigatorKit
import Testing

struct TennisRosterTests {
    private let header = "# navigator-tennis-v1\n"

    @Test func namesFoldAccentsAndMatchInitialsInEitherOrder() throws {
        let roster = try #require(TennisRoster(header + """
        Q1\tATP\tITA\tJannik Sinner
        Q2\tATP\tESP\tCarlos Alcaraz\tCarlos Alcaraz Garfia
        Q3\tWTA\tPOL\tIga Świątek\tIga Swiatek
        Q4\tATP\tCAN\tFélix Auger-Aliassime
        Q5\tWTA\tCHN\tZheng Qinwen
        Q6\tATP\tAUS\tChris O’Connell
        """))
        #expect(roster.count == 6)
        for player in ["Sinner", "J.Sinner", "J Sinner", "Sinner J.", "SINNER, Jannik"] {
            #expect(roster.country(for: player) == "ITA")
        }
        #expect(roster.country(for: "Carlos Alcaraz Garfia") == "ESP")
        #expect(roster.country(for: "I. Swiatek") == "POL")
        #expect(roster.country(for: "S\u{301}wia\u{328}tek") == "POL")
        #expect(roster.country(for: "Auger-Aliassime F.") == "CAN")
        #expect(roster.country(for: "C. O'Connell") == "AUS")
        #expect(roster.country(for: "Qinwen Zheng") == "CHN")
        #expect(roster.country(for: "Qinwen") == nil)
        #expect(roster.country(for: "A. Sinner") == nil)
        #expect(roster.country(for: "Alacaraz") == nil)
    }

    @Test func ambiguousSurnamesNeedAnExplicitTourOrMoreLetters() throws {
        let roster = try #require(TennisRoster(header + """
        Q1\tWTA\tSUI\tBelinda Bencic
        Q2\tATP\tSUI\tBrian Bencic
        Q3\tWTA\tPOL\tMaja Chwalińska
        Q4\tATP\tITA\tAlex Reed
        Q5\tATP\tESP\tAdam Reed\tA. Reed
        Q6\tATP\tITA\tBoris Reed
        """))
        #expect(roster.country(for: "Bencic") == nil)
        #expect(roster.country(for: "B. Bencic") == nil)
        #expect(roster.countries("Chwalinska", "Bencic") == nil)
        let pair = try #require(roster.countries("Chwalinska", "Bencic", tour: "WTA"))
        #expect(pair.0 == "POL" && pair.1 == "SUI")
        #expect(roster.country(for: "Reed", tour: "ATP") == nil)
        #expect(roster.country(for: "A. Reed", tour: "ATP") == nil)
        #expect(roster.country(for: "B. Reed") == "ITA")
        #expect(roster.country(for: "B. Reed", tour: "WTA") == nil)
        #expect(roster.country(for: "B. Reed", tour: "unknown") == nil)
    }

    @Test func singlesNeedTwoDistinctPlayersOnOneTour() throws {
        let roster = try #require(TennisRoster(header + "Q1\tATP\tITA\tJannik Sinner\nQ2\tATP\tITA\tLorenzo Musetti\nQ3\tWTA\tPOL\tIga Świątek\n"))
        let pair = try #require(roster.countries("Sinner", "Musetti"))
        #expect(pair.0 == "ITA" && pair.1 == "ITA")
        for second in ["J. Sinner", "Swiatek", "Unknown", "L/Musetti", "L & Musetti", "L + Musetti"] {
            #expect(roster.countries("Sinner", second) == nil)
        }
    }

    @Test func malformedRowsRejectTheWholeRoster() {
        let valid = "Q1\tATP\tITA\tJannik Sinner"
        #expect(TennisRoster("# navigator-tennis-v2\n" + valid) == nil)
        #expect(TennisRoster(header) == nil)
        for bad in [
            valid, "Q0\tATP\tITA\tJane Doe", "Q02\tATP\tITA\tJane Doe", "Q2\tITF\tITA\tJane Doe", "Q2\tWTA\tIT\tJane Doe",
            "Q2\tWTA\tITA\tJane", "Q2\tWTA\tITA\tJane Doe\t", "Q2\tWTA\tITA\tJane Doe\tSecond Name|",
            "Q2\tWTA\tITA\thttps://invalid.example Jane", "Q2\tWTA\tITA\tJane Doe\tJane Doe\textra",
            "Q2\tWTA\tITA\tJane Doe\t" + String(repeating: "Other Name|", count: 8) + "Another Name",
            "Q2\tWTA\tITA\tJane " + String(repeating: "A", count: 120),
        ] {
            #expect(TennisRoster(header + valid + "\n" + bad) == nil)
        }
    }
}
