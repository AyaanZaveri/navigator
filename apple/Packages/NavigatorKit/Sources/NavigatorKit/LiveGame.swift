import Foundation

// parity: search.live-games
/// A game, a match or a fight, with every channel that has it. It goes with
/// its first channel (`LiveChannel.game`), so a viewer opens a game and not a
/// station, and changes the channel in the player.
public struct LiveGame: Hashable, Sendable {
    /// One side, as its art shows it.
    public struct Side: Hashable, Sendable {
        public let name: String
        /// Nil for a side that the app has no colors for.
        public let team: SportsTeam?
    }

    /// "Pistons at Lakers".
    public let title: String
    public let sides: [Side]
    /// The one to open first is first.
    public let channels: [LiveChannel]
    /// When a feed for this one game says that it starts, as the provider wrote it: "10pm".
    // the time zone is the provider's, so it cannot be turned into a time of the viewer.
    public let clock: String?
    /// The day of the feed, when it is not today.
    public let day: Date?
    /// The same as a time of the viewer, when the feed says of which country its clock is: "7:00PM ET".
    public let start: Date?
    /// A guide says that it is no replay: "Los Angeles Lakers @ Memphis Grizzlies ᴸᶦᵛᵉ".
    let isLive: Bool
    /// The middle of its program.
    let middle: Date?
    let matchup: LiveMatchup

    init(_ matchup: LiveMatchup, channels: [LiveChannel], program: LiveProgram? = nil, clock: String? = nil, day: Date? = nil, start: Date? = nil, isLive: Bool = false) {
        title = matchup.title
        sides = [matchup.first, matchup.second].map { Side(name: $0.name, team: $0.team) }
        middle = program.map { $0.start.addingTimeInterval($0.end.timeIntervalSince($0.start) / 2) }
        (self.matchup, self.channels, self.clock, self.day, self.start, self.isLive) = (matchup, channels, clock, day, start, isLive)
    }

    /// Whether a program on one of its channels is this game, and not the show before or after it.
    // channels start and end a game at different times, but most have it on in the middle. one that gives it less time,
    // or cuts it into parts, still has the teams in its words.
    public func isShown(by program: LiveProgram) -> Bool {
        guard let middle, !program.isAiring(at: middle) else { return true }
        guard LiveEventName.notice(program.name) == nil else { return false }
        let year = Calendar.current.component(.year, from: program.start)
        return LiveMatchup.read(program, year: year) { LiveMatchup($0, isFeed: $1, year: year) }?.isSame(as: matchup) == true
    }

    /// One of its sides is a team that the viewer typed, by any of its names.
    func hasTeam(_ query: LiveQuery) -> Bool {
        sides.contains { query.fit($0.name) != nil || $0.team.map { query.fit($0.name) != nil || query.teams.contains($0) } == true }
    }

    /// The viewer can choose where to watch it.
    public var isOnSeveral: Bool { channels.count > 1 }
}

extension LiveProgram {
    var isMarkedLive: Bool {
        name.contains(/(?i)ᴸᶦᵛᵉ|\blive\b/) || episodeTitle?.contains(/(?i)ᴸᶦᵛᵉ|\blive\b/) == true
    }
}

extension LiveChannel {
    /// What it is called in a list: the game that it stands for, or its own name.
    public var rowName: String { game?.title ?? name }

    /// The channel itself, without a game.
    public var station: LiveChannel { game?.channels.first ?? self }

