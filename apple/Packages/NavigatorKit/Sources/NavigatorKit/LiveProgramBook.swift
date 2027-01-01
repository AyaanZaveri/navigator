import Foundation

// parity: search.live-tv
/// Programs as lines of text, one for each, and where each channel's are.
// days of thousands of channels are too much to keep as values. the text stays
// on disk, and only the lines that somebody asks for become programs.
struct LiveProgramBook: Sendable {
    var data = Data()
    var places: [String: Range<Int>] = [:]

    static let maxOverview = 300

    /// Nil when there is none, or when it is cut short.
    static func open(_ base: URL) -> LiveProgramBook? {
        guard let text = try? String(contentsOf: base.appendingPathExtension("tsv"), encoding: .utf8),
              let data = try? Data(contentsOf: base.appendingPathExtension("txt"), options: .mappedIfSafe) else { return nil }
        var places: [String: Range<Int>] = [:]
        for line in text.split(separator: "\n") {
            let fields = line.split(separator: "\t")
            guard fields.count == 3, let from = Int(fields[1]), let to = Int(fields[2]), from < to, to <= data.count else { continue }
            places[String(fields[0])] = from..<to
        }
        return places.isEmpty ? nil : LiveProgramBook(data: data, places: places)
    }

    /// Each file is whole or not there, and the index goes last. Gives the
    /// book as it is on disk, which takes no memory.
    func save(to base: URL) throws -> LiveProgramBook {
        try FileManager.default.createDirectory(at: base.deletingLastPathComponent(), withIntermediateDirectories: true)
        let text = base.appendingPathExtension("txt"), index = base.appendingPathExtension("tsv")
        try? FileManager.default.removeItem(at: index)
        try data.write(to: text, options: .atomic)
        let rows = places.map { "\($0.key)\t\($0.value.lowerBound)\t\($0.value.upperBound)\n" }
        try Data(rows.joined().utf8).write(to: index, options: .atomic)
        return LiveProgramBook(data: try Data(contentsOf: text, options: .mappedIfSafe), places: places)
    }

    // MARK: Writing

    /// Puts a channel's programs in place of the ones it has.
    mutating func put(_ programs: [LiveProgram], for key: String) {
        let from = data.count
        for program in programs.sorted(by: { $0.start < $1.start }) {
            data.append(contentsOf: Self.line(start: Int(program.start.timeIntervalSince1970), end: Int(program.end.timeIntervalSince1970),
                                              name: program.name, episode: program.episodeTitle ?? "", overview: program.overview ?? "").utf8)
        }
        places[key] = from < data.count ? from..<data.count : nil
    }

    static func line(start: Int, end: Int, name: String, episode: String, overview: String) -> String {
        var overview = overview
        if overview.count > maxOverview {
            let cut = overview.prefix(maxOverview)
            overview = String(cut[..<(cut.lastIndex(of: " ") ?? cut.endIndex)]) + "…"
        }
        return "\(start)\t\(end)\t\(plain(name))\t\(plain(episode))\t\(plain(overview))\n"
    }

    /// On one line, without the character between two fields.
    static func plain(_ text: String) -> String {
        text.utf8.contains { $0 < 0x20 } ? text.split(whereSeparator: \.isWhitespace).joined(separator: " ") : text
    }

    /// Without the text that no channel points to any more.
    func compacted() -> LiveProgramBook {
        guard places.values.reduce(0, { $0 + $1.count }) < data.count else { return self }
        var book = LiveProgramBook()
        for (key, place) in places {
            let from = book.data.count
            book.data.append(data[place])
            book.places[key] = from..<book.data.count
        }
        return book
    }

    // MARK: Reading

    func programs(on key: String, prefix: String = "") -> [LiveProgram] {
        guard let place = places[key] else { return [] }
        return String(decoding: data[place], as: UTF8.self).split(separator: "\n").compactMap { Self.program($0, key: key, prefix: prefix) }
    }

    func airing(on key: String, at date: Date, prefix: String = "") -> LiveProgram? {
        guard let place = places[key] else { return nil }
        return String(decoding: data[place], as: UTF8.self).split(separator: "\n").lazy
            .compactMap { Self.program($0, key: key, prefix: prefix) }.first { $0.isAiring(at: date) }
    }

