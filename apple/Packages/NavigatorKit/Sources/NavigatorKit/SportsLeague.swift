import Foundation

// parity: search.leagues
/// A sport, league or cup that people search for by name.
public struct SportsLeague: Identifiable, Hashable, Sendable {
    /// Such as "NBA".
    public let id: String
    /// "Premier League".
    public let name: String
    /// Its logo, for light and for dark mode. Nil when it has none.
    public let icon: Logo?
    public let darkIcon: Logo?
    /// A local outline icon for a sport or competition without a logo.
    public let sportIcon: Lucide?
    let sport: LiveSport
    /// A whole sport includes all competitions, including women's events.
    let wholeSport: Bool
    /// The team list for a specific league, if it has one.
    let teams: String?
    /// Every name of it, as a guide can write it.
    let names: [LiveQuery]

    public static func == (one: SportsLeague, other: SportsLeague) -> Bool { one.id == other.id }
    public func hash(into hasher: inout Hasher) { hasher.combine(id) }

    /// A square picture on the web, with a logo of any shape in its middle.
    public struct Logo: Hashable, Sendable {
        public let url: URL
        public let monochrome: Bool
        /// The part of the picture that the logo fills.
        let width: Double
        let height: Double

        init?(_ address: String, fills part: String) {
            monochrome = part.hasSuffix(" mono")
            let dimensions = monochrome ? part.dropLast(5) : part[...]
            let parts = dimensions.split(separator: "x").compactMap { Double($0) }
            guard let url = URL(string: address), parts.count == 2 else { return nil }
            (self.url, width, height) = (url, parts[0] / 100, parts[1] / 100)
        }

        /// The size of the logo itself beside a name, and the side of its whole picture.
        // a narrow logo is as high as it may be, and a wide one is lower, so that all look equally large.
        public func size(tallest: Double) -> (width: Double, height: Double, side: Double) {
            let shape = width / height, tall = min(tallest, tallest * 0.875 / shape.squareRoot())
            return (tall * shape, tall, tall / height)
        }
    }

    static let all = rows()

    /// Also used when a competition's logo is unavailable in the current theme.
    public var fallbackIcon: Lucide { sportIcon ?? Self.icons[sport] ?? .trophy }

    fileprivate static let icons = Dictionary(uniqueKeysWithValues: all.filter { $0.league.wholeSport }.compactMap { league, _ in
        league.sportIcon.map { (league.sport, $0) }
    })

    private static func rows() -> [(league: SportsLeague, keys: Set<String>)] {
        let text = SportsTeams.bundle.url(forResource: "SportsLeagues", withExtension: "tsv").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""
        return text.split(separator: "\n").filter { !$0.hasPrefix("#") }.compactMap { line in
            let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            guard fields.count == 6 || (fields.count == 9 && fields[3] != "*"),
                  let sport = LiveSport(rawValue: fields[2]) else { return nil }
            let names = fields[4].split(separator: "|").map(String.init)
            let icon = fields.count == 9 ? Logo(fields[5], fills: fields[7]) : nil
            let darkIcon = fields.count == 9 ? Logo(fields[6], fills: fields[8]) : nil
            let wholeSport = fields[3] == "*"
            let sportIcon = fields.count == 6 ? Lucide(rawValue: fields[5]) : nil
            let league = SportsLeague(id: fields[0], name: fields[1], icon: icon, darkIcon: darkIcon, sportIcon: sportIcon, sport: sport, wholeSport: wholeSport,
                                      teams: ["-", "*"].contains(fields[3]) ? nil : fields[3], names: names.compactMap(LiveQuery.init))
            return (league, Set(names.map(SportsTeams.key)))
        }
    }

    /// The words that say no more than that the viewer wants its games: "nba games tonight".
    private static let extra: Set<String> = ["game", "games", "match", "matches", "live", "today", "tonight", "tomorrow", "schedule", "scores"]

    /// The league that the viewer typed. "nba tv" is a channel, and "nba 2k" is none.
    public static func named(_ term: String) -> SportsLeague? {
        var words = LiveQuery.words(term).map { String(decoding: $0, as: UTF16.self) }
        while words.count > 1, let last = words.last, extra.contains(last) { words.removeLast() }
        if words.first == "live" { words.removeFirst() }
        let key = words.joined()
        return key.isEmpty ? nil : all.first { $0.keys.contains(key) }?.league
    }

    // MARK: Games

    // parity: search.leagues
    var hasSessions: Bool { sport == .tennis || sport == .cricket }