    /// Its name beside a game's title. A feed for the game has the game in its name again: "NHL 11: 10pm Red Wings @ Kings".
    public var feedName: String {
        func trimmed(_ text: some StringProtocol) -> String { text.trimmingCharacters(in: CharacterSet(charactersIn: " |:-")) }
        // "MAPLE+ 10 :" is waiting for the name of its next event.
        let whole = trimmed(name).nonBlank ?? name
        guard let game = name.firstRange(of: #/(?i) (?:vs?\.?|@|at) /#) else { return whole }
        let marks = name.ranges(of: /\s*\||:\s+/)
        guard let mark = marks.last(where: { $0.upperBound <= game.lowerBound }) else { return whole }
        var feed = trimmed(name[..<mark.lowerBound])
        // "CA (MAPLE+ 036) | NCAA Men`s Basketball: Utah State vs Vanderbilt". the number says which feed it is, and the crests say the sport.
        while let bar = feed.lastIndex(of: "|"), !feed[bar...].contains(where: \.isNumber), feed[..<bar].contains(where: \.isNumber) { feed = trimmed(feed[..<bar]) }
        // "Next | Bucks vs. Bulls | 30-12-2026 | ES: SOCCER PPV 3" has its own name at the end.
        guard feed.isEmpty || ["next", "live", "end"].contains(feed.lowercased()) else { return feed }
        guard let last = marks.last(where: { name[$0].contains("|") }), last.lowerBound > game.upperBound else { return whole }
        return trimmed(name[last.upperBound...]).nonBlank ?? whole
    }

    /// The version of each channel of a game to open. The viewer's own choice for a channel holds here too.
    public func gameVersions(chosen: (LiveChannel) -> String?) -> [LiveChannel] {
        (game?.channels ?? []).map { channel in
            let choice = chosen(channel)
            return channel.versions.first { $0.id == choice } ?? channel.bestFirst[0]
        }
    }
}

extension LiveSearchResults {
    /// The same with one row for each game, in the place of its first channel.
    // the parts stay apart: a channel that starts the game in an hour does not show it now.
    public func grouped(now: Date = .now, home: Locale = .current) -> LiveSearchResults {
        let query = LiveQuery(term), dates = LiveEventName(now: now)
        var airing: [Entry] = [], later: [Entry] = [], channels: [Entry] = []

        for hit in self.airing where hit.notice == nil { Self.add(hit, hit.matchup, to: &airing) }
        for hit in self.later { Self.add(hit, hit.matchup, to: &later) }
        // a note such as "Next Game: Pistons @ Warriors" is not on now. its channel is one for that game.
        for hit in self.channels + self.airing.filter({ $0.notice != nil }).map(\.asFeed) {
            // "NordNet - Lakers" with the game that the viewer looks for.
            if let game = hit.airs, let program = hit.channel.current {
                if let place = airing.firstIndex(where: { $0.has(game, program) }) {
                    airing[place].add(hit, game)
                    // the channel that the viewer named keeps its own row too.
                    if !hit.isNamesake { continue }
                } else if !hit.isNamesake, query?.fit(game.title) != nil {
                    Self.add(LiveSearchHit(channel: hit.channel, program: program, matchup: game), game, to: &airing)
                    continue
                }
            }
            if hit.airs == nil, let game = hit.matchup {
                // a provider's feed for one game: "NHL 11: 10pm Red Wings @ Kings".
                let name = hit.notice ?? hit.channel.serverName
                // the channel that the viewer named keeps its own row here too.
                if hit.isNamesake, hit.notice != nil { channels.append(Entry(hits: [LiveSearchHit(channel: hit.channel, isNamesake: true)], matchup: nil)) }
                if let place = airing.firstIndex(where: { $0.has(game, on: name, by: dates) }) { airing[place].add(hit, game); continue }
                if let place = later.firstIndex(where: { $0.has(game, on: name, by: dates) }) { later[place].add(hit, game); continue }
                let day = dates.date(in: name), start = dates.start(in: name)
                if let place = channels.firstIndex(where: { $0.has(game, on: day ?? dates.today, at: start, today: dates.today) }) { channels[place].add(hit, game); continue }
                channels.append(Entry(hits: [hit], matchup: game, day: day, start: start))
                continue
            }
            channels.append(Entry(hits: [hit], matchup: nil))
        }
        func rows(_ entries: [Entry]) -> [LiveSearchHit] {
            let rows = entries.map { $0.row(query, dates, now: now, home: home) }
            // a game that only a description names has the word in its title now, so it is no longer among the last.
            return rows.filter { !$0.isMention } + rows.filter(\.isMention)
        }
        // one feed of a game can say when it started. four hours later the others are silent too.
        channels.removeAll { entry in
            entry.matchup != nil && entry.matchup?.sport != .cricket && entry.hits.contains { $0.airs == nil && dates.start(in: $0.channel.serverName).map { now.timeIntervalSince($0) > 4 * 3600 } == true }
        }
        var all = self
        all.home = home
        (all.airing, all.later, all.channels) = (rows(airing), rows(later), rows(channels))
        all.hasTeamGame = query.map { query in query.hasWords && query.isTeam() && (all.airing + all.later).contains { $0.hasWholeTeam(query) } } == true
        all.ranking = all.ranked(now: now)
        return all
    }

    /// The hits that are one row.
    private struct Entry {
        var hits: [LiveSearchHit]
        var matchup: LiveMatchup?
        /// The day of a feed, in days since 1970. Nil for one that does not say.
        var day: Int?
        /// When its first feed starts.
        var start: Date?

        /// One more channel, and its name for the game when that one tells who the teams are.
        mutating func add(_ hit: LiveSearchHit, _ game: LiveMatchup) {
            hits.append(hit)
            // and "Spurs at Bucks" says more than "Bucks vs Spurs".
            if let own = matchup, game.hasTeams, !own.hasTeams || (game.isAt && !own.isAt) { matchup = game }
        }

        func has(_ other: LiveMatchup) -> Bool { matchup?.isSame(as: other) == true }

