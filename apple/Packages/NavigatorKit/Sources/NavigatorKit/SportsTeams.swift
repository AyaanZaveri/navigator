import Foundation

// parity: search.live-games
/// A sport that a guide can name, so that two games of the same cities stay apart.
enum LiveSport: String, Sendable {
    case basketball, gridiron, soccer, hockey, baseball, cricket, rugby, volleyball, handball, tennis, fight, fencing, badminton, tableTennis, squash, darts, snooker, pool, chess, golf, surfing
}

/// A team of one of the big leagues or a country, with what its art is made of.
public struct SportsTeam: Hashable, Sendable {
    /// Its league and code, such as "NBA LAL". Only one team has it.
    public let id: String
    public let league: String
    /// Three or four letters, as a scoreboard has them.
    public let code: String
    public let name: String
    /// What a scoreboard and its fans call it: "Lakers".
    public let short: String
    /// The main color, and the second one, as 0xRRGGBB.
    public let colors: [UInt32]
    /// Where a picture of its crest is, or of its flag, on a clear ground.
    public var icon: URL?
    /// Nil for a country and for a college, which play them all.
    let sport: LiveSport?

    var isWomen: Bool { league == "WNBA" || league == "NZW" || league == "PWHL" || league == "VBL" }
    var isCollege: Bool { league == "NCAA" }

    public static func == (one: SportsTeam, other: SportsTeam) -> Bool { one.id == other.id }
    public func hash(into hasher: inout Hasher) { hasher.combine(id) }
}

/// How some names start, to pass over most texts without reading them.
struct WordStarts: Sendable {
    /// One for each three letters or digits that a word can start with.
    private var known = [Bool](repeating: false, count: 37 * 37 * 37)

    mutating func add(_ name: String) {
        // "D.C. United" is also "DC United".
        for text in [name, SportsTeams.key(name)] { Array(text.utf8).withUnsafeBytes { bytes in Self.each(in: bytes) { if let start = $0 { known[start] = true }; return true } } }
    }

    /// At least this many words can be from these names. A word with other letters than a to z always can.
    func fits(in text: UnsafeRawBufferPointer, minimum: Int = 1) -> Bool {
        var count = 0
        Self.each(in: text) { start in
            if start.map({ known[$0] }) ?? true { count += 1 }
            return count < minimum
        }
        return count >= minimum
    }

    /// Calls `body` with the start of each word, until it says no.
    private static func each(in text: UnsafeRawBufferPointer, _ body: (Int?) -> Bool) {
        var at = 0
        while at < text.count {
            guard letter(text[at]) != 0 else { at += 1; continue }
            var start: Int? = 0, length = 0
            while at < text.count, let value = letter(text[at]), value != 0 || length == 0 {
                if length < 3 { start = start.map { $0 * 37 + value } }
                (length, at) = (length + 1, at + 1)
            }
            // a letter with an accent, somewhere in the word.
            if at < text.count, letter(text[at]) == nil {
                while at < text.count, letter(text[at]) != 0 { at += 1 }
                if length < 3 { start = nil }
            }
            while length < 3 { (start, length) = (start.map { $0 * 37 }, length + 1) }
            if !body(start) { return }
        }
    }

    /// 0 for what is between two words, and nil for a part of a letter that is not from a to z.
    private static func letter(_ byte: UInt8) -> Int? {
        switch byte {
        case UInt8(ascii: "a")...UInt8(ascii: "z"): Int(byte - UInt8(ascii: "a")) + 1
        case UInt8(ascii: "A")...UInt8(ascii: "Z"): Int(byte - UInt8(ascii: "A")) + 1
        case UInt8(ascii: "0")...UInt8(ascii: "9"): Int(byte - UInt8(ascii: "0")) + 27
        case 0x80...: nil
        default: 0
        }
    }
}

/// The teams that the app knows by every name that guides use for them.
// a small list on the device: no sports service is asked, and none may be shipped in an app like this for free.
struct SportsTeams: Sendable {
    static let shared = SportsTeams()
    static let bundle = Bundle.module

    /// The teams by their names in plain letters without spaces: "lalakers".
    private let owners: [String: [SportsTeam]]
    /// The same by their short codes and by their cities, which count only when the sport is known: "TOR" is six teams.
    // two colleges are called like cities too, and most of the games in a provider's list are theirs.
    private let codes: [String: [SportsTeam]]
    private let cities: [String: [SportsTeam]]
    /// The colleges, apart from the others: "Miami" is a college, and the city of four teams.
    private let colleges: [String: [SportsTeam]]
    private let collegeCodes: [String: SportsTeam]
    /// Flag artwork by country code, separate from club and college abbreviations.
    private let countries: [String: SportsTeam]
    private let tennisCountries: [String: SportsTeam]
    /// A nickname like "Magic" belongs to the affiliate only when the guide says G League.
    private let gLeague: [String: SportsTeam]
    /// How the words in the names of each league's teams start.
    let starts: [String: WordStarts]

