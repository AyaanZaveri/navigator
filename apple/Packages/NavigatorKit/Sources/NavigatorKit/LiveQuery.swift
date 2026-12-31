// parity: search.live-tv
import Foundation

/// The words a viewer types to find something on live TV, and how well a
/// text fits them.
// a guide is tens of megabytes of text and a search runs at each key. so this
// reads the bytes as they are, and makes no string of a text that does not fit.
struct LiveQuery: Sendable {
    /// How well a text fits, the best first.
    enum Fit: Int, Comparable, Sendable {
        /// The search is the whole text.
        case exact
        /// The text starts with it.
        case start
        /// A later word starts with it.
        case word
        /// Every word of it starts some word of the text.
        case scattered
        /// It is only in the middle of a word.
        case inside

        static func < (one: Fit, other: Fit) -> Bool { one.rawValue < other.rawValue }
    }

    private struct Spelling: Sendable {
        let words: [[UInt16]]
        let joined: [UInt16]
        /// It can go on in the next word: "mp31" is "MP 31".
        let crosses: Bool

        init(_ words: [[UInt16]]) {
            self.words = words
            joined = Array(words.joined())
            // a short one would find too much: "one" is also in "On Edge".
            crosses = words.count > 1 || joined.count >= 6 || joined.contains { (48...57).contains($0) }
        }
    }

    private let spellings: [Spelling]
    /// The teams that this is a whole name of: "spurs" is San Antonio and Tottenham.
    let teams: Set<SportsTeam>
    /// One or two letters: the start of anything. Only names are read for it.
    // nearly every description has a word that starts with "l". two signs of Chinese or Japanese can be a whole word.
    let isShort: Bool

    /// Nil when there is no letter or number to look for.
    init?(_ term: String) {
        let words = Self.words(term)
        guard !words.isEmpty else { return nil }
        spellings = [Spelling(words)] + (Self.other(words).map { [Spelling($0)] } ?? [])
        teams = Set(spellings.flatMap { SportsTeams.shared.named(String(decoding: $0.joined, as: UTF16.self)) })
        isShort = spellings.allSatisfy { $0.joined.count < 3 && $0.joined.allSatisfy { $0 < Self.plain.count } }
    }

    // guides write the long form and fans type the short one.
    private static let short: [String: String] = [
        "f1": "formula 1", "epl": "premier league", "ucl": "champions league", "uel": "europa league", "mnf": "monday night football",
        "snf": "sunday night football", "tnf": "thursday night football", "psg": "paris saint germain", "utd": "united", "barca": "barcelona",
    ]
    private static let long = short.mapValues(words)

    /// The search with its short names written out, when it has any.
    private static func other(_ words: [[UInt16]]) -> [[UInt16]]? {
        let texts = words.map { String(decoding: $0, as: UTF16.self) }
        var other = zip(words, texts).flatMap { long[$1] ?? [$0] }
        // "man" is a word of its own too, but not before these.
        if texts.first == "man", texts.count > 1, ["utd", "united", "city"].contains(texts[1]) { other[0] = Array("manchester".utf16) }
        return other == words ? nil : other
    }

    static func words(_ text: String) -> [[UInt16]] {
        var words: [[UInt16]] = [[]]
        Array(text.utf8).withUnsafeBytes { bytes in
            var at = 0
            while at < bytes.count {
                let (letter, next) = letter(bytes, at, plain)
                if letter == 0 { if words.last?.isEmpty == false { words.append([]) } } else { words[words.count - 1].append(letter) }
                at = next
            }
        }
        return words.filter { !$0.isEmpty }
    }

    /// One letter more, less or different: "takers" and "lakers". Not when one is the start of the other, as "laker" is.
    static func isOneLetterOff(_ one: [UInt16], _ other: [UInt16]) -> Bool {
        let short = min(one.count, other.count), long = max(one.count, other.count)
        let start = zip(one, other).prefix { $0 == $1 }.count
        guard long - short <= 1, start < short else { return false }
        return start + zip(one.reversed(), other.reversed()).prefix { $0 == $1 }.count >= long - 1
    }

    // MARK: Fit

    func fit(_ text: String, inside: Bool = false) -> Fit? {
        var text = text
        return text.withUTF8 { fit(UnsafeRawBufferPointer($0), inside: inside) }
    }

    /// `inside` also takes a search of four letters or more from the middle of a word.
    func fit(_ text: UnsafeRawBufferPointer, inside: Bool = false) -> Fit? {
        let plain = Self.plain
        var at = 0, isFirst = true, wasLetter = false
        // a bit for each word of the two spellings. an array would be made for every line of a guide.
        var found = (UInt64(0), UInt64(0))
        while at < text.count {
            let (letter, next) = Self.letter(text, at, plain)
            if letter != 0, !wasLetter {
                for index in spellings.indices {
                    let spelling = spellings[index]
                    if letter == spelling.joined[0], let end = Self.end(of: spelling.joined, in: text, from: at, crosses: spelling.crosses, plain) {
                        guard isFirst else { return .word }
                        return Self.isOver(text, from: end, plain) ? .exact : .start
                    }
                    guard spelling.words.count > 1 else { continue }
                    for word in 0..<min(64, spelling.words.count)
                    where letter == spelling.words[word][0] && Self.end(of: spelling.words[word], in: text, from: at, crosses: false, plain) != nil {
                        if index == 0 { found.0 |= 1 << word } else { found.1 |= 1 << word }
                    }
                }
                isFirst = false
            }
            wasLetter = letter != 0
            at = next
        }
        if hasAll(found.0, of: 0) || hasAll(found.1, of: 1) { return .scattered }
        return inside && isInside(text, plain) ? .inside : nil
    }