        /// The same game at the same time. A replay at night is another row.
        func has(_ other: LiveMatchup, _ program: LiveProgram) -> Bool {
            guard has(other), let own = hits[0].program else { return false }
            // a guide can have the two minutes before a game as a program of their own.
            let gap = min(own.end.timeIntervalSince(own.start), program.end.timeIntervalSince(program.start)) < 1800 ? 900.0 : 0
            return own.start < program.end.addingTimeInterval(gap) && program.start < own.end.addingTimeInterval(gap)
        }

        /// The same game in two feeds.
        // half past four in los angeles is the next day in london, so the date alone would make two rows of it.
        func has(_ other: LiveMatchup, on day: Int, at start: Date?, today: Int) -> Bool {
            guard has(other) else { return false }
            if let own = self.start, let start { return abs(own.timeIntervalSince(start)) <= 4 * 3600 }
            return (self.day ?? today) == day
        }

        /// The game of a feed for one event.
        func has(_ other: LiveMatchup, on name: String, by dates: LiveEventName) -> Bool {
            has(other) && hits[0].program.map { dates.isNear(name, to: $0.start) } == true
        }

        func row(_ query: LiveQuery?, _ dates: LiveEventName, now: Date, home: Locale) -> LiveSearchHit {
            guard let matchup else { return hits[0] }
            var channels: [(channel: LiveChannel, order: [Int])] = [], seen: Set<String> = []
            for hit in hits where seen.insert(hit.channel.identity).inserted {
                var channel = hit.channel
                if hit.notice != nil { channel.current = nil }
                // a station first. a feed for the game can be silent until it starts. and a guide can have one game on forty
                // empty feeds, "MAPLE+ 10" to "MAPLE+ 50", so those are the last ones to try.
                let kind = hit.program == nil && hit.airs == nil ? 1 : channel.identity.hasPrefix("id:") ? 2 : 0
                // the viewer's own channels lead, and of one kind the ones from home with the best picture.
                channels.append((channel, [channel.hasFavorite ? 0 : 1, kind, channel.country(in: home) == nil ? 0 : 1, -(channel.bestFirst.first?.quality.rank ?? 0), channels.count]))
            }
            channels.sort { $0.order.lexicographicallyPrecedes($1.order) }
            // most of those feeds stay empty, and "62 channels" would be 18 and 44 of one kind. a few are enough when there is nothing else.
            let kinds = Dictionary(grouping: channels.filter { $0.order[0] == 1 && $0.order[1] == 2 }) { $0.channel.serverName.filter { !$0.isNumber } }.values.filter { $0.count > 3 }
            let slots = Set(kinds.flatMap { $0.map(\.channel.identity) }), rest = channels.filter { !slots.contains($0.channel.identity) }
            channels = rest.isEmpty ? Array(channels.prefix(3)) : rest
            // the game itself says when it starts, and not the minutes before it.
            var first = (hits[0].isLater ? hits.first { $0.program.map { $0.end.timeIntervalSince($0.start) >= 1800 } == true } : nil) ?? hits[0]
            first.program = first.program.map { program in
                guard first.isLater, let start = start(of: program, by: dates) else { return program }
                var moved = program
                (moved.start, moved.end) = (start, program.end.addingTimeInterval(start.timeIntervalSince(program.start)))
                return moved
            }
            let game = LiveGame(matchup, channels: channels.map(\.channel), program: first.program, clock: first.program == nil ? matchup.clock : nil,
                                day: day.flatMap { day in
                                    let away = day - Int((now.timeIntervalSince1970 + Double(TimeZone.current.secondsFromGMT(for: now))) / 86400)
                                    return away > 0 ? Calendar.current.date(byAdding: .day, value: away, to: now) : nil
                                },
                                start: first.program == nil ? start(of: nil, by: dates) : nil,
                                isLive: hits.contains { $0.program?.isMarkedLive == true })
            // "florida gators" is only in the description of "Florida vs Arkansas", and still that game is what the viewer wants.
            let isNamed = query.map { $0.fit(game.title) != nil || game.hasTeam($0) } == true
            return first.showing(game, isMention: hits.allSatisfy(\.isMention) && !isNamed)
        }

        /// When the game starts, as most of its channels say. Nil when that is what the program says too.
        // a guide can have the wrong time zone, and then the viewer comes an hour late. a show before the game is a smaller difference.
        private func start(of program: LiveProgram?, by dates: LiveEventName) -> Date? {
            var feeds: Set<String> = [], votes: [Date: Int] = [:]
            for hit in hits {
                if let own = hit.program?.start { votes[own, default: 0] += 1; continue }
                let name = hit.notice ?? hit.channel.serverName
                if feeds.insert(name).inserted, let start = dates.start(in: name) { votes[start, default: 0] += 1 }
            }
            if let program {
                let own = votes[program.start] ?? 0
                votes = votes.filter { $0.value > own && abs($0.key.timeIntervalSince(program.start)) >= 1800 }
            }
            // one against one: who comes early misses nothing.
            return votes.max { ($0.value, $1.key) < ($1.value, $0.key) }?.key
        }
    }