    /// Whose names a text can have in it.
    enum Kind { case pros, colleges, gLeague, any }

    /// The leagues that only men play in.
    private static let mens: Set<String> = ["NBA", "GLEAGUE", "NFL", "NHL", "MLB", "IPL", "NZC"]

    private static let sports: [String: LiveSport] = [
        "NBA": .basketball, "GLEAGUE": .basketball, "WNBA": .basketball, "NFL": .gridiron, "NHL": .hockey, "MLB": .baseball, "IPL": .cricket, "BBL": .cricket,
        "NZC": .cricket, "NZW": .cricket, "PREMR": .rugby, "VBL": .volleyball,
        "PWHL": .hockey, "AHL": .hockey, "SLB": .basketball, "TBL": .basketball,
    ]

    init(rows: String? = nil) {
        let text = rows ?? Self.bundle.url(forResource: "SportsTeams", withExtension: "tsv").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""
        var owners: [String: [SportsTeam]] = [:], codes: [String: [SportsTeam]] = [:]
        var cities: [String: [SportsTeam]] = [:], colleges: [String: [SportsTeam]] = [:], collegeCodes: [String: SportsTeam] = [:]
        let rows = text.split(separator: "\n").filter { !$0.hasPrefix("#") }.map { $0.split(separator: "\t", omittingEmptySubsequences: false).map(String.init) }
            .filter { $0.count == 7 }
        // "Detroit Pistons" without "Pistons".
        let places = Set(rows.filter { Self.american.contains($0[0]) && $0[2].hasSuffix(" " + $0[3]) }.map { Self.key(String($0[2].dropLast($0[3].count))) })
        var starts: [String: WordStarts] = [:], gLeague: [String: SportsTeam] = [:], countries: [String: SportsTeam] = [:]
        for fields in rows {
            let league = fields[0]
            let team = SportsTeam(id: "\(league) \(fields[1])", league: league, code: fields[1], name: fields[2], short: fields[3],
                                  colors: fields[4].split(separator: " ").compactMap { UInt32($0, radix: 16) }, icon: URL(string: fields[6]), sport: league == "INT" || league == "NCAA" ? nil : Self.sports[league] ?? .soccer)
            if league == "INT" {
                countries[team.code] = team
                // Artwork-only rows must not change guide matching (PHI also means Philadelphia).
                if fields[5] == "-" { continue }
            }
            let names = fields[1...3] + fields[5].split(separator: "|").map(String.init)
            for name in names { starts[league, default: WordStarts()].add(name) }
            if league == "GLEAGUE" {
                for name in names where !name.isEmpty { gLeague[Self.key(name)] = team }
                owners[Self.key(team.name), default: []].append(team)
                continue
            }
            if team.isCollege {
                for name in Set(names.dropFirst().map(Self.key)) where !name.isEmpty { colleges[name, default: []].append(team) }
                collegeCodes[Self.key(team.code)] = team
                continue
            }
            for name in names.dropFirst() {
                let key = Self.key(name)
                guard !key.isEmpty else { continue }
                // a name in capitals is one more code.
                if name.count < 5, name == name.uppercased(), !name.contains(" "), name != team.short {
                    codes[key, default: []].append(team)
                } else if Self.american.contains(league), places.contains(key) {
                    if cities[key]?.contains(team) != true { cities[key, default: []].append(team) }
                } else if owners[key]?.contains(team) != true {
                    owners[key, default: []].append(team)
                }
            }
            codes[Self.key(team.code), default: []].append(team)
        }
        self.countries = countries
        // The United Cup includes countries with artwork but no club or guide aliases.
        // Keep these names out of general searches and team code matching.
        tennisCountries = Dictionary(countries.values.map { (Self.key($0.name), $0) }, uniquingKeysWith: { first, _ in first })
        self.gLeague = gLeague
        (self.owners, self.codes, self.cities, self.colleges, self.collegeCodes, self.starts) = (owners, codes, cities, colleges, collegeCodes, starts)
    }

    /// IOC codes that differ from the guide's abbreviations.
    func country(code: String) -> SportsTeam? {
        switch code {
        case "IRL": countries["IRE"]
        case "NGR": countries["NGA"]
        case "SRI": countries["SL"]
        default: countries[code]
        }
    }

    private static let american: Set<String> = ["NBA", "WNBA", "NFL", "NHL", "MLB", "MLS"]

