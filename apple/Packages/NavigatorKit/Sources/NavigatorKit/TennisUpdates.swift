import CryptoKit
import Foundation
import Observation

// parity: search.tennis-flags
/// The views observe this snapshot only when the match needs player lookup.
@MainActor @Observable
public final class TennisArtwork {
    public static let shared = TennisArtwork()
    private var players: TennisRoster?

    public func tile(_ game: LiveGame) -> MatchupTile? {
        MatchupTile(game, players: players)
    }

    func prepare() {
        let network = NetworkConditions.shared
        let online = network.isConnected && !network.isExpensive && !network.isConstrained
        Task(priority: .utility) {
            await TennisUpdates.shared.prepare(online: online) { self.players = $0 }
        }
    }
}

/// One public roster per device. No server, account, guide or query enters the request.
actor TennisUpdates {
    static let shared = TennisUpdates(folder: URL.applicationSupportDirectory.appending(path: "Navigator/Tennis"),
                                      athleteSource: { try await download($0, limit: $1, base: TennisPortrait.base + "/Athletes") },
                                      portraitSource: { try await download($0, limit: $1, base: TennisPortrait.base + "/index") })
    private struct Snapshot: Sendable {
        let players: TennisRoster
        let digest: String
    }

    static var bundled: TennisRoster? {
        var result = initial?.players
        result?.athletes = individual?.players.directory
        return result
    }
    private static let individual = SportsTeams.bundle.url(forResource: "Athletes", withExtension: "tsv")
        .flatMap { try? Data(contentsOf: $0) }.flatMap { read($0, replacing: nil, individual: true) }
    private static let initial = SportsTeams.bundle.url(forResource: "TennisPlayers", withExtension: "tsv")
        .flatMap { try? Data(contentsOf: $0) }.flatMap { read($0, replacing: nil) }

    private let athleteSource: (@Sendable (String, Int) async throws -> Data)?
    private let athleteFile: URL
    private var athletes: Snapshot?
    private let index: URL
    private let portraitSource: (@Sendable (String, Int) async throws -> Data)?
    private var portraitDigest: String?
    private var portraits: [String: TennisPortrait] = [:]
    private let file: URL
    private let checked: URL
    private let checksum: @Sendable () async throws -> Data
    private let fetch: @Sendable () async throws -> Data
    private var roster: Snapshot?
    private var lastCheck: Date?
    private var busy = false

    init(folder: URL,
         athleteSource: (@Sendable (String, Int) async throws -> Data)? = nil,
         portraitSource: (@Sendable (String, Int) async throws -> Data)? = nil,
         checksum: @escaping @Sendable () async throws -> Data = { try await TennisUpdates.download("sha256", limit: 65) },
         fetch: @escaping @Sendable () async throws -> Data = { try await TennisUpdates.download("tsv", limit: TennisRoster.maxBytes) }) {
        self.athleteSource = athleteSource
        athleteFile = folder.appending(path: "athletes-v1.tsv")
        self.portraitSource = portraitSource
        index = folder.appending(path: "portraits-v1.tsv")
        self.checksum = checksum
        file = folder.appending(path: "players-v1.tsv")
        checked = folder.appending(path: "artwork-checked-v1")
        self.fetch = fetch
    }

    /// Show the local data first. Failed or incomplete downloads leave the last good file alone.
    func prepare(online: Bool, now: Date = .now, show: @MainActor @Sendable (TennisRoster) -> Void) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        if roster == nil {
            let savedAthletes = try? Data(contentsOf: athleteFile, options: .mappedIfSafe)
            athletes = savedAthletes.flatMap { Self.read($0, replacing: Self.individual?.players, individual: true) } ?? Self.individual
            let saved = try? Data(contentsOf: file, options: .mappedIfSafe)
            roster = saved.flatMap { Self.read($0, replacing: Self.initial?.players) } ?? Self.initial
            if let data = try? Data(contentsOf: index, options: .mappedIfSafe), let valid = TennisPortrait.index(data) {
                portraits = valid
                portraitDigest = Self.hash(data)
            }
            if let players = snapshot { await show(players) }
            if let time = try? String(contentsOf: checked, encoding: .utf8), let seconds = TimeInterval(time) {
                lastCheck = Date(timeIntervalSince1970: seconds)
            }
        }
        guard online else { return }
        if let lastCheck, (0..<86400).contains(now.timeIntervalSince(lastCheck)) { return }
        lastCheck = now
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try String(now.timeIntervalSince1970).write(to: checked, atomically: true, encoding: .utf8)
        } catch { return }
        // The roster and the optional photo index can change or fail independently.
        if let next = try? await updatedRoster() {
            roster = next
            if let players = snapshot { await show(players) }
        }
        if let athleteSource, !Task.isCancelled,
           let marker = try? await athleteSource("sha256", 65),
           let expected = Self.digest(marker), expected != athletes?.digest,
           let data = try? await athleteSource("tsv", TennisRoster.maxBytes), !Task.isCancelled,
           let next = Self.read(data, replacing: athletes?.players, expected: expected, individual: true),
           (try? data.write(to: athleteFile, options: .atomic)) != nil {
            athletes = next
            if let players = snapshot { await show(players) }
        }
        guard let portraitSource, !Task.isCancelled,
              let marker = try? await portraitSource("sha256", 65),
              let expected = Self.digest(marker), expected != portraitDigest,
              let data = try? await portraitSource("tsv", TennisPortrait.maxBytes), !Task.isCancelled,
              Self.hash(data) == expected, let valid = TennisPortrait.index(data),
              (try? data.write(to: index, options: .atomic)) != nil else { return }
        portraits = valid
        portraitDigest = expected
        if let players = snapshot { await show(players) }
    }

    private var snapshot: TennisRoster? {
        var result = roster?.players
        result?.athletes = athletes?.players.directory
        result?.portraits = portraits
        return result
    }

    private func updatedRoster() async throws -> Snapshot? {
        let marker = try await checksum()
        guard let digest = Self.digest(marker), digest != roster?.digest else { return nil }
        let data = try await fetch()
        guard !Task.isCancelled, let next = Self.read(data, replacing: roster?.players, expected: digest) else { return nil }
        try data.write(to: file, options: .atomic)
        return next
    }

    private static func digest(_ marker: Data) -> String? {
        guard marker.count == 65, marker.last == 10, let value = String(data: marker.dropLast(), encoding: .ascii),
              value.wholeMatch(of: /[0-9a-f]{64}/) != nil else { return nil }
        return value
    }

    private static func hash(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    private static func read(_ data: Data, replacing previous: TennisRoster?, expected: String? = nil, individual: Bool = false) -> Snapshot? {
        guard data.count <= TennisRoster.maxBytes, data.last == 10 else { return nil }
        let digest = hash(data)
        guard expected == nil || expected == digest, let text = String(data: data, encoding: .utf8),
              let next = TennisRoster(text, individual: individual), next.count * 10 >= (previous?.count ?? 0) * 9 else { return nil }
        return Snapshot(players: next, digest: digest)
    }

    private static func download(_ suffix: String, limit: Int,
                                 base: String = "https://raw.githubusercontent.com/AyaanZaveri/navigator/tennis-roster/TennisPlayers") async throws -> Data {
        let url = URL(string: "\(base).\(suffix)")!
        let setup = URLSessionConfiguration.ephemeral
        setup.allowsExpensiveNetworkAccess = false
        setup.allowsConstrainedNetworkAccess = false
        setup.httpShouldSetCookies = false
        let session = URLSession(configuration: setup)
        defer { session.invalidateAndCancel() }
        let (bytes, response) = try await session.bytes(for: URLRequest(url: url, timeoutInterval: 15))
        guard (response as? HTTPURLResponse)?.statusCode == 200, response.url == url,
              response.expectedContentLength <= limit else { throw URLError(.badServerResponse) }
        var data = Data()
        for try await byte in bytes {
            guard data.count < limit else { throw URLError(.dataLengthExceedsMaximum) }
            data.append(byte)
        }
        return data
    }
}