    private static func program(_ line: Substring, key: String, prefix: String) -> LiveProgram? {
        let fields = line.split(separator: "\t", omittingEmptySubsequences: false)
        guard fields.count == 5, let start = Double(fields[0]).map(Date.init(timeIntervalSince1970:)),
              let end = Double(fields[1]).map(Date.init(timeIntervalSince1970:)) else { return nil }
        return LiveProgram(id: "\(prefix)\(key):\(fields[0])", channelID: key, name: String(fields[2]),
                           episodeTitle: String(fields[3]).nonBlank, overview: String(fields[4]).nonBlank, start: start, end: end)
    }

    // MARK: Search

    /// A program that fits a search.
    struct Match: Sendable {
        /// Where the search is, the best place first.
        enum Rank: Int, Comparable, Sendable {
            case title, titleStart, titleWord, titleWords, episode, overview
            static func < (one: Rank, other: Rank) -> Bool { one.rawValue < other.rawValue }
        }

        let key: String
        let program: LiveProgram
        let rank: Rank
    }

    /// The same as `matches`, on more than one core.
    func search(_ query: LiveQuery, on keys: [String], prefix: String = "", now: Date, until: Date) async -> [Match] {
        await sideBySide(keys) { matches(query, on: $0, prefix: prefix, now: now, until: until) }
    }

    /// The programs that fit and are not over: for each channel what is on,
    /// and the first time of each one that comes later.
    func matches(_ query: LiveQuery, on keys: some Collection<String>, prefix: String = "", now: Date, until: Date) -> [Match] {
        let now = Int(now.timeIntervalSince1970), until = Int(until.timeIntervalSince1970)
        var found: [Match] = []
        data.withUnsafeBytes { bytes in
            for (count, key) in keys.enumerated() {
                if count % 64 == 0, Task.isCancelled { return }
                guard let place = places[key] else { continue }
                var titles: Set<String> = []
                var from = place.lowerBound
                while from < place.upperBound {
                    let to = Self.next(UInt8(ascii: "\n"), in: bytes, from: from, to: place.upperBound)
                    defer { from = to + 1 }
                    // the times come first, and most lines are for another day.
                    guard let end = Self.number(in: bytes, from: from + 11), end > now, let start = Self.number(in: bytes, from: from), start < until else { continue }
                    let name = Self.next(UInt8(ascii: "\t"), in: bytes, from: from + 11, to: to) + 1
                    guard name < to, let rank = Self.rank(query, UnsafeRawBufferPointer(rebasing: bytes[name..<to])),
                          let program = Self.program(Substring(String(decoding: bytes[from..<to], as: UTF8.self)), key: key, prefix: prefix),
                          titles.insert(program.name).inserted else { continue }
                    found.append(Match(key: key, program: program, rank: rank))
                    // four are enough of one channel, so the rest of its lines is not read.
                    if titles.count == 4 { break }
                }
            }
        }
        return found
    }

    // parity: search.leagues
    /// A program with a game of a league.
    struct Game: Sendable {
        let key: String
        let program: LiveProgram
        /// Nil for a live session that does not list the players.
        let game: LiveMatchup?
    }

    private static let live = LiveQuery("live")

    /// Games still on or ahead. With no league, read all sports in one pass.
    // most guides leave the league out ("Pistons at Lakers"), so a search for its name does not find them.
    func games(of league: SportsLeague?, on keys: [String], prefix: String = "", now: Date, until: Date, year: Int) async -> [Game] {
        await sideBySide(keys) { games(of: league, on: $0, prefix: prefix, now: now, until: until, year: year) }
    }