    /// A live session of this league or sport.
    func isSession(_ program: LiveProgram, year: Int) -> Bool {
        guard hasSessions, program.sessionSport(year: year) == sport else { return false }
        return wholeSport || isNamed(in: [program.name, program.episodeTitle].compactMap { $0 }.joined(separator: ": "))
    }

    /// The text says that its game is one of this league.
    func isNamed(in text: String) -> Bool {
        guard names.contains(where: { $0.isWhole(in: text) }) else { return false }
        // "Women's Big Bash League" contains the entire name of the men's competition.
        if id == "BBL" { return !Self.womensBigBash(text) }
        if id == "NRL" { return !text.contains(/(?i)\bnrl\s+women['’]?s?\b/) }
        return true
    }

    private static func womensBigBash(_ text: String) -> Bool {
        text.contains(/(?i)\bwbbl\b|\bwomen['’]?s?\s+big bash\b/)
    }

    /// Check the sport and any known team list. A competition without a list also needs its name in the guide.
    func has(_ game: LiveMatchup) -> Bool {
        if wholeSport { return game.sport == sport }
        if let known = game.sport, known != sport { return false }
        guard let teams else {
            if id == "UCL" || id == "UEL" { return !game.isWomen }
            return game.sport == sport
        }
        guard let one = game.first.team, let other = game.second.team, one.league == teams, other.league == teams else { return false }
        // a college has a team in each sport, so the text has to say which one plays.
        return one.isCollege ? game.sport == sport : game.isWomen == one.isWomen
    }

    /// A discipline can also have its own promotions within a broader sport.
    fileprivate var competitions: [SportsLeague] {
        let ids: Set<String>
        switch id {
        case "MMA": ids = ["UFC", "PFL", "BELLATOR"]
        case "BOXING": ids = ["BKFC"]
        default:
            guard wholeSport else { return [] }
            return Self.all.map(\.league).filter { !$0.wholeSport && $0.sport == sport }
        }
        return Self.all.map(\.league).filter { ids.contains($0.id) }
    }

    // Both Big Bash competitions use the same franchise marks. A grouped broadcast
    // can be represented by a channel that omitted the name of the league.
    private func bigBash(_ game: LiveMatchup) -> Bool {
        id == (game.isWomen ? "WBBL" : "BBL") && game.first.team?.league == "BBL" && game.second.team?.league == "BBL"
    }

    /// A named tournament takes precedence over the teams' usual league.
    fileprivate func competition(for hit: LiveSearchHit, among leagues: [SportsLeague]) -> SportsLeague {
        let game = hit.channel.game?.matchup
        let text = hit.program.map { [$0.name, $0.episodeTitle].compactMap { $0 }.joined(separator: ": ") } ?? hit.channel.serverName
        if let named = leagues.first(where: { league in
            (game.map(league.has) ?? league.hasSessions) && league.isNamed(in: text)
        }) { return named }
        guard let game, sport != .soccer || !Self.isCup(text) else { return self }
        return leagues.first { $0.bigBash(game) || ($0.teams != nil && $0.has(game)) } ?? self
    }

    /// A quick look at a text that can stand between two sides, before the slow reading of both.
    // reading the sides of every program takes four times as long.
    func canBe(in text: UnsafeRawBufferPointer) -> Bool {
        LiveMatchup.canBeGame(text) && teams.flatMap { SportsTeams.shared.starts[$0] }?.fits(in: text, minimum: 2) != false
    }

    /// The words of the cups that two clubs of one league can also meet in: "FA Cup: Everton v Brentford".
    private static let cups: Set<String> = ["cup", "copa", "coupe", "coppa", "pokal", "taca", "supercup", "supercopa", "supercoppa", "trophy", "champions", "europa", "conference", "friendly", "friendlies"]

    static func isCup(_ text: String) -> Bool { LiveQuery.words(text).contains { cups.contains(String(decoding: $0, as: UTF16.self)) } }

    /// The games of this league, from texts that each have a game. One text can say what the others
    /// leave out: that the clubs meet in the Champions League, or that this is no game of the league.
    func games(among texts: [(text: String, game: LiveMatchup)]) -> Set<String> {
        if wholeSport { return Set(texts.compactMap { has($0.game) ? $0.game.key : nil }) }
        let included = competitions
        var named: Set<String> = [], others: Set<String> = [], all: Set<String> = []
        for (text, game) in texts where has(game) {
            all.insert(game.key)
            if bigBash(game) || isNamed(in: text) || included.contains(where: { $0.isNamed(in: text) }) {
                named.insert(game.key)
            } else if sport == .soccer, Self.isCup(text) { others.insert(game.key) }
        }
        return teams == nil ? named : all.subtracting(others.subtracting(named))
    }
}

// parity: search.live-games
extension LiveSearchHit {
    /// For individual matches and sessions, where there are no team crests.
    public var sportIcon: Lucide? {
        if let game = channel.game { return game.matchup.sport.flatMap { SportsLeague.icons[$0] } ?? .trophy }
        guard let program, program.isMarkedLive else { return nil }
        let year = Calendar.current.component(.year, from: program.start)
        return program.sessionSport(year: year).flatMap { SportsLeague.icons[$0] }
    }
}

/// The games of a sport or league, with live games first.
public struct LiveLeagueGames: Equatable, Sendable {
    public let league: SportsLeague
    /// One for each game.
    public let hits: [LiveSearchHit]

    // parity: search.leagues
    /// Each game appears under its competition, or under the sport when the competition is unknown.
    public struct Section: Equatable, Sendable, Identifiable {
        public let league: SportsLeague
        public let hits: [LiveSearchHit]
        public var id: String { league.id }
    }
    public let sections: [Section]

    /// Nil when no game is on or comes before the end of tomorrow.
    init?(_ league: SportsLeague, in results: LiveSearchResults, now: Date) {
        var showings: [String: [Showing]] = [:]
        for hit in results.airing + results.later + results.channels {
            guard let game = hit.channel.game else { continue }
            showings[game.matchup.key, default: []].append(Showing(hit: hit, game: game, start: hit.program?.start ?? game.start ?? game.day, now: now))
        }
        var found: [(showing: Showing, proof: Proof)] = []
        // two teams rarely meet twice in two days, and the other showings are replays, which most guides do not mark.
        for (key, all) in showings {
            // the minutes before a game can be a program of their own, so only a long one makes the next ones replays.
            let first = all.filter { $0.minutes >= 60 }.compactMap(\.start).min()
            let isOver = results.overGames.contains(key)
            let known = all.map { showing in (showing, league.proof(of: showing, isFirst: !isOver && first.map { showing.time.timeIntervalSince($0) < 4 * 3600 } ?? true)) }.filter { $0.1 > .none }
                .sorted { ($0.1.rawValue, $1.0.time, $1.0.id) > ($1.1.rawValue, $0.0.time, $0.0.id) }
            guard let best = known.first else { continue }
            found.append(best)
            // in baseball they do.
            for next in known.dropFirst() where next.1 == .live && !found.contains(where: { $0.showing.game.matchup.key == best.0.game.matchup.key && abs($0.showing.time.timeIntervalSince(next.0.time)) < 15 * 3600 }) {
                found.append(next)
            }
        }
        var rows = found.map { (hit: $0.showing.hit, time: $0.showing.time, proof: $0.proof) }
        if league.hasSessions {
            // Prefer the named match to a generic listing for the same session.
            for hit in results.airing + results.later where hit.channel.game == nil && !hit.isRecap {
                guard let program = hit.program, !rows.contains(where: { program.sameSession(as: $0.hit.program) }) else { continue }
                rows.append((hit, program.start, .live))
            }
        }
        guard !rows.isEmpty else { return nil }
        self.league = league
        // The title breaks ties so that rows keep their places as the guide loads.
        func order(_ row: (hit: LiveSearchHit, time: Date, proof: Proof)) -> (Int, Date, String) {
            (row.time > now ? 2 : row.proof > .station ? 0 : 1, row.time, row.hit.title ?? "")
        }
        rows.sort { order($0) < order($1) }
        hits = rows.map(\.hit)
        let leagues = league.competitions
        guard !leagues.isEmpty else {
            sections = [Section(league: league, hits: hits)]
            return
        }
        // Keep the guide order within each section. Sections with games on now lead, then use the registry order.
        let groups = Dictionary(grouping: rows) { league.competition(for: $0.hit, among: leagues) }
        var live: [Section] = [], upcoming: [Section] = []
        for heading in leagues + [league] {
            guard let group = groups[heading], let first = group.first else { continue }
            let section = Section(league: heading, hits: group.map(\.hit))
            if first.time <= now { live.append(section) } else { upcoming.append(section) }
        }
        sections = live + upcoming
    }

    /// How sure it is that a showing is the game itself.
    enum Proof: Int, Comparable {
        case none, station, many, live
        static func < (one: Proof, other: Proof) -> Bool { one.rawValue < other.rawValue }
    }

    /// One time that a game is on.
    struct Showing {
        let hit: LiveSearchHit
        let game: LiveGame
        /// Nil for a feed that does not say.
        let start: Date?
        let time: Date

        init(hit: LiveSearchHit, game: LiveGame, start: Date?, now: Date) {
            (self.hit, self.game, self.start) = (hit, game, start)
            // a feed without a clock is for a game of today.
            time = start ?? now
        }

        var id: String { hit.id }
        /// Zero for a feed, which is there all day.
        var minutes: Double { hit.program.map { $0.end.timeIntervalSince($0.start) / 60 } ?? 0 }
    }

    /// The same game at the same time.
    func has(_ hit: LiveSearchHit) -> Bool {
        guard let game = hit.channel.game else {
            guard league.hasSessions, let program = hit.program, program.isMarkedLive else { return false }
            return hits.contains { program.sameSession(as: $0.program) }
        }
        return hits.contains { own in
            guard own.channel.game?.matchup.key == game.matchup.key else { return false }
            guard let start = hit.program?.start ?? game.start, let known = own.program?.start ?? own.channel.game?.start else { return true }
            return abs(start.timeIntervalSince(known)) < 4 * 3600
        }
    }
}

extension SportsLeague {
    /// Where its games are played: the clock there, the hours in which they start, and the countries whose channels
    /// have them live. A channel far away can show last night's game as if it were on.
    private var home: (zone: String, hours: Range<Double>, countries: Set<String>?) {
        switch id {
        case "NBA", "WNBA", "NFL", "NHL", "MLB", "MLS", "NCAAF", "NCAAB", "NCAAH", "GLEAGUE": ("America/New_York", 9..<23, ["us", "ca"])
        case "IPL": ("Asia/Kolkata", 13..<22, nil)
        default: ("Europe/Paris", 11.5..<22.5, nil)
        }
    }

    /// A live mark is the best sign. Without one, it is the first showing, it is long, it starts when games start, and
    /// it is on many channels or on a feed made for it. One station of its own country counts too, since a local
    /// station often has a game alone.
    func proof(of showing: LiveLeagueGames.Showing, isFirst: Bool) -> LiveLeagueGames.Proof {
        guard !showing.hit.isRecap else { return .none }
        if showing.game.isLive { return .live }
        guard isFirst else { return .none }
        // A sport spans time zones. Use a known league's local rules when both teams belong to it.
        if wholeSport || (teams == nil && id != "UCL" && id != "UEL") {
            let game = showing.game.matchup
            if let league = Self.all.first(where: { $0.league.teams != nil && $0.league.has(game) })?.league {
                return league.proof(of: showing, isFirst: true)
            }
            let channels = showing.game.channels
            if showing.hit.program == nil { return showing.start != nil || channels.count > 1 ? .many : .none }
            guard showing.minutes >= 90 else { return .none }
            return channels.count > 2 || channels.contains(where: { $0.identity.hasPrefix("id:") }) ? .many : .none
        }
        let channels = showing.game.channels, isCollege = teams == "NCAA"
        guard let program = showing.hit.program else {
            // a college game often has one feed and no station. a league of pros has more, and one alone is an old game.
            return isCollege || channels.count > 1 ? .many : .none
        }
        guard showing.minutes >= 90, let zone = TimeZone(identifier: home.zone) else { return .none }
        let seconds = (program.start.timeIntervalSince1970 + Double(zone.secondsFromGMT(for: program.start))).truncatingRemainder(dividingBy: 86400)
        guard home.hours.contains(seconds / 3600) else { return .none }
        if channels.contains(where: { $0.identity.hasPrefix("id:") }) { return .many }
        let countries = Set(channels.compactMap { ChannelIdentity.names(of: $0.identity)?.country })
        guard home.countries.map({ !$0.isDisjoint(with: countries) }) ?? true else { return .none }
        if channels.count > 2 { return .many }
        // the stations of colleges fill the day with old games.
        return home.countries != nil && !isCollege ? .station : .none
    }
}

extension LiveProgram {
    /// A long live broadcast can cover several matches without naming the players.
    func sessionSport(year: Int) -> LiveSport? {
        guard isMarkedLive else { return nil }
        let text = [name, episodeTitle].compactMap { $0 }.joined(separator: ": ")
        guard let sport = LiveMatchup.broadcastSport(text, year: year), sport == .tennis || sport == .cricket else { return nil }
        return sport
    }
}

private extension LiveProgram {
    /// A station can join the same broadcast late. Keep separate courts and later sessions.
    func sameSession(as other: LiveProgram?) -> Bool {
        guard let other, start < other.end, other.start < end else { return false }
        let gap = abs(start.timeIntervalSince(other.start))
        func key(_ program: LiveProgram) -> String {
            let name = SportsTeams.key(program.name + " " + (program.episodeTitle ?? ""))
            if name.contains("unitedcup"), !name.contains("court") { return "unitedcup" }
            if name.contains("bigbashleague") || name.contains("bbl") {
                return name.contains("wbbl") || name.contains("women") ? "wbigbash" : "bigbash"
            }
            return name
        }
        let event = key(self)
        return gap <= (event.hasSuffix("bigbash") ? 90 : 45) * 60 && event == key(other)
    }
}

extension LiveSearchResults {
    /// The rest, without the rows that the league's own part has.
    func without(_ games: LiveLeagueGames) -> LiveSearchResults {
        var left = self
        left.airing.removeAll(where: games.has)
        left.later.removeAll(where: games.has)
        left.channels.removeAll(where: games.has)
        left.ranking?.hits.removeAll(where: games.has)
        return left
    }
}

// parity: search.sports
/// The current guide grouped once, so typing and switching filters never read the guide again.
public struct LiveSports: Sendable {
    public enum Day: CaseIterable, Hashable, Sendable { case all, live, today, tomorrow }

    /// Whole sports with games, in registry order.
    public let sports: [SportsLeague]
    private let groups: [(sport: SportsLeague, league: SportsLeague, rows: [(hit: LiveSearchHit, text: String)])]

    init(in results: LiveSearchResults, now: Date) {
        // The same two countries or colleges can play different sports on the same day.
        let year = Calendar.current.component(.year, from: now)
        func bySport(_ hits: [LiveSearchHit]) -> [LiveSport?: [LiveSearchHit]] {
            Dictionary(grouping: hits) { $0.matchup?.sport ?? $0.program?.sessionSport(year: year) }
        }
        let channels = bySport(results.channels), airing = bySport(results.airing), later = bySport(results.later)
        let games: [LiveLeagueGames] = SportsLeague.all.compactMap { league, _ in
            guard league.wholeSport else { return nil }
            let sport = league.sport
            let rows = LiveSearchResults(channels: channels[sport] ?? [], airing: airing[sport] ?? [], later: later[sport] ?? [], overGames: results.overGames)
            guard !rows.isEmpty else { return nil }
            return LiveLeagueGames(league, in: rows.grouped(now: now), now: now)
        }
        sports = games.map(\.league)
        groups = games.flatMap { game in
            game.sections.map { section in
                let rows = section.hits.map { hit in
                    let teams = hit.channel.game?.sides.compactMap(\.team) ?? []
                    let names = [game.league.name, section.league.name, section.league.id, hit.title, hit.program?.name, hit.program?.episodeTitle]
                    let text = names.compactMap { $0 } + teams.flatMap { [$0.name, $0.code] }
                    return (hit, text.joined(separator: " "))
                }
                return (game.league, section.league, rows)
            }
        }
    }

    /// Keep the competition headings, with the ones that still have live games first.
    public func sections(matching term: String, sport: SportsLeague?, day: Day, now: Date = .now) -> [LiveLeagueGames.Section] {
        let query = LiveQuery(term), named = SportsLeague.named(term)
        let included = named?.competitions ?? []
        let tomorrow = Calendar.current.dateInterval(of: .day, for: now)?.end ?? now.addingTimeInterval(86400)
        let until = LiveSearchIndex.end(from: now)
        var live: [LiveLeagueGames.Section] = [], upcoming: [LiveLeagueGames.Section] = []
        guard query != nil || term.nonBlank == nil else { return [] }
        for group in groups where sport == nil || sport == group.sport {
            if let named, named != group.sport && named != group.league && !included.contains(group.league) { continue }
            var hasLive = false
            let hits = group.rows.compactMap { hit, text -> LiveSearchHit? in
                if let query, named == nil, query.fit(text) == nil, !hit.isGame(of: query) { return nil }
                if let program = hit.program, program.end <= now { return nil }
                let start = hit.program?.start ?? hit.channel.game?.start
                let date = start ?? hit.channel.game?.day ?? now
                // A feed with no start time is a game of today, but may not be on yet.
                let on = start.map { $0 <= now } ?? false
                guard date < until else { return nil }
                switch day {
                case .live: guard on else { return nil }
                case .today: guard date < tomorrow else { return nil }
                case .tomorrow: guard date >= tomorrow else { return nil }
                case .all: break
                }
                hasLive = hasLive || on
                return hit
            }
            guard !hits.isEmpty else { continue }
            let section = LiveLeagueGames.Section(league: group.league, hits: hits)
            if hasLive { live.append(section) } else { upcoming.append(section) }
        }
        return live + upcoming
    }
}
