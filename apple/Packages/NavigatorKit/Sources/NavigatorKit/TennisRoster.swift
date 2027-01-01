import Foundation

// parity: search.tennis-flags
/// Offline singles artwork. Each name belongs to a player, even when several players share a flag.
struct TennisRoster: Sendable {
    static let maxBytes = 4 * 1024 * 1024
    private static let maxPlayers = 30_000
    struct Player: Sendable {
        let id: String
        let country: String
    }

    // parity: search.athlete-portraits
    struct Directory: Sendable {
        let players: [Player]
        let names: [String: [String: Int]]
    }
    let directory: Directory
    var athletes: Directory?
    var portraits: [String: TennisPortrait] = [:]
    var count: Int { directory.players.count }

    /// Reject the entire update if any row is invalid. The previous roster stays usable.
    init?(_ text: String, individual: Bool = false) {
        guard text.utf8.count <= Self.maxBytes else { return nil }
        var lines = text.split(separator: "\n", maxSplits: Self.maxPlayers + 2, omittingEmptySubsequences: false)
        if lines.last?.isEmpty == true { lines.removeLast() }
        let header: Substring = individual ? "# navigator-athletes-v1" : "# navigator-tennis-v1"
        guard lines.first == header, (1...Self.maxPlayers).contains(lines.count - 1) else { return nil }

        var ids = Set<String>(), records: [Player] = [], names: [String: [String: Int]] = [:]
        for line in lines.dropFirst() {
            let fields = line.split(separator: "\t", maxSplits: 5, omittingEmptySubsequences: false)
            guard fields.count == 4 || fields.count == 5,
                  fields[0].wholeMatch(of: /Q[1-9][0-9]{0,11}/) != nil, ids.insert(individual ? "\(fields[0]):\(fields[1])" : String(fields[0])).inserted,
                  fields[2].wholeMatch(of: /[A-Z]{3}/) != nil || (individual && fields[2] == "---") else { return nil }
            let tennis = fields[1] == "ATP" || fields[1] == "WTA"
            guard tennis != individual, fields[1].wholeMatch(of: /[A-Z]{2,20}/) != nil else { return nil }
            let tour = String(fields[1]), country = String(fields[2]), player = records.count
            records.append(Player(id: String(fields[0]), country: country))
            func record(_ key: String) {
                // A collision stays ambiguous even if a later alias repeats one of the names.
                let previous = names[tour]?[key]
                names[tour, default: [:]][key] = previous == nil || previous == player ? player : -1
            }
            let aliases = fields.count == 5 ? fields[4].split(separator: "|", maxSplits: 8, omittingEmptySubsequences: false) : []
            guard aliases.count <= 8 else { return nil }
            for (index, name) in ([fields[3]] + aliases).enumerated() {
                guard let parts = Self.parts(String(name)), parts.count >= 2 else { return nil }
                let given = parts[0], family = parts.dropFirst().joined(separator: " ")
                record("\(given) \(family)")
                record("\(family) \(given)")
                // Aliases can be nicknames. Some tours list family names first without marking the order.
                guard index == 0, !["CHN", "KOR", "TPE", "HKG"].contains(country), family.count >= 2 else { continue }
                record(family)
                let initial = given.prefix(1)
                record("\(initial) \(family)")
                record("\(family) \(initial)")
            }
        }
        directory = Directory(players: records, names: names)
    }

    func country(for player: String, tour: String? = nil) -> String? {
        match(player, tour: tour, in: directory).map { directory.players[$0.player].country }
    }

    /// Both sides must be distinct singles players on the same tour.
    func countries(_ first: String, _ second: String, tour: String? = nil) -> (String, String)? {
        pair(first, second, tour: tour).map { ($0.0.country, $0.1.country) }
    }

    func pair(_ first: String, _ second: String, tour: String?) -> (Player, Player)? {
        guard let scope = tour == nil || tour == "ATP" || tour == "WTA" ? directory : athletes,
              let one = match(first, tour: tour, in: scope), let other = match(second, tour: tour, in: scope),
              one.tour == other.tour, one.player != other.player else { return nil }
        return (scope.players[one.player], scope.players[other.player])
    }

    private func match(_ player: String, tour: String?, in directory: Directory) -> (tour: String, player: Int)? {
        guard player.utf16.count <= 120 else { return nil }
        // A guide can join the initial to the surname or write it after a comma.
        let words = player.split { $0 == " " || $0 == "." || $0 == "," }
        guard let key = Self.parts(words.joined(separator: " "))?.joined(separator: " ") else { return nil }
        var result: (String, Int)?
        for (scope, index) in directory.names where tour == nil || tour == scope {
            guard let id = index[key] else { continue }
            guard id >= 0, result == nil else { return nil }
            result = (scope, id)
        }
        return result
    }

    /// Keep word boundaries, reject doubles separators and use the same folding as team search.
    private static func parts(_ name: String) -> [String]? {
        guard name.utf16.count <= 120 else { return nil }
        var parts: [String] = []
        for word in name.precomposedStringWithCanonicalMapping.split(separator: " ", omittingEmptySubsequences: false) {
            guard word.wholeMatch(of: /\p{L}[\p{L}\p{M}'’ʻʼ‐‑-]*\.?/) != nil else { return nil }
            let key = SportsTeams.key(String(word))
            guard !key.isEmpty else { return nil }
            parts.append(key)
        }
        return parts
    }
}
