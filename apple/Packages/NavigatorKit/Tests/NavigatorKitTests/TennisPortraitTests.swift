import CryptoKit
import Foundation
@testable import NavigatorKit
import Testing

struct TennisPortraitTests {
    let header = "# navigator-portraits-v1\n"
    let first = String(repeating: "a", count: 64)
    let second = String(repeating: "b", count: 64)

    @Test func countryAndIndividualArtworkUsesTheRightSport() throws {
        var roster = try #require(TennisUpdates.bundled)
        func tile(_ text: String) throws -> MatchupTile? {
            let game = LiveGame(try #require(LiveMatchup(text, year: 2027)), channels: [])
            return MatchupTile(game, players: roster)
        }
        let cup = try #require(try tile("United Cup: France vs Great Britain"))
        #expect([cup.leading.code, cup.trailing.code] == ["FRA", "GBR"])
        for country in ["Czechia", "Czech Republic"] {
            let tie = try #require(try tile("United Cup: \(country) vs Greece"))
            #expect([tie.leading.code, tie.trailing.code] == ["CZE", "GRE"])
        }
        #expect(SportsTeams.shared.pair("Czechia", "Greece", sport: nil) == nil)
        #expect(roster.pair("Conor McGregor", "Khabib Nurmagomedov", tour: "MMA")?.0.id == "Q5162259")
        let sample = "# navigator-athletes-v1\nQ1\tMMA\tIRL\tEvan Norwood\nQ2\tMMA\tRUS\tCam Truro\nQ3\tBOXING\t---\tEvan Dale\nQ4\tBOXING\tGBR\tAlex Green\n"
        roster.athletes = try #require(TennisRoster(sample, individual: true)).directory
        let ufc = "UFC: Norwood vs Truro"
        let boxing = "Boxing: Evan Dale vs Alex Green"
        #expect(try tile(ufc)?.leading.code == "IRE")
        #expect(try tile(boxing) == nil)
        let index = header + "Q1\t\(first)\t0\nQ2\t\(second)\t0\nQ3\t\(first)\t0\nQ4\t\(second)\t0\n"
        roster.portraits = try #require(TennisPortrait.index(Data(index.utf8)))
        #expect(try tile("VORN+ | UFC: Norwood vs Truro")?.leading.portrait != nil)
        #expect(try tile("Boxing: Evan Dale - Alex Green")?.trailing.portrait != nil)
        let bout = try #require(try tile(ufc))
        #expect(bout.leading.portrait != nil && bout.trailing.portrait != nil)
        let fight = try #require(try tile(boxing))
        #expect(fight.leading.icon == nil && fight.leading.portrait != nil)
        #expect(fight.trailing.isFlag && fight.trailing.code == "GBR")
        #expect(try tile("Tennis: Evan Dale vs Alex Green") == nil)
        #expect(try tile("Boxing: Norwood vs Truro") == nil)
    }

    @Test func fightCardUsesOnlyTheDisplayedBout() throws {
        var roster = try #require(TennisUpdates.bundled)
        let sample = "# navigator-athletes-v1\nQ1\tBOXING\tUSA\tEvan Dale\nQ2\tBOXING\tARG\tAlex Green\n"
        roster.athletes = try #require(TennisRoster(sample, individual: true)).directory
        let index = header + "Q1\t\(first)\t0\nQ2\t\(second)\t0\n"
        roster.portraits = try #require(TennisPortrait.index(Data(index.utf8)))
        let card = "Evan Dale vs. Alex Green, Cam Truro vs. Marco Dell and Ben Hart vs. Carl Vale."
        let game = try #require(LiveMatchup("Boxing", about: card, year: 2027))
        #expect(game.title == "Evan Dale vs Alex Green")
        let tile = try #require(MatchupTile(LiveGame(game, channels: []), players: roster))
        #expect(tile.leading.portrait == roster.portraits["Q1"])
        #expect(tile.trailing.portrait == roster.portraits["Q2"])
        #expect(LiveMatchup("UFC: \(card)", year: 2027)?.athleteSport == "MMA")
        for text in ["Evan Dale vs Alex Green vs Cam Truro", "Evan Dale and Cam Truro vs Alex Green, Ben Hart vs Carl Vale",
                     "Evan Dale vs Alex Green, UFC: Ben Hart vs Carl Vale", "Evan Dale vs Alex Green, tag team"] {
            #expect(LiveMatchup("Boxing: \(text)", year: 2027)?.athleteSport == nil)
        }
    }

    @Test func sportAliasesAndSharedSurnamesStaySeparate() throws {
        var roster = try #require(TennisUpdates.bundled)
        let text = "# navigator-athletes-v1\nQ1\tMMA\t---\tCam Green\nQ2\tMMA\tUSA\tAlan Reed\nQ3\tMMA\tUSA\tAlex Reed\nQ1\tBOXING\t---\tCam Green\nQ4\tBOXING\tGBR\tAmy Reed\n"
        roster.athletes = try #require(TennisRoster(text, individual: true)).directory
        #expect(roster.pair("Green", "Reed", tour: "MMA") == nil)
        #expect(roster.pair("Green", "Alan Reed", tour: "MMA")?.1.id == "Q2")
        #expect(roster.pair("Green", "Reed", tour: "BOXING")?.1.id == "Q4")
        #expect(TennisRoster(text + "Q1\tMMA\t---\tSam Green\n", individual: true) == nil)
    }

    @MainActor @Test func athleteRefreshIsIndependentAndPersistsOffline() async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let path = try #require(SportsTeams.bundle.url(forResource: "Athletes", withExtension: "tsv"))
        let bytes = try Data(contentsOf: path) + Data("Q999998765\tMMA\tCAN\tEvan Norwood\n".utf8)
        let hash = SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        for day in 0...2 {
            let updates = TennisUpdates(folder: folder, athleteSource: { suffix, _ in
                if day == 2 { Issue.record("offline request") }
                return suffix == "sha256" ? Data(((day == 0 ? hash : String(repeating: "f", count: 64)) + "\n").utf8) : bytes
            }, checksum: { throw URLError(.badServerResponse) })
            var matched = false
            await updates.prepare(online: day < 2, now: Date(timeIntervalSince1970: Double(day * 86400))) { players in
                matched = players.pair("Evan Norwood", "Conor McGregor", tour: "MMA")?.0.country == "CAN"
            }
            #expect(matched)
        }
    }

