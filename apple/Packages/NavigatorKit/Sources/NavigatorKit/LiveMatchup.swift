import Foundation

// parity: search.live-games
/// Two sides that play each other, read from what a guide or a provider
/// writes: "NBA Basketball: Detroit Pistons at Los Angeles Lakers",
/// "PL: Nott'm Forest v Sund'land", "NHL 11: 10pm Red Wings @ Kings".
///
/// A missed game stays a row of its own, and a wrong one puts a news show
/// under a game, so a text that is not surely a game is none.
struct LiveMatchup: Hashable, Sendable {
    struct Side: Hashable, Sendable {
        /// As the text has it, or what the team is known as.
        let name: String
        let team: SportsTeam?
        /// The words that tell it apart, in plain letters.
        let words: Set<String>

        /// "LA Lakers" and "Los Angeles Lakers" are one team by the list, and "Pistons" and "Detroit Pistons" by their words.
        func isSame(as other: Side) -> Bool {
            if let team, let known = other.team { return team == known }
            return words.isSubset(of: other.words) || other.words.isSubset(of: words)
        }
    }

    let first: Side
    let second: Side
    /// The first one is the guest.
    let isAt: Bool
    let sport: LiveSport?
    let isWomen: Bool
    // Keep singles evidence separate from team IDs and the names used to group games.
    private(set) var tennisTour: String?
    private(set) var tennisSingles = false
    // parity: search.athlete-portraits
    private(set) var athleteSport: String?
    /// The time in the text, as it is written: "10pm".
    let clock: String?

    /// "Pistons at Lakers", "Barcelona vs Valencia", "Chelsea vs Everton (W)".
    // the club has one name for both of its teams, so the title has to tell which one plays.
    var title: String { "\(first.name) \(isAt ? "at" : "vs") \(second.name)\(isWomen && first.team?.isWomen != true ? " (W)" : "")" }

    /// One of its sides is this team.
    func has(_ team: SportsTeam) -> Bool { first.team == team || second.team == team }

    /// The same for each text about one game, as long as the sides have the same names.
    var key: String {
        let sides = [first, second].map { $0.team?.id ?? $0.words.sorted().joined() }.sorted().joined(separator: "-")
        return isWomen ? sides + "-w" : sides
    }

    /// Both sides are teams that the app knows.
    var hasTeams: Bool { first.team != nil && second.team != nil }

    func isSame(as other: LiveMatchup) -> Bool {
        guard isWomen == other.isWomen else { return false }
        if let sport, let known = other.sport, sport != known { return false }
        return (first.isSame(as: other.first) && second.isSame(as: other.second)) || (first.isSame(as: other.second) && second.isSame(as: other.first))
    }

    // MARK: Reading

    /// The game in a program's title, its episode's, or its description. `reader` gets a text, and whether it is only about the game.
    static func read(_ program: LiveProgram, year: Int, by reader: (String, Bool) -> LiveMatchup?) -> LiveMatchup? {
        if let notice = LiveEventName.notice(program.name) { return reader(notice, true) }
        // "SMU at Iowa State", and only the description says "Women's college basketball coverage."
        let name = program.overview?.lowercased().hasPrefix("women") == true ? "\(program.name) (W)" : program.name
        return reader(name, false) ?? program.episodeTitle.flatMap { reader("\(program.name): \($0)", false) }
            ?? program.overview.flatMap { LiveMatchup(program.name, about: $0, year: year) }
    }

    /// A generic title like "NBA Basketball" can have the teams only in the description.
    static let sportStarts = Reader.sportStarts

    /// A live session can name the tournament or the sport without naming either side.
    static func broadcastSport(_ text: String, year: Int) -> LiveSport? {
        let reader = Reader(text)
        guard let sport = reader.sport, !reader.isGuess, !reader.isAbout(before: year) else { return nil }
        return sport
    }

    /// `isFeed` is for a channel that carries one event, so any two sides in its name play each other.
    init?(_ text: String, isFeed: Bool = false, year: Int, teams: SportsTeams = .shared) {
        // most of a guide has none of these, and this runs for each result at each key.
        guard text.utf8.contains(where: { $0 == UInt8(ascii: "v") || $0 == UInt8(ascii: "V") || $0 == UInt8(ascii: "@") || $0 == UInt8(ascii: "-") || $0 >= 0x80 })
            || text.contains(" at ") || text.contains(" x ") || text.contains(" c. ") || text.contains(" gegen ") else { return nil }
        self.init(Reader(text), marks: Reader.Mark.allCases, isFeed: isFeed, year: year, teams: teams)
    }

