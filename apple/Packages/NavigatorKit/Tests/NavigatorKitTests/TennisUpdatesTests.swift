import CryptoKit
import Foundation
@testable import NavigatorKit
import Testing

struct TennisUpdatesTests {
    private func game(_ title: String) throws -> LiveGame {
        LiveGame(try #require(LiveMatchup(title, year: 2027)), channels: [])
    }

    @Test func singlesKeepPlayerNamesAndUseSportCountries() throws {
        for (text, first, second) in [
            ("ATP Tennis: J. Sinner vs C. Alcaraz", "ITA", "ESP"),
            ("WTA Tennis: Bencic vs Gauff", "SUI", "USA"),
            ("Tennis: Maja Chwalińska vs Iga Świątek", "POL", "POL"),
            ("ATP Tennis: Sinner vs Musetti", "ITA", "ITA"),
            ("United Cup: Croatia vs Italy", "CRO", "ITA"),
        ] {
            let match = try game(text)
            let tile = try #require(MatchupTile(match), "\(text) → \(match.title)")
            #expect(tile.leading.isFlag && tile.trailing.isFlag)
            #expect(tile.leading.code == first)
            #expect(tile.trailing.code == second)
            if !text.hasPrefix("United Cup") {
                #expect(match.sides.allSatisfy { $0.team == nil })
                #expect(match.title == String(text.split(separator: ":")[1].dropFirst()))
            }
        }
    }

    @Test func noFlagsForAmbiguousUnknownDoublesOrOtherSports() throws {
        for text in ["United Cup: Bencic vs Gauff", "Tennis: Norwood vs Sinner"] {
            var channel = LiveChannel(id: "1", name: "VORN")
            channel.game = try game(text)
            #expect(channel.game.flatMap { MatchupTile($0) } == nil)
            #expect(LiveSearchHit(channel: channel).sportIcon == .tennisRacket)
        }
        for text in ["ATP doubles: Sinner vs Alcaraz",
                     "Boxing: Sinner vs Alcaraz", "Tennis: Musetti / Sinner vs Alcaraz / Djokovic"] {
            if let matchup = LiveMatchup(text, year: 2027) {
                #expect(MatchupTile(LiveGame(matchup, channels: [])) == nil, "\(text)")
            }
        }
    }

    private func bundledText() throws -> String {
        let url = try #require(SportsTeams.bundle.url(forResource: "TennisPlayers", withExtension: "tsv"))
        return try String(contentsOf: url, encoding: .utf8)
    }

    @Test func everyBundledCountryHasArt() throws {
        let rows = try bundledText().split(separator: "\n").dropFirst()
        #expect(TennisUpdates.bundled?.count == rows.count)
        for code in Set(rows.map { String($0.split(separator: "\t")[2]) }) {
            let country = try #require(SportsTeams.shared.country(code: code), "\(code)")
            #expect(country.icon != nil && country.colors.count >= 2)
        }
    }

    private actor Feed {
        var checks = 0
        var downloads = 0
        let short = "# navigator-tennis-v1\nQ1\tATP\tITA\tJannik Sinner\n"

        static func marker(_ text: String) -> Data {
            Data((SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined() + "\n").utf8)
        }

        func check(_ text: String) throws -> Data {
            checks += 1
            switch checks {
            case 1, 2: return Self.marker(text)
            case 3: return Self.marker(short)
            case 4: return Self.marker(text.replacingOccurrences(of: "CAN\tEvan", with: "ESP\tEvan"))
            default: throw URLError(.notConnectedToInternet)
            }
        }

        func fetch(_ text: String) -> Data {
            downloads += 1
            if downloads == 1 { return Data(text.utf8) }
            if downloads == 2 { return Data(short.utf8) }
            return Data(text.replacingOccurrences(of: "CAN\tEvan", with: "ITA\tEvan").utf8)
        }
    }

    @MainActor @Test func dailyCheckSkipsUnchangedBundledRosterAndRejectsBadMarkers() async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let feed = Feed(), now = Date(timeIntervalSince1970: 1_800_000_000)
        let text = try bundledText(), same = Feed.marker(text)
        let markers = [same, same + Data([10]), Data(same.prefix(64)), Data((String(repeating: "X", count: 64) + "\n").utf8)]
        for (day, marker) in markers.enumerated() {
            let updates = TennisUpdates(folder: folder, checksum: {
                _ = try await feed.check(text)
                return marker
            }) { await feed.fetch(text) }
            let at = now.addingTimeInterval(Double(day * 86400))
            await updates.prepare(online: true, now: at) { _ in }
            await updates.prepare(online: true, now: at.addingTimeInterval(86399)) { _ in }
            #expect(await feed.checks == day + 1)
            #expect(await feed.downloads == 0)
        }
    }

    @MainActor @Test func refreshKeepsLastGoodRosterAndUpdatesTheSameGame() async throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let match = try game("ATP Tennis: Norwood vs Sinner")
        let text = try bundledText() + "Q999998765\tATP\tCAN\tEvan Norwood\n"
        let feed = Feed(), now = Date(timeIntervalSince1970: 1_800_000_000)
        func store() -> TennisUpdates {
            TennisUpdates(folder: folder, checksum: { try await feed.check(text) }) { await feed.fetch(text) }
        }
        let updates = store()
        var latest: TennisRoster?
        await updates.prepare(online: false, now: now) { latest = $0 }
        #expect(latest?.country(for: "Sinner") == "ITA")
        #expect(MatchupTile(match, players: latest) == nil)
        #expect(await feed.checks == 0)
        await updates.prepare(online: true, now: now) { latest = $0 }
        #expect(MatchupTile(match, players: latest)?.leading.code == "CAN")
        for hours in [1, 24, 48, 72, 96, 120] {
            latest = nil
            await store().prepare(online: hours != 120, now: now.addingTimeInterval(Double(hours * 3600))) { latest = $0 }
            #expect(MatchupTile(match, players: latest)?.leading.code == "CAN")
            #expect(await feed.checks == min(hours / 24 + 1, 5))
            #expect(await feed.downloads == min(max(hours / 24, 1), 3))
        }
    }
}
