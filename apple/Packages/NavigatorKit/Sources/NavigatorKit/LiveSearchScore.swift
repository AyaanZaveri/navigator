import Foundation

// parity: search.order
/// How good an answer a row of live TV is, in points. How well the name fits
/// counts most, then when it is on, and then what kind of row it is.
struct LiveSearchScore {
    /// What a show or a game loses when a better row has it already.
    static let again = 60.0

    private let query: LiveQuery?
    private let now: Date
    /// The viewer's country.
    private let home: String?
    /// The viewer typed the whole name of a team that plays, so "Heatherton" is no answer to "heat".
    let isTeam: Bool
    /// A guide marks a game of this team as live.
    private let hasLive: Bool

    init(_ results: LiveSearchResults, query: LiveQuery?, now: Date, home: Locale = .current) {
        (self.query, self.now, self.home) = (query, now, home.region?.identifier)
        let programs = results.airing + results.later
        isTeam = query?.isTeam() == true && programs.contains { $0.hasWholeTeam(query) }
        hasLive = programs.contains { $0.isGame(of: query) && $0.channel.game?.isLive == true }
    }

    func points(of hit: LiveSearchHit) -> Double {
        var points = fit(hit) + time(hit)
        if hit.channel.hasFavorite { points += 10 }
        if hit.isNamesake, isSure(hit) { points += 30 }
        guard let game = hit.channel.game else {
            // who types a team wants its games more than a channel with its name.
            if hit.program == nil, isTeam { points -= 10 }
            // ten countries have a Discovery.
            if hit.channel.isAbroad(from: home) { points -= 20 }
            return hit.isRecap ? points - 35 : points
        }
        if isSure(hit), hit.isGame(of: query) { points += 28 }
        // no guide says "replay". but when one marks another game as live and this one is on a channel or two, it can be one.
        // a game that many channels have is real without the mark.
        if hasLive, !game.isLive, game.channels.count < 3 { points -= 15 }
        return hit.isRecap ? points - 35 : points
    }

    // "hawks" is also in "Seahawks", and "blue jackets" in the Blue Devils and the Yellow Jackets.
    private func isSure(_ hit: LiveSearchHit) -> Bool { isTeam ? query.map(hit.isWhole) == true : hit.isCalled(query) }

    private func fit(_ hit: LiveSearchHit) -> Double {
        guard isSure(hit) else { return 30 }
        guard let query else { return 100 }
        if hit.isGame(of: query) { return 100 }
        let names = hit.title.map { [$0, hit.program?.name ?? $0] } ?? [hit.channel.name, hit.channel.plainName, hit.channel.serverName]
        return switch names.compactMap({ query.fit($0) }).min() {
        case .exact: 100
        case .start: 90
        case .word: 80
        default: 70
        }
    }

    /// 60 for what is on, and 24 to 0 for a later start in the next two days, so an earlier game is before a later one.
    private func time(_ hit: LiveSearchHit) -> Double {
        // the channel has nothing now, so it comes after everything.
        if hit.isIdle { return -90 }
        // what ends in a moment is as good as over.
        if let program = hit.program, !hit.isLater { return program.end.timeIntervalSince(now) < 300 ? 50 : 60 }
        if hit.program == nil, hit.channel.game == nil {
            guard let current = hit.channel.current else { return 12 }
            // "NFL Football" on NFL Network. "VORN Vandaag" on the VORN of the Netherlands is no better than the one at home.
            return query?.fit(current.name) != nil && !hit.channel.isAbroad(from: home) ? 40 : 24
        }
        // a feed for one game keeps its name after the game, with "No event today" on it.
        if hit.program == nil, hit.channel.current.map({ LiveEventName.isFree($0.name) }) == true { return -30 }
        guard let start = hit.program?.start ?? hit.channel.game?.start ?? hit.channel.game?.day else { return 12 }
        return 24 * min(1, max(0, 1 - start.timeIntervalSince(now) / (48 * 3600)))
    }
}

extension LiveSearchHit {
    /// A short or an old version of a game: "Football: Spurs v Sunderland Hls".
    var isRecap: Bool {
        guard let program else { return false }
        return [program.name, program.episodeTitle ?? ""].contains { $0.contains(/(?i)\b(hls?|highlights?|replay|encore|classics?|rewind|compacto)\b/) }
            || program.overview?.contains(/^(?i)(extended )?highlights\b/) == true
    }
}