    /// Whether something in a title can stand between two sides. Quick, and wrong for many titles that are no game.
    static func canBeGame(_ text: UnsafeRawBufferPointer) -> Bool {
        var before = UInt8(ascii: " ")
        for at in text.indices {
            let letter = text[at]
            defer { before = letter }
            if letter == UInt8(ascii: "@") || (letter == UInt8(ascii: "-") && before == UInt8(ascii: " ")) { return true }
            // "–" and "—" are three bytes.
            if letter == 0xE2, at + 1 < text.count, text[at + 1] == 0x80 { return true }
            guard before == UInt8(ascii: " "), at + 1 < text.count else { continue }
            switch letter | 0x20 {
            // " v ", " vs ", " v. ", " x ", " c. ", " at ", " contre ".
            case UInt8(ascii: "v"): if [32, 46, 115, 83].contains(text[at + 1]) || text[at + 1] | 0x20 == UInt8(ascii: "e") { return true }
            case UInt8(ascii: "x"): if text[at + 1] == 32 { return true }
            case UInt8(ascii: "c"): if text[at + 1] == 46 || text[at + 1] | 0x20 == UInt8(ascii: "o") { return true }
            case UInt8(ascii: "g"): if text[at + 1] | 0x20 == UInt8(ascii: "e") { return true }
            case UInt8(ascii: "a"): if text[at + 1] | 0x20 == UInt8(ascii: "t"), at + 2 < text.count, text[at + 2] == 32 { return true }
            default: break
            }
        }
        return false
    }

    private init?(_ reader: Reader, marks: [Reader.Mark], isFeed: Bool, year: Int, teams: SportsTeams) {
        guard !reader.isAbout(before: year) else { return nil }
        // the surest mark first: "Quarterfinal at the Harvest Bowl: Memphis vs. Minnesota" has both.
        for mark in marks {
            for (index, segment) in reader.segments.enumerated() {
                if let found = reader.sides(in: segment, by: mark, isFeed: isFeed, teams: teams) {
                    (first, second, isAt, sport) = (found.first, found.second, found.isAt, found.sport)
                    isWomen = reader.isWomen || found.first.team?.isWomen == true
                    clock = reader.clock
                    tennisTour = reader.tennisTour
                    tennisSingles = reader.tennisSingles
                    if !found.isAt, found.first.team == nil, found.second.team == nil,
                       mark != .dash || (found.first.words.count > 1 && found.second.words.count > 1) {
                        athleteSport = reader.athleteSport(in: index)
                    }
                    return
                }
            }
        }
        return nil
    }