    /// Every word of it is a whole word of the text: "heat" is one in "Miami Heat", and not in "Heatherton".
    func isWhole(in text: String) -> Bool {
        let words = Set(Self.words(text))
        return spellings.contains { $0.words.allSatisfy(words.contains) }
    }

    /// A word of the text is the search without its last "s": "The Naked Spur" for "spurs".
    func hasSingular(in text: String) -> Bool {
        guard let word = spellings.first?.words.first, spellings[0].words.count == 1, word.count > 3, word.last == 115 else { return false }
        return Self.words(text).contains(Array(word.dropLast()))
    }

    /// The viewer typed a team, or two: "red wings", "miami utah". "new" is only a part of New York.
    func isTeam(in teams: SportsTeams = .shared) -> Bool {
        spellings.contains { spelling in
            let words = spelling.words.map { String(decoding: $0, as: UTF16.self) }
            // where a name can end. a short name can be the start of a longer one.
            var ends: Set<Int> = [0]
            for end in words.indices where ends.contains(where: { $0 <= end && teams.hasName(words[$0...end].joined()) }) { ends.insert(end + 1) }
            return ends.contains(words.count)
        }
    }

    /// The viewer typed more than one word.
    var hasWords: Bool { spellings.contains { $0.words.count > 1 } }

    /// The teams with this name that have a shorter one, and the search for that: "florida gators" is "Florida" in "Arkansas vs. Florida".
    func shorter(in teams: SportsTeams = .shared) -> [(team: SportsTeam, query: LiveQuery)] {
        guard hasWords else { return [] }
        var seen: Set<SportsTeam> = []
        return spellings.flatMap { teams.named(String(decoding: $0.joined, as: UTF16.self)) }.compactMap { team in
            guard seen.insert(team).inserted, fit(team.short) == nil else { return nil }
            return LiveQuery(team.short).map { (team, $0) }
        }
    }

    private func hasAll(_ found: UInt64, of index: Int) -> Bool { found != 0 && found.nonzeroBitCount == min(64, spellings[index].words.count) }

    private func isInside(_ text: UnsafeRawBufferPointer, _ plain: [UInt16]) -> Bool {
        guard let joined = spellings.first?.joined, joined.count >= 4 else { return false }
        var at = 0
        while at < text.count {
            if Self.end(of: joined, in: text, from: at, crosses: false, plain) != nil { return true }
            at = Self.letter(text, at, plain).next
        }
        return false
    }

    /// Where the letters end, when the text has them here.
    @inline(__always)
    private static func end(of letters: [UInt16], in text: UnsafeRawBufferPointer, from: Int, crosses: Bool, _ plain: [UInt16]) -> Int? {
        var at = from
        for wanted in letters {
            while true {
                guard at < text.count else { return nil }
                let (letter, next) = letter(text, at, plain)
                at = next
                if letter == wanted { break }
                guard letter == 0, crosses else { return nil }
            }
        }
        return at
    }

    private static func isOver(_ text: UnsafeRawBufferPointer, from: Int, _ plain: [UInt16]) -> Bool {
        var at = from
        while at < text.count {
            let (letter, next) = letter(text, at, plain)
            // VORN+ is not VORN.
            if letter != 0 || text[at] == UInt8(ascii: "+") { return false }
            at = next
        }
        return true
    }

    // MARK: Letters

    /// The letter or number at a place as a small one without its mark, and
    /// where the next one starts. 0 is anything else.
    @inline(__always)
    private static func letter(_ text: UnsafeRawBufferPointer, _ at: Int, _ plain: [UInt16]) -> (letter: UInt16, next: Int) {
        let first = text[at]
        if first < 0x80 { return (plain[Int(first)], at + 1) }
        let length = first >= 0xF0 ? 4 : first >= 0xE0 ? 3 : first >= 0xC0 ? 2 : 1
        guard length > 1, at + length <= text.count else { return (0, at + 1) }
        var code = UInt32(first) & (0xFF >> UInt32(length + 1))
        for next in 1..<length { code = code << 6 | UInt32(text[at + next] & 0x3F) }
        if code < UInt32(plain.count) { return (plain[Int(code)], at + length) }
        // dashes, curly quotes, dots and arrows.
        if (0x2000...0x2BFF).contains(code) || (0x3000...0x303F).contains(code) || code > 0xFFFF { return (0, at + length) }
        return (UInt16(code), at + length)
    }

    /// Latin, Greek and Cyrillic. The other scripts have no small letters.
    private static let plain: [UInt16] = (0..<0x530).map { code in
        guard let scalar = Unicode.Scalar(UInt32(code)), scalar.properties.isAlphabetic || scalar.properties.numericType == .decimal else { return 0 }
        // these are letters of their own, but a keyboard without them writes the plain one.
        if let other = ["ø": "o", "ł": "l", "đ": "d", "ß": "s", "æ": "a", "œ": "o", "ı": "i"][String(scalar).lowercased()] { return other.utf16.first ?? 0 }
        return String(scalar).folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil).utf16.first ?? 0
    }
}