    private func games(of league: SportsLeague?, on keys: ArraySlice<String>, prefix: String, now: Date, until: Date, year: Int) -> [Game] {
        let now = Int(now.timeIntervalSince1970), until = Int(until.timeIntervalSince1970)
        var found: [Game] = [], known: [String: LiveMatchup?] = [:]
        data.withUnsafeBytes { bytes in
            for (count, key) in keys.enumerated() {
                if count % 64 == 0, Task.isCancelled { return }
                guard let place = places[key] else { continue }
                var from = place.lowerBound
                while from < place.upperBound {
                    let to = Self.next(UInt8(ascii: "\n"), in: bytes, from: from, to: place.upperBound)
                    defer { from = to + 1 }
                    guard let end = Self.number(in: bytes, from: from + 11), end > now, let start = Self.number(in: bytes, from: from), start < until else { continue }
                    let name = Self.next(UInt8(ascii: "\t"), in: bytes, from: from + 11, to: to) + 1
                    guard name < to else { continue }
                    let title = Self.next(UInt8(ascii: "\t"), in: bytes, from: name, to: to), episode = Self.next(UInt8(ascii: "\t"), in: bytes, from: min(title + 1, to), to: to)
                    // reading the two sides of a game takes far longer than this look, and most programs are no game.
                    let header = UnsafeRawBufferPointer(rebasing: bytes[name..<episode])
                    let hasSides = league?.canBe(in: header) ?? LiveMatchup.canBeGame(header)
                    let titled = UnsafeRawBufferPointer(rebasing: bytes[name..<title])
                    // Tournament sessions sometimes list only the day or court. Check for a live mark,
                    // including the raised lettering that starts with 0xE1, before decoding the row.
                    let session = league?.hasSessions != false && end - start >= 90 * 60
                    guard hasSides || (league?.names.contains(where: { $0.fit(titled) != nil })
                        ?? (episode + 1 < to && LiveMatchup.sportStarts.fits(in: titled)))
                        || session && (header.contains(0xE1) || Self.live?.fit(header) != nil) else { continue }
                    let text = String(decoding: bytes[name..<to], as: UTF8.self)
                    let game: LiveMatchup?
                    if let old = known[text] { game = old } else {
                        // the start and the end change nothing about who plays.
                        let program = Self.program(Substring(String(decoding: bytes[from..<to], as: UTF8.self)), key: key, prefix: prefix)
                        let matchup = program.flatMap { LiveMatchup.read($0, year: year) { LiveMatchup($0, isFeed: $1, year: year) } }
                        game = matchup.flatMap { (league?.has($0) ?? ($0.sport != nil)) ? $0 : nil }
                        known[text] = .some(game)
                    }
                    guard game != nil || session,
                          let program = Self.program(Substring(String(decoding: bytes[from..<to], as: UTF8.self)), key: key, prefix: prefix),
                          game != nil || (league?.isSession(program, year: year) ?? (program.sessionSport(year: year) != nil)) else { continue }
                    found.append(Game(key: key, program: program, game: game))
                }
            }
        }
        return found
    }

    /// Where the search is in "title, sub-title, overview", with a tab between them.
    private static func rank(_ query: LiveQuery, _ text: UnsafeRawBufferPointer) -> Match.Rank? {
        let title = next(UInt8(ascii: "\t"), in: text, from: 0, to: text.count), episode = next(UInt8(ascii: "\t"), in: text, from: min(title + 1, text.count), to: text.count)
        // one look at the whole line tells for nearly all of them that it is not there.
        guard query.fit(query.isShort ? UnsafeRawBufferPointer(rebasing: text[..<episode]) : text) != nil else { return nil }
        switch query.fit(UnsafeRawBufferPointer(rebasing: text[..<title])) {
        case .exact: return .title
        case .start: return .titleStart
        case .word: return .titleWord
        case .scattered, .inside: return .titleWords
        case nil: break
        }
        return query.fit(UnsafeRawBufferPointer(rebasing: text[..<episode])) != nil ? .episode : .overview
    }

    /// Where a byte is next, or the end.
    private static func next(_ byte: UInt8, in bytes: UnsafeRawBufferPointer, from: Int, to: Int) -> Int {
        guard from < to, let base = bytes.baseAddress, let found = memchr(base + from, Int32(byte), to - from) else { return to }
        return UnsafeRawPointer(found) - base
    }

    /// Ten digits: seconds since 1970, from 2001 to 2286.
    private static func number(in bytes: UnsafeRawBufferPointer, from: Int) -> Int? {
        guard from + 10 < bytes.count else { return nil }
        var value = 0
        for at in from..<(from + 10) {
            guard (48...57).contains(bytes[at]) else { return nil }
            value = value * 10 + Int(bytes[at]) - 48
        }
        return value
    }
}