    static func key(_ name: String) -> String { String(decoding: LiveQuery.words(name).joined(), as: UTF16.self) }

    /// The two teams that play each other. "New York" is a team in four leagues, so both have to be in one
    /// sport, and nil means that more than one pair is.
    func pair(_ one: String, _ other: String, sport: LiveSport?, isWomen: Bool = false, of kind: Kind = .any) -> (SportsTeam, SportsTeam)? {
        if kind == .gLeague {
            guard let first = gLeague[Self.key(one)], let second = gLeague[Self.key(other)], first != second else { return nil }
            return (first, second)
        }
        let pros = kind == .colleges ? nil : pros(one, other, sport: sport, isWomen: isWomen)
        guard kind != .pros, let first = college(one, hasCodes: kind == .colleges), let second = college(other, hasCodes: kind == .colleges), first != second else { return pros }
        // "Memphis at Minnesota" is what a guide writes for two colleges. it calls the others the Grizzlies and the Timberwolves. only soccer clubs go by their city.
        return sport == .soccer ? pros ?? (first, second) : (first, second)
    }

    private func college(_ name: String, hasCodes: Bool) -> SportsTeam? {
        let key = Self.key(name), found = colleges[key] ?? []
        return found.count == 1 ? found[0] : found.isEmpty && hasCodes ? collegeCodes[key] : nil
    }

    private func pros(_ one: String, _ other: String, sport: LiveSport?, isWomen: Bool) -> (SportsTeam, SportsTeam)? {
        var first = teams(one, sport: sport, isWomen: isWomen), second = teams(other, sport: sport, isWomen: isWomen)
        // "Newcastle" alone means United. Against another Australian club it means the Jets.
        if first.contains(where: { $0.league == "AUS" }), Self.key(other) == "newcastle" { second = owners["newcastlejets"] ?? [] }
        if second.contains(where: { $0.league == "AUS" }), Self.key(one) == "newcastle" { first = owners["newcastlejets"] ?? [] }
        let pairs = first.flatMap { a in second.filter { $0 != a && $0.sport == a.sport }.map { (a, $0) } }
        // clubs of two leagues meet in a cup, but in the same league is the better guess.
        let near = pairs.filter { $0.0.league == $0.1.league }
        let best = near.isEmpty ? pairs : near
        return best.count == 1 ? best[0] : nil
    }

    private func teams(_ name: String, sport: LiveSport?, isWomen: Bool, hasCodes: Bool = true) -> [SportsTeam] {
        let key = Self.key(name)
        if sport == .tennis {
            if let country = tennisCountries[key] { return [country] }
            if ["grandebretagne", "gbr"].contains(key), let britain = countries["GBR"] { return [britain] }
            if key == "czechrepublic", let czechia = countries["CZE"] { return [czechia] }
        }
        func fits(_ team: SportsTeam) -> Bool {
            if team.league == "BBL", sport == nil, key != Self.key(team.name) { return false }
            return (sport == nil || team.sport == nil || team.sport == sport) && !(isWomen && Self.mens.contains(team.league))
        }
        var found = (owners[key] ?? []).filter(fits)
        if found.isEmpty, let turned = Self.turned(name) { found = (owners[Self.key(turned)] ?? []).filter(fits) }
        guard found.isEmpty, sport != nil, hasCodes else { return found }
        // the city alone is the men's team, unless the text says women.
        return ((cities[key] ?? []) + (codes[key] ?? [])).filter { fits($0) && (isWomen || !$0.isWomen) }
    }

    /// "Bulls de Chicago" the other way round, as the French guides of Canada have it.
    private static func turned(_ name: String) -> String? {
        name.wholeMatch(of: /(.+?) (?:de la |de l['’]|de |du |d['’])(.+)/).map { "\($0.2) \($0.1)" }
    }

    /// The teams that are called that, in plain letters without spaces. A city alone is no team's name.
    func named(_ key: String) -> [SportsTeam] { (owners[key] ?? []) + (colleges[key] ?? []) }

    /// Some team is called that, in plain letters without spaces.
    func hasName(_ key: String) -> Bool { owners[key] != nil || cities[key] != nil || colleges[key] != nil }

    /// The team of that name, when only one has it.
    func team(_ name: String, sport: LiveSport?, isWomen: Bool = false, hasCodes: Bool = true, of kind: Kind = .pros) -> SportsTeam? {
        if kind == .gLeague { return gLeague[Self.key(name)] }
        if kind == .colleges { return college(name, hasCodes: hasCodes) }
        let found = teams(name, sport: sport, isWomen: isWomen, hasCodes: hasCodes)
        return found.count == 1 ? found[0] : nil
    }
}