    /// The game that a description names, for a guide that calls each one "NBA Basketball": "Brentford play host to Everton."
    // only with a title that has nothing but the sport in it. "Around the NBA" names two teams as well.
    init?(_ title: String, about overview: String, year: Int, teams: SportsTeams = .shared) {
        let reader = Reader(title)
        // "College Football Live" is a talk show.
        guard reader.isGeneric, !(reader.isCollege && title.lowercased().hasSuffix("live")) else { return nil }
        let sentence = Self.firstSentence(of: overview), whole = Reader("\(title): \(sentence)")
        if let game = Self(whole, marks: [.versus], isFeed: false, year: year, teams: teams) {
            self = game
            return
        }
        guard !whole.isAbout(before: year) else { return nil }
        let words = sentence.split(whereSeparator: \.isWhitespace).map(String.init)
        var found: [SportsTeam] = [], at = 0
        while at < words.count {
            // the longest name first: "Manchester United" and not a team called Manchester.
            let hit = (1...4).reversed().lazy.filter { at + $0 <= words.count }.compactMap { length -> (SportsTeam, Int)? in
                // a word that starts small is a word, and not the Heat or the Wild.
                guard words[at].first?.isLowercase == false else { return nil }
                // "Dale Flyers" are not the Flyers.
                guard length > 1 || at == 0 || words[at - 1].first?.isUppercase != true else { return nil }
                let name = words[at..<at + length].joined(separator: " ").replacing(/['’]s?$/, with: "")
                let team = teams.team(name, sport: reader.sport, isWomen: reader.isWomen, hasCodes: false, of: reader.kind ?? .pros)
                // "in Little Rock, Arkansas" is a place, and the Arkansas Razorbacks are the team.
                return team.flatMap { !$0.isCollege || SportsTeams.key(name) == SportsTeams.key($0.name) ? ($0, length) : nil }
            }.first
            if let (team, length) = hit {
                if !found.contains(team) { found.append(team) }
                at += length
            } else {
                at += 1
            }
        }
        guard found.count == 2, found[0].sport == found[1].sport else { return nil }
        (first, second) = (Side(found[0]), Side(found[1]))
        (isAt, sport, isWomen, clock) = (false, reader.sport ?? found[0].sport, reader.isWomen || found[0].isWomen, nil)
    }

    /// Up to a dot that is not the one of "vs." or "St."
    private static func firstSentence(of text: String) -> String {
        var words: [Substring] = []
        // some guides put the episode in front of it: "S.0 - 2026-2027-Ep.Newcastle vs. Leeds".
        for word in text.replacing(/^S\.\d+ - \S*?Ep\./, with: "").split(whereSeparator: \.isWhitespace) {
            words.append(word)
            if words.count == 60 || (word.count > 4 && word.last.map { ".!?".contains($0) } == true) { break }
        }
        return words.joined(separator: " ")
    }
}

private extension LiveMatchup.Side {
    init(_ team: SportsTeam) { self.init(name: team.short, team: team, words: Set(LiveQuery.words(team.name).map { String(decoding: $0, as: UTF16.self) })) }

    init(_ tokens: [Token], isLoud: Bool) {
        let words = Set(tokens.map(\.plain).map { ["utd": "united", "st": "state"][$0] ?? $0 }.filter { !$0.isEmpty })
        let telling = words.subtracting(["fc", "cf", "afc", "sc", "ac", "sv", "cd", "ud", "club", "the", "de"])
        // a provider that writes in capitals does not have to be loud here too. "ARS" and "RMA" are short names.
        func calm(_ word: String) -> String { word.count > 4 && word == word.uppercased() ? word.capitalized : word }
        self.init(name: tokens.map { isLoud ? calm($0.text) : $0.text }.joined(separator: " "), team: nil, words: telling.isEmpty ? words : telling)
    }
}

/// A word of a name, and the same in plain letters.
private struct Token {
    let text: String
    let plain: String

    init(_ text: String) {
        self.text = text
        plain = SportsTeams.key(text)
    }

    var isDash: Bool { text == "-" }
    var isNumber: Bool { !plain.isEmpty && plain.allSatisfy(\.isNumber) }

    /// "10pm", "4:05pm", "18:00".
    var isTime: Bool {
        if text.contains(":") { return plain.first?.isNumber == true }
        return plain.count <= 6 && plain.first?.isNumber == true && (plain.hasSuffix("am") || plain.hasSuffix("pm")) && plain.dropLast(2).allSatisfy(\.isNumber)
    }

    /// "26/27", "2026-27".
    var isSeason: Bool { seasonEnd != nil }

    /// The year that a season ends in: 27.
    var seasonEnd: Int? {
        let parts = text.split { "/-–".contains($0) }
        guard parts.count == 2, parts[1].count == 2 || parts[1].count == 4, parts[0].count == 2 || parts[0].count == 4,
              let from = Int(parts[0]), let to = Int(parts[1]), (from + 1) % 100 == to % 100 else { return nil }
        return to % 100
    }

    /// "R6", "SF2", "D3".
    var isRound: Bool {
        guard let digit = plain.firstIndex(where: \.isNumber), plain[digit...].allSatisfy(\.isNumber) else { return false }
        return ["r", "rd", "gw", "md", "sf", "qf", "d", "g", "wk", "match"].contains(plain[..<digit])
    }

    /// "2026-12-31".
    var isDate: Bool { text.count == 10 && text.split { "-/.".contains($0) }.count == 3 && plain.allSatisfy(\.isNumber) }

    var isWhen: Bool { isNumber || isMonth || isDay || isTime || isDate }

    /// The 7 of "7 Memphis vs. 2 Minnesota" is a rank. "1. FC Köln" has a dot.
    var isRank: Bool { text.count <= 2 && text.allSatisfy(\.isNumber) && !text.isEmpty }

    /// "57th" match.
    var isOrdinal: Bool { plain.count > 2 && ["st", "nd", "rd", "th"].contains(plain.suffix(2)) && plain.dropLast(2).allSatisfy(\.isNumber) }

    var isMonth: Bool { ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"].contains(plain.prefix(3)) && plain.first?.isLetter == true }
    var isDay: Bool {
        ["mon", "tue", "tues", "wed", "thu", "thur", "thurs", "fri", "sat", "sun", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
            .contains(plain)
    }
}

private struct Reader {
    /// The parts between "|", ":", "," and ";".
    private(set) var segments: [[Token]] = [[]]
    private(set) var isWomen = false
    private(set) var sport: LiveSport?
    /// A word of the text is about a sport, a league or a cup.
    private(set) var hasSport = false
    /// A league that has teams with the names of others: the Hurricanes of cricket.
    private(set) var isOther = false
    /// Two colleges play.
    private(set) var isCollege = false
    /// The text names a league of the pros.
    private var hasLeague = false
    private var isGLeague = false
    /// The sport is only in the name of a provider's channel for any event: "Pistons vs. Warriors | ES: SOCCER PPV 4".
    private(set) var isGuess = false
    /// What brackets have in them, which is a note and not a name.
    private var notes: [Token] = []
    private(set) var tennisTour: String?
    private(set) var tennisSingles = false
    private var discipline: String?

    // A guide can list several bouts after the one displayed. Only a separate,
    // unambiguous opening bout can supply portraits for a fight card.
    func athleteSport(in index: Int) -> String? {
        guard let discipline else { return nil }
        func versus(_ token: Token) -> Bool { ["vs", "versus", "v"].contains(token.plain) }
        let all = segments.joined() + notes
        if all.count(where: versus) <= 1 { return all.contains { $0.plain == "and" } ? nil : discipline }
        guard sport == .fight, segments[index].count(where: versus) == 1,
              !segments[..<index].joined().contains(where: versus),
              !segments[...index].joined().contains(where: { $0.plain == "and" }),
              segments.dropFirst(index + 1).joined().contains(where: versus) else { return nil }
        return discipline
    }

    init(_ text: String) {
        var word = "", note: String?
        func isBreak(_ character: Character) -> Bool { "|;,•".contains(character) }
        let characters = Array(text)
        func end(_ segments: inout [[Token]]) {
            if !word.isEmpty { segments[segments.count - 1].append(Token(word)) }
            word = ""
        }
        for (at, character) in characters.enumerated() {
            let next = at + 1 < characters.count ? characters[at + 1] : " "
            if note != nil {
                if character == ")" || character == "]", Self.states.contains(note!) {
                    // "Miami (OH)" is not Miami.
                    segments[segments.count - 1].append(Token(note!))
                    note = nil
                } else if character == ")" || character == "]" {
                    notes += note!.split(whereSeparator: \.isWhitespace).map { Token(String($0)) }
                    note = nil
                } else {
                    note!.append(character)
                }
            } else if character == "(" || character == "[" {
                end(&segments)
                note = ""
            } else if character == "/", next == "/" {
                break
            } else if character.isWhitespace {
                end(&segments)
                // two spaces are where a provider had a dot between two games, and in "Truro  vs Exeter" they are nothing.
                if next.isWhitespace, at + 1 < characters.count, let last = segments.last, let token = last.last, !Mark.versus.fits(token), last.contains(where: Mark.versus.fits) {
                    segments.append([])
                }
            } else if character == "_", !word.isEmpty, !next.isWhitespace {
                end(&segments)
            } else if isBreak(character) || (character == ":" && (next.isWhitespace || word.isEmpty)) {
                end(&segments)
                segments.append([])
            } else if "–—/_".contains(character), word.isEmpty, next.isWhitespace {
                segments[segments.count - 1].append(Token("-"))
            } else if !character.unicodeScalars.allSatisfy({ (0x2B0...0x2FF).contains($0.value) || (0x1D2C...0x1DBF).contains($0.value) }) {
                // the small raised letters are a provider's mark: "ᴸᶦᵛᵉ".
                word.append(character)
            }
        }
        end(&segments)
        for token in segments.joined() + notes {
            if Self.women.contains(token.plain) { isWomen = true }
            if let known = Self.sports[token.plain] ?? (token.plain.hasPrefix("ncaa") ? .some(nil) : nil) {
                hasSport = true
                sport = sport ?? known
            }
            if Self.others.contains(token.plain) { isOther = true }
            if Self.colleges.contains(token.plain) || token.plain.hasPrefix("ncaa") { isCollege = true }
            if Self.leagues.contains(token.plain) { hasLeague = true }
        }
        isGuess = sport != nil && !segments.contains { part in
            !part.contains { $0.plain == "ppv" } && part.contains { Self.sports[$0.plain].flatMap { $0 } != nil }
        } && !notes.contains { Self.sports[$0.plain].flatMap { $0 } != nil }
        if notes.contains(where: { ["w", "f", "z"].contains($0.plain) }) { isWomen = true }
        // football is the other game in america, and guides there say so in more than one language.
        let words = (segments.joined() + notes).map(\.plain), pairs = zip(words, words.dropFirst()).map { "\($0) \($1)" }
        if pairs.contains(where: { ["college football", "futbol americano", "american football", "football playoff"].contains($0) }) { (hasSport, sport) = (true, .gridiron) }
        // The College Park Skyhawks play in the G League.
        isGLeague = pairs.contains("g league") || words.contains("gleague") || (pairs.contains("college park") && pairs.contains("park skyhawks"))
        if isGLeague { (hasSport, sport, isCollege) = (true, .basketball, false) }
        // A tournament can be the only clue. Wimbledon can also be a soccer club.
        if pairs.contains("indian premier"), pairs.contains("premier league") { sport = .cricket }
        let isBigBash = words.contains("bbl") || words.contains("wbbl") || (pairs.contains("big bash") && pairs.contains("bash league"))
        // MLS can also be the cricket code for the Melbourne Stars.
        if isBigBash, sport == .soccer, words.contains("mls") { sport = .cricket }
        let mixedMartialArts = pairs.contains("mixed martial") && pairs.contains("martial arts")
        let mma = mixedMartialArts || pairs.contains("ultimate fighting") || pairs.contains("fighters league")
        if sport == nil {
            if pairs.contains("six nations") {
                (hasSport, sport) = (true, .rugby)
            } else if mma {
                (hasSport, sport) = (true, .fight)
            } else if pairs.contains("united football") && pairs.contains("football league") {
                (hasSport, sport) = (true, .gridiron)
            } else if isBigBash || pairs.contains("the ashes") || pairs.contains("pakistan super") && pairs.contains("super league") {
                (hasSport, sport) = (true, .cricket)
            } else if pairs.contains(where: Self.tennisCups.contains) || segments.contains(where: { part in
                part.first(where: { $0.plain != "live" })?.plain == "wimbledon" && !part.prefix(while: { !$0.isDash }).contains(where: Mark.versus.fits)
            }) {
                (hasSport, sport) = (true, .tennis)
            }
        }
        if isBigBash, sport != .cricket { isOther = true }
        if isBigBash, sport == .cricket {
            segments = segments.map { part in part.map { Self.bigBash[$0.plain].map(Token.init) ?? $0 } }
        }
        // A table tennis match must never be resolved against the ATP or WTA roster.
        let tableTennis = pairs.contains("table tennis") || pairs.contains("ping pong")
        if tableTennis, sport == nil || sport == .tennis { (hasSport, sport) = (true, .tableTennis) }
        // A pool can be a group in a team tournament. Require a separate sport label.
        if sport == nil, words.contains("pool"), segments.contains(where: { $0.filter { $0.plain != "live" }.map(\.plain) == ["pool"] }) {
            (hasSport, sport) = (true, .pool)
        }
        if sport == .soccer, pairs.contains("premier league"), words.contains("darts") { sport = .darts }
        // Player names can overlap between sports. Only one explicit discipline can select a roster.
        // Channel prefixes may contain a plus sign. Reject partner separators
        // in the event itself, without treating a station name as a doubles team.
        let partner = (sport == .tennis || sport.map(Self.individual.contains) == true) && text.split(separator: "|").contains { part in
            part.contains { "/&+".contains($0) } && part.split(whereSeparator: \.isWhitespace).contains {
                Mark.versus.fits(Token(String($0))) || $0 == "-"
            }
        }
        if let sport, Self.individual.contains(sport), !isGuess {
            isOther = true
            let conflicts = words.contains { word in
                guard let other = Self.sports[word] ?? nil, other != sport else { return false }
                return !(sport == .tableTennis && word == "tennis" && tableTennis || sport == .darts && word == "premier")
            }
            if !conflicts, !isCollege, mixedMartialArts || !words.contains("mixed"),
               !words.contains(where: Self.excludesSingles.contains), !partner {
                if sport == .fight {
                    var tags = Set(words.compactMap { Self.combatLabels[$0] })
                    if mma { tags.insert("MMA") }
                    if pairs.contains("kick boxing") { tags.remove("BOXING"); tags.insert("KICKBOXING") }
                    if tags.count == 1, !pairs.contains("boxing day") { discipline = tags.first }
                } else {
                    discipline = sport.rawValue.uppercased()
                }
            }
        }
        if sport == .tennis {
            let atp = words.contains("atp"), wta = words.contains("wta")
            if atp != wta { tennisTour = atp ? "ATP" : "WTA" }
            // Parsing a spaced slash as a dash can leave just the two inner names of a doubles match.
            let anotherSport = words.contains { (Self.sports[$0] ?? nil).map(Self.individual.contains) == true }
            tennisSingles = !(atp && wta) && !anotherSport && !words.contains(where: { ["doubles", "mixed", "double", "doppel"].contains($0) })
                && !partner
        }
        // the "Harvest Bowl", and not the Super Bowl.
        if words.contains("bowl"), !pairs.contains(where: { ["super bowl", "pro bowl"].contains($0) }) { (hasSport, isCollege, sport) = (true, true, sport ?? .gridiron) }
    }

    /// Whose teams the text can have. Nil when the names in it are not of the ones that the app knows.
    var kind: SportsTeams.Kind? {
        if isOther { return nil }
        if isGLeague { return .gLeague }
        if isCollege { return .colleges }
        return hasLeague || [.fight, .tennis, .cricket, .rugby, .handball].contains(sport) ? .pros : .any
    }

    /// The text is about games that are over: highlights, a classic, or a game of another year.
    // every guide has more shows about games than games.
    func isAbout(before year: Int) -> Bool {
        let words = (segments.joined() + notes).map(\.plain)
        if words.contains(where: { Self.past.contains($0) || $0.hasPrefix("bestof") }) { return true }
        // "End | Hawks vs. Magic" is what a provider calls a feed after the game.
        if segments.first?.map(\.plain) == ["end"] { return true }
        if zip(words, words.dropFirst()).contains(where: { Self.pastPairs.contains("\($0) \($1)") }) { return true }
        // "20:14" is a time, so the text counts and not the plain letters.
        return (segments.joined() + notes).contains { token in
            // "Como 1907" is a name: no guide shows a game from before television.
            token.text.count == 4 && Int(token.text).map { (1950..<year - 1).contains($0) } == true || token.seasonEnd.map { $0 < year % 100 } == true
        }
    }

    /// The text has only the sport and its league in it: "Live NHL Ice Hockey", "UEFA Nations League 2027".
    var isGeneric: Bool {
        hasSport && segments.joined().allSatisfy { token in
            Self.sports[token.plain] != nil || token.plain.hasPrefix("ncaa") || Self.leading.contains(token.plain) || Self.women.contains(token.plain) || Self.generic.contains(token.plain) || (isGLeague && token.plain == "g")
                || (sport == .tableTennis && ["table", "ping", "pong"].contains(token.plain)) || (sport == .pool && token.plain == "pool")
                || token.isNumber || token.isSeason || token.isDash || token.plain.isEmpty
        }
    }

    /// "10pm", and "7:30 pm" of two words. A clock without them could be a part of a date for a machine.
    var clock: String? {
        let tokens = Array(segments.joined())
        for (at, token) in tokens.enumerated() where token.isTime {
            let word = token.text.lowercased()
            if word.hasSuffix("am") || word.hasSuffix("pm") { return word }
            if at + 1 < tokens.count, ["am", "pm"].contains(tokens[at + 1].plain) { return word + tokens[at + 1].plain }
        }
        return nil
    }

    struct Found {
        let first: LiveMatchup.Side, second: LiveMatchup.Side
        let isAt: Bool
        let sport: LiveSport?
    }

    /// What stands between two sides.
    enum Mark: CaseIterable {
        case versus, word, dash

        fileprivate func fits(_ token: Token) -> Bool {
            switch self {
            case .versus: ["v", "v.", "vs", "vs.", "versus", "@", "c."].contains(token.text.lowercased())
            case .word: ["at", "x", "contra", "contre", "gegen"].contains(token.text.lowercased())
            case .dash: token.isDash
            }
        }
    }

    func sides(in segment: [Token], by mark: Mark, isFeed: Bool, teams: SportsTeams) -> Found? {
        if mark != .dash {
            // the "@" of "Purdue @ 30 Dec 08:00 PM" is for the time.
            let place = segment.indices.first { at in
                at > 0 && mark.fits(segment[at]) && !(segment[at].text == "@" && at + 1 < segment.count && segment[at + 1].isWhen)
            }
            guard let place else { return nil }
            let start = segment[..<place].lastIndex(where: \.isDash).map { $0 + 1 } ?? 0
            let one = Self.front(Array(segment[start..<place]), isFirst: true), other = Self.back(Array(segment[(place + 1)...]))
            guard Self.isName(one, limit: 5), Self.isName(other, limit: 5) else { return nil }
            // An individual sport at a venue is a session, not a head-to-head match.
            let at = ["at", "@"].contains(segment[place].text.lowercased())
            if at, let sport, Self.individual.contains(sport), !isGuess { return nil }
            // "Notes at Nine" has the same words as a game, so the teams or the sport have to be known.
            return found(one, other, isAt: at, isSure: hasSport || (isFeed && mark == .versus), of: kind, teams: teams)
        }
        // "Bayern München - Borussia Dortmund" looks like any title with a part after it.
        let dashes = segment.indices.filter { segment[$0].isDash }
        guard dashes.count == 1, dashes[0] > 0 else { return nil }
        // and "Oval Sports - Premier League" is a channel.
        guard !segment.contains(where: { Self.sports.keys.contains($0.plain) || $0.plain == "network" }) else { return nil }
        let one = Self.front(Array(segment[..<dashes[0]]), isFirst: true), other = Self.back(Array(segment[(dashes[0] + 1)...]))
        guard Self.isName(one, limit: 4), Self.isName(other, limit: 4) else { return nil }
        // A tournament lists days and courts with a dash, just like two players.
        if let sport, sport == .tennis || Self.individual.contains(sport),
           (one + other).contains(where: { Self.tournamentSchedule.contains($0.plain) }) { return nil }
        // "Georgia - Florida" can be a trip.
        return found(one, other, isAt: false, isSure: hasSport, of: hasSport || kind != .any ? kind : .pros, teams: teams)
    }

    private func found(_ one: [Token], _ other: [Token], isAt: Bool, isSure: Bool, of kind: SportsTeams.Kind?, teams: SportsTeams) -> Found? {
        func name(_ tokens: [Token]) -> String { tokens.map(\.text).joined(separator: " ") }
        if let kind, let (first, second) = teams.pair(name(one), name(other), sport: sport, isWomen: isWomen, of: kind) {
            return Found(first: .init(first), second: .init(second), isAt: isAt, sport: isGuess && first.isCollege ? nil : sport ?? first.sport)
        }
        if isGuess, kind != nil, let (first, second) = teams.pair(name(one), name(other), sport: nil, isWomen: isWomen) {
            return Found(first: .init(first), second: .init(second), isAt: isAt, sport: first.sport)
        }
        guard isSure else { return nil }
        // one team of a cup game is in the list and the other is not.
        let isLoud = (one + other).allSatisfy { $0.text == $0.text.uppercased() }
        let sides = [one, other].map { tokens -> LiveMatchup.Side in
            if sport == .tennis, tokens.count == 1, tokens[0].plain == "grandebretagne" {
                return LiveMatchup.Side([Token("Great"), Token("Britain")], isLoud: false)
            }
            let team = kind == nil || (sport == nil && kind != .colleges) ? nil : teams.team(name(tokens), sport: sport, isWomen: isWomen, hasCodes: false, of: kind ?? .pros)
            return team.map { LiveMatchup.Side($0) } ?? LiveMatchup.Side(tokens, isLoud: isLoud)
        }
        return Found(first: sides[0], second: sides[1], isAt: isAt, sport: isGuess ? nil : sport)
    }

    /// The first side without what stands before it: "Women's Basketball", "No 7", "10pm", "Kelp Prem 26/27".
    private static func front(_ tokens: [Token], isFirst: Bool = false) -> [Token] {
        var tokens = tokens[...]
        if let last = tokens.lastIndex(where: { $0.isTime || $0.isSeason }) { tokens = tokens[(last + 1)...] }
        // "Prime Angle 2026 Week 11", "No 7".
        if let last = tokens.indices.last(where: { $0 > tokens.startIndex && tokens[$0].isNumber && counted.contains(tokens[$0 - 1].plain) }) { tokens = tokens[(last + 1)...] }
        // "Pay Per View 1 Boxing Marco Dell".
        if isFirst, let last = tokens.dropLast().lastIndex(where: { sports.keys.contains($0.plain) && $0.plain != "sport" }) {
            let fight = combatLabels[tokens[last].plain] != nil
            tokens = tokens[(last + 1)...]
            // Some guides place the event number or Fight Night directly before the first fighter.
            if fight, tokens.prefix(2).map(\.plain) == ["fight", "night"] { tokens = tokens.dropFirst(2) }
            if fight, tokens.first?.isNumber == true { tokens = tokens.dropFirst() }
        }
        // "Harvest bowl clemson".
        if isFirst, let last = tokens.dropLast().lastIndex(where: { $0.plain == "bowl" }) { tokens = tokens[(last + 1)...] }
        while let token = tokens.first {
            let isMark = (token.isRank && tokens.count > 1) || token.isRound || token.text.hasPrefix("#") || token.isNumber && token.plain.count == 4
                || sports.keys.contains(token.plain) || women.contains(token.plain) || (leading.contains(token.plain) && !token.text.contains("&"))
            guard isMark else { break }
            tokens = tokens.dropFirst()
        }
        return tokens.filter { !$0.plain.isEmpty }
    }

    /// The second side without what comes after it: "Mon @ Dec 28 06:30PM ET", "En Español".
    private static func back(_ tokens: [Token]) -> [Token] {
        let tokens = front(Array(tokens.prefix { !$0.isDash && !$0.isTime }))
        let end = tokens.indices.first { at in
            // "T. Ostrand" is a name.
            guard at > 0 else { return false }
            let token = tokens[at], next = at + 1 < tokens.count ? tokens[at + 1] : nil, before = tokens[at - 1]
            return token.isDay || token.isRound || token.isDate || (token.plain == "on" && next.map { $0.isDate || $0.isDay || $0.isNumber } == true) || token.isSeason || token.isOrdinal || token.text.lowercased().hasPrefix("start:")
                // "Texas A&M" is no time of the day.
                || (trailing.contains(token.plain) && !token.text.contains("&")) || (token.plain == "college" && next.map { sports.keys.contains($0.plain) } == true) || Mark.versus.fits(token) || Mark.word.fits(token)
                || (token.isMonth && (next?.isNumber == true || before.isNumber)) || (token.isNumber && next?.isMonth == true)
        }
        return Array(tokens[..<(end ?? tokens.endIndex)])
    }

    private static func isName(_ tokens: [Token], limit: Int) -> Bool {
        (1...limit).contains(tokens.count) && !tokens.contains { notTeams.contains($0.plain) } && tokens.reduce(0) { $0 + $1.plain.count { $0.isLetter } } > 1 && !tokens.allSatisfy { sports.keys.contains($0.plain) }
    }

    // MARK: Words

    private static let bigBash = [
        "ads": "Strikers", "brh": "Heat", "hbh": "Hurricanes", "mlr": "Renegades",
        "mls": "Stars", "prs": "Scorchers", "sys": "Sixers", "syt": "Thunder",
    ]
    private static let individual: Set<LiveSport> = [.fight, .fencing, .badminton, .tableTennis, .squash, .darts, .snooker, .pool, .chess, .golf, .surfing]
    private static let combatLabels = [
        "ufc": "MMA", "mma": "MMA", "pfl": "MMA", "bellator": "MMA",
        "boxing": "BOXING", "boxen": "BOXING", "bkfc": "BOXING", "kickboxing": "KICKBOXING",
        "wrestling": "WRESTLING", "wwe": "WRESTLING", "aew": "WRESTLING", "judo": "JUDO",
        "taekwondo": "TAEKWONDO", "karate": "KARATE",
    ]
    private static let excludesSingles: Set<String> = ["atp", "wta", "doubles", "double", "doppel", "pairs", "team", "teams", "tag", "relay", "football", "softball", "lacrosse", "futsal"]
    private static let tennisCups: Set<String> = ["davis cup", "united cup", "roland garros", "australian open", "french open"]
    private static let tournamentSchedule: Set<String> = ["day", "court", "courts", "wimbledon", "singles", "doubles", "round", "session", "tour", "qualifying"]
    private static let counted: Set<String> = ["no", "event", "game", "match", "round", "week", "day", "matchday", "matchweek", "part"]
    private static let notTeams: Set<String> = [
        "quarterfinal", "quarterfinals", "semifinal", "semifinals", "final", "finals", "finale", "halftime", "episode", "news", "tbd", "tba", "tbc", "winner", "loser",
    ]
    private static let women: Set<String> = ["women", "womens", "ladies", "frauen", "dames", "femenina", "femenino", "feminina", "feminino", "feminine", "wnba", "nwsl", "wsl", "pwhl", "wbbl", "nrlw", "aflw"]
    private static let leading: Set<String> = ["live", "mens", "men", "ice", "field", "big", "am", "pm", "et", "uk", "gmt", "cet", "jnr", "junior", "international", "en", "espanol"]
    private static let trailing: Set<String> = ["live", "hd", "fhd", "uhd", "4k", "en", "et", "uk", "gmt", "am", "pm", "undercard", "backup", "group"]
    /// The other leagues with the names of known teams.
    private static let others: Set<String> = ["afl", "aflw", "nbl", "milb", "futsal", "junior", "u18", "u19", "u20", "u21", "u23", "minor"]
    private static let colleges: Set<String> = ["college", "cfp", "cfb", "fbs", "fcs"]
    private static let leagues: Set<String> = ["nba", "wnba", "nfl", "nhl", "mlb", "mls", "nwsl", "ahl", "pwhl", "ufl", "xfl"]
    /// What two colleges with one name have behind it.
    private static let states: Set<String> = ["OH", "MD", "MN", "CHI"]
    private static let generic: Set<String> = [
        "college", "bowl",
        "champions", "championship", "championships", "world", "copa", "mundial", "conference", "europa", "nations", "test", "super", "regular", "season", "match", "game",
        "of", "the", "de", "la", "day", "new", "on", "sur", "glace", "ball", "action", "friendly", "friendlies", "tour", "women", "one", "major", "national",
    ]
    /// A word here is not in the name of a team.
    private static let past: Set<String> = [
        "hl", "hls", "highlights", "highlight", "classics", "recap", "preview", "review", "rewind", "replay", "postgame", "pregame", "countdown", "features", "feature",
        "show", "magazine", "resumo", "zusammenfassung", "resumen", "compacto", "destaques", "upcoming", "draft", "condensed", "mini", "bitesize", "wrapped", "reairs", "classicos", "clasicos", "ingame", "gameday",
    ]
    private static let pastPairs: Set<String> = ["post game", "pre game", "press conference", "in 30", "in 60", "best games", "best of", "the year", "game break", "next event", "next game", "road to", "greatest games", "grandes jogos"]

    static let sportStarts: WordStarts = {
        var starts = WordStarts()
        for word in sports.keys { starts.add(word) }
        starts.add("ncaa")
        starts.add("pool")
        return starts
    }()

    /// The words that say that a text is about a game, with the sport if they tell it.
    private static let sports: [String: LiveSport?] = {
        var words: [String: LiveSport?] = [:]
        let known: [(LiveSport, String)] = [
            (.basketball, "basketball basket basquet baloncesto kosarka nba wnba gleague fiba euroleague euroliga"),
            (.gridiron, "nfl cfb cfp ufl xfl gridiron"),
            (.soccer, "soccer futbol futebol fusball nogomet voetbal calcio mls laliga bundesliga ligue ligue1 uefa fifa ucl uel conmebol concacaf afcon nwsl wsl efl epl pl fodbold fotboll premier"),
            (.hockey, "hockey ncaah nhl iihf ahl pwhl khl eishockey hokej"),
            (.baseball, "baseball mlb beisbol npb kbo"),
            (.cricket, "cricket ipl wbbl t20 t20i odi psl icc"),
            (.rugby, "rugby nrl nrlw npc"),
            (.volleyball, "volleyball odbojka voleibol volley vnl cev"),
            (.handball, "handball rukomet balonmano ehf"),
            (.tennis, "tennis atp wta tenis"),
            (.fencing, "fencing"),
            (.badminton, "badminton bwf"),
            (.tableTennis, "tabletennis pingpong ittf wtt"),
            (.squash, "squash"),
            (.darts, "darts pdc"),
            (.snooker, "snooker"),
            (.pool, "billiards"),
            (.chess, "chess fide"),
            (.golf, "golf pga lpga"),
            (.surfing, "surfing"),
        ]
        for (sport, names) in known { for name in names.split(separator: " ") { words[String(name)] = .some(sport) } }
        for name in combatLabels.keys { words[name] = .fight }
        // football is two sports, and a cup or a league can be of any.
        for name in "football league liga lig serie premiership prem cup copa coupe pokal playoffs milb afl bbl nbl softball lacrosse sport sports".split(separator: " ") {
            words[String(name)] = .some(nil)
        }
        return words
    }()
}