    private static func add(_ hit: LiveSearchHit, _ matchup: LiveMatchup?, to entries: inout [Entry]) {
        if let matchup, let program = hit.program, let place = entries.firstIndex(where: { $0.has(matchup, program) }) {
            entries[place].add(hit, matchup)
        } else {
            entries.append(Entry(hits: [hit], matchup: matchup))
        }
    }
}

extension LiveEventName {
    /// The day in a feed's name, in days since 1970.
    func date(in name: String) -> Int? { away(name).map { today + $0 } }

    /// Whether a feed's name has the time of a program that starts then. A name without a day counts.
    // the name has the clock of America or of Europe and does not say which, and a program can start before its game.
    func isNear(_ name: String, to start: Date) -> Bool {
        if let own = self.start(in: name) { return abs(own.timeIntervalSince(start)) <= 4 * 3600 }
        guard let day = date(in: name) else { return true }
        let first = Double(day) * 86400, hour = name.firstMatch(of: /20\d\d-\d\d-\d\d (\d\d):/).flatMap { Double($0.1) }
        let times = hour.map { first + $0 * 3600...first + $0 * 3600 } ?? first...first + 86400
        return times.overlaps(start.timeIntervalSince1970 - 10 * 3600...start.timeIntervalSince1970 + 4 * 3600)
    }

    /// When a feed starts, if its name says of which country its clock is: "Dec 28 6:30PM ET", "// UK Thu 14 Jan 7:45pm // ET Thu 14 Jan 2:45pm",
    /// "US (VORN+ 288) | Vanderbilt vs. Tulane (2026-12-31 19:30:00)".
    // on a phone in Los Angeles, "7:00pm" for a game at four is worse than no time at all.
    func start(in name: String) -> Date? {
        let day: Int?, zone: String, hour: Substring, minute: Substring?, half: Substring
        if let found = name.firstMatch(of: /(?i)\/\/ ?(UK|ET) [a-z]{3} (\d{1,2} [a-z]{3})[a-z]* (\d{1,2})(?::(\d\d))? ?([ap])m/) {
            (day, zone, hour, minute, half) = (date(in: String(found.2)), found.1.uppercased(), found.3, found.4, found.5)
        } else if let found = name.firstMatch(of: /(?i)\b(\d{1,2})(?::(\d\d))?(?::\d\d)? ?([ap])m \(?(ET|EST|EDT|CT|CST|CDT|MT|MST|PT|PST|PDT|UK|GMT|BST|UTC|CET|CEST)\b/) {
            (day, zone, hour, minute, half) = (date(in: name) ?? today, found.4.uppercased(), found.1, found.2, found.3)
        } else if let found = name.firstMatch(of: /^\W*(USA?|CA|UK)\b.*20\d\d-\d\d-\d\d (\d\d):(\d\d):\d\d/), let whole = Int(found.2), whole < 24 {
            // the feeds of one country have its clock. canada's sports channels go by toronto's.
            (day, zone, hour, minute, half) = (date(in: name), found.1 == "UK" ? "UK" : "ET", "\((whole + 11) % 12 + 1)", found.3, whole < 12 ? "a" : "p")
        } else if let found = name.firstMatch(of: /\b\d\d-\d\d-20\d\d \| (\d\d):(\d\d) \(GMT\)/), let whole = Int(found.1), whole < 24 {
            // "Hawks vs. Spurs | 30-12-2026 | 01:00 (GMT)" says gmt and has the clock of paris: the game is at seven in new york.
            (day, zone, hour, minute, half) = (date(in: name), "CET", "\((whole + 11) % 12 + 1)", found.2, whole < 12 ? "a" : "p")
        } else {
            return nil
        }
        let place = switch zone {
        case "UK", "BST": "Europe/London"
        case "GMT", "UTC": "GMT"
        case "CET", "CEST": "Europe/Paris"
        default: ["E": "America/New_York", "C": "America/Chicago", "M": "America/Denver"][zone.prefix(1)] ?? "America/Los_Angeles"
        }
        guard let day, let hour = Int(hour), (1...12).contains(hour), let zone = TimeZone(identifier: place) else { return nil }
        let hours = hour % 12 + (half.lowercased() == "p" ? 12 : 0)
        let there = Date(timeIntervalSince1970: Double(day * 86400 + hours * 3600 + (minute.flatMap { Int($0) } ?? 0) * 60))
        return there.addingTimeInterval(-Double(zone.secondsFromGMT(for: there)))
    }
}