    @Test func onlyOutwardPortraitsMirror() throws {
        for angle in [-1.57, -0.201, -0.2, 0, 0.2, 0.201, 1.57] {
            let data = Data((header + "Q1\t\(first)\t\(angle)\n").utf8)
            let portrait = try #require(TennisPortrait.index(data)?["Q1"])
            #expect(portrait.mirrored(leading: true) == (angle < -0.2))
            #expect(portrait.mirrored(leading: false) == (angle > 0.2))
        }
    }

    @Test func malformedPhotosNeverSupplyURLs() {
        let line = "Q1\t\(first)\t0\n"
        for extra in [line, "Q2\t../other\t0\n", "Q3\t\(second)\tNaN\n", "Q4\t\(second)\t1.6\n", "Q5\t\(second)\t0"] {
            #expect(TennisPortrait.index(Data((header + line + extra).utf8)) == nil)
        }
    }

    @Test func flagsStayInOrderAndAlwaysFallBackTogether() throws {
        var roster = try #require(TennisUpdates.bundled)
        let match = LiveGame(try #require(LiveMatchup("ATP Tennis: Sinner vs Alcaraz", year: 2027)), channels: [])
        let flags = try #require(MatchupTile(match))
        let a = header + "Q54812588\t\(first)\t-0.4\n"
        for text in [a, a + "Q85518537\t\(first)\t0.3\n"] {
            roster.portraits = try #require(TennisPortrait.index(Data(text.utf8)))
            #expect(MatchupTile(match, players: roster) == flags)
        }
        roster.portraits = try #require(TennisPortrait.index(Data((a + "Q85518537\t\(second)\t0.3\n").utf8)))
        let both = try #require(MatchupTile(match, players: roster))
        #expect(both != flags)
        #expect(both.leading.portrait?.url.lastPathComponent == first + ".webp")
        #expect(both.trailing.portrait?.url.lastPathComponent == second + ".webp")
        #expect(both.leading.icon == flags.leading.icon && both.trailing.icon == flags.trailing.icon)
        #expect(both.leading.ground == flags.leading.ground && both.trailing.ground == flags.trailing.ground)
    }

    @MainActor @Test func photoIndexUpdatesIndependentlyAndSurvivesOffline() async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let data = Data((header + "Q54812588\t\(first)\t-0.4\n").utf8)
        let digest = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        var count = 0
        for day in 0...2 {
            let check = Data(((day == 1 ? second : digest) + "\n").utf8)
            let updates = TennisUpdates(folder: folder, portraitSource: { suffix, _ in
                if day == 2 { Issue.record("offline request") }
                return suffix == "sha256" ? check : data
            }, checksum: { throw URLError(.badServerResponse) })
            count = 0
            await updates.prepare(online: day < 2, now: Date(timeIntervalSince1970: Double(day * 86400))) { players in
                count = players.portraits.count
            }
            #expect(count == 1)
        }
    }
}
