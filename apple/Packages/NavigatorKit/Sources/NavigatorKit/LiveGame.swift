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

    /// "Rockets at Lakers".
    public let title: String
    public let sides: [Side]
    /// The one to open first is first.
    public let channels: [LiveChannel]
    /// When a feed for this one game says that it starts, as the provider wrote it: "10pm".
    // the time zone is the provider's, so it cannot be turned into a time of the viewer.
    public let clock: String?
    /// The day of the feed, when it is not today.
    public let day: Date?
    /// The middle of its program.
    let middle: Date?
    let matchup: LiveMatchup

    init(_ matchup: LiveMatchup, channels: [LiveChannel], program: LiveProgram? = nil, clock: String? = nil, day: Date? = nil) {
        title = matchup.title
        sides = [matchup.first, matchup.second].map { Side(name: $0.name, team: $0.team) }
        middle = program.map { $0.start.addingTimeInterval($0.end.timeIntervalSince($0.start) / 2) }
        (self.matchup, self.channels, self.clock, self.day) = (matchup, channels, clock, day)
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

    /// The viewer can choose where to watch it.
    public var isOnSeveral: Bool { channels.count > 1 }
}

extension LiveChannel {
    /// What it is called in a list: the game that it stands for, or its own name.
    public var rowName: String { game?.title ?? name }

    /// The channel itself, without a game.
    public var station: LiveChannel { game?.channels.first ?? self }

    /// Its name beside a game's title. A feed for the game has the game in its name again: "NHL 05: 10pm Maple Leafs @ Kings".
    public var feedName: String {
        func trimmed(_ text: some StringProtocol) -> String { text.trimmingCharacters(in: CharacterSet(charactersIn: " |:-")) }
        // "TSN+ 10 :" is waiting for the name of its next event.
        let whole = trimmed(name).nonBlank ?? name
        guard let game = name.firstRange(of: #/(?i) (?:vs?\.?|@|at) /#) else { return whole }
        let marks = name.ranges(of: /\s*\||:\s+/)
        guard let mark = marks.last(where: { $0.upperBound <= game.lowerBound }) else { return whole }
        let feed = trimmed(name[..<mark.lowerBound])
        // "Next | Wizards vs. Raptors | 30-12-2026 | ES: SOCCER PPV 8" has its own name at the end.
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
        // a note such as "Next Game: Rockets @ Warriors" is not on now. its channel is one for that game.
        for hit in self.channels + self.airing.filter({ $0.notice != nil }).map(\.asFeed) {
            // "Sportsnet - Lakers" with the game that the viewer looks for.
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
                // a provider's feed for one game: "NHL 05: 10pm Maple Leafs @ Kings".
                let name = hit.notice ?? hit.channel.serverName
                // the channel that the viewer named keeps its own row here too.
                if hit.isNamesake, hit.notice != nil { channels.append(Entry(hits: [LiveSearchHit(channel: hit.channel, isNamesake: true)], matchup: nil)) }
                if let place = airing.firstIndex(where: { $0.has(game, on: name, by: dates) }) { airing[place].add(hit, game); continue }
                if let place = later.firstIndex(where: { $0.has(game, on: name, by: dates) }) { later[place].add(hit, game); continue }
                let day = dates.date(in: name)
                if let place = channels.firstIndex(where: { $0.has(game) && $0.day == day }) { channels[place].add(hit, game); continue }
                channels.append(Entry(hits: [hit], matchup: game, day: day))
                continue
            }
            channels.append(Entry(hits: [hit], matchup: nil))
        }
        func rows(_ entries: [Entry]) -> [LiveSearchHit] {
            let rows = entries.map { $0.row(query, now: now, home: home) }
            // a game that only a description names has the word in its title now, so it is no longer among the last.
            return rows.filter { !$0.isMention } + rows.filter(\.isMention)
        }
        var all = self
        (all.airing, all.later, all.channels) = (rows(airing), rows(later), rows(channels))
        return all
    }

    /// The hits that are one row.
    private struct Entry {
        var hits: [LiveSearchHit]
        var matchup: LiveMatchup?
        /// The day of a feed, in days since 1970. Nil for one that does not say.
        var day: Int?

        /// One more channel, and its name for the game when that one tells who the teams are.
        mutating func add(_ hit: LiveSearchHit, _ game: LiveMatchup) {
            hits.append(hit)
            if matchup?.hasTeams == false, game.hasTeams { matchup = game }
        }

        func has(_ other: LiveMatchup) -> Bool { matchup?.isSame(as: other) == true }

        /// The same game at the same time. A replay at night is another row.
        func has(_ other: LiveMatchup, _ program: LiveProgram) -> Bool {
            guard has(other), let own = hits[0].program else { return false }
            return own.start < program.end && program.start < own.end
        }

        /// The game of a feed for one event.
        func has(_ other: LiveMatchup, on name: String, by dates: LiveEventName) -> Bool {
            has(other) && hits[0].program.map { dates.isNear(name, to: $0.start) } == true
        }

        func row(_ query: LiveQuery?, now: Date, home: Locale) -> LiveSearchHit {
            guard let matchup else { return hits[0] }
            var channels: [(channel: LiveChannel, order: [Int])] = [], seen: Set<String> = []
            for hit in hits where seen.insert(hit.channel.identity).inserted {
                var channel = hit.channel
                if hit.notice != nil { channel.current = nil }
                // a station first. a feed for the game can be silent until it starts. and a guide can have one game on forty
                // empty feeds, "TSN+ 10" to "TSN+ 50", so those are the last ones to try.
                let kind = hit.program == nil && hit.airs == nil ? 1 : channel.identity.hasPrefix("id:") ? 2 : 0
                // the viewer's own channels lead, and of one kind the ones from home with the best picture.
                channels.append((channel, [channel.hasFavorite ? 0 : 1, kind, channel.country(in: home) == nil ? 0 : 1, -(channel.bestFirst.first?.quality.rank ?? 0), channels.count]))
            }
            channels.sort { $0.order.lexicographicallyPrecedes($1.order) }
            let game = LiveGame(matchup, channels: channels.map(\.channel), program: hits[0].program, clock: hits[0].program == nil ? matchup.clock : nil,
                                day: day.flatMap { day in
                                    let away = day - Int((now.timeIntervalSince1970 + Double(TimeZone.current.secondsFromGMT(for: now))) / 86400)
                                    return away > 0 ? Calendar.current.date(byAdding: .day, value: away, to: now) : nil
                                })
            return hits[0].showing(game, isMention: hits.allSatisfy(\.isMention) && query?.fit(game.title) == nil)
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
        guard let day = date(in: name) else { return true }
        let first = Double(day) * 86400, hour = name.firstMatch(of: /20\d\d-\d\d-\d\d (\d\d):/).flatMap { Double($0.1) }
        let times = hour.map { first + $0 * 3600...first + $0 * 3600 } ?? first...first + 86400
        return times.overlaps(start.timeIntervalSince1970 - 10 * 3600...start.timeIntervalSince1970 + 4 * 3600)
    }
}
