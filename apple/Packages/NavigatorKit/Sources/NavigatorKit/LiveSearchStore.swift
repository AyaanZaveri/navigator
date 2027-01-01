import Foundation
import Observation

// parity: search.live-tv
/// Live TV in Search: what the device knows at once, and then what only the
/// server found, at the end.
@MainActor
@Observable
public final class LiveSearchStore {
    /// Each channel on its own. A search in the guide needs them all.
    private(set) var found = LiveSearchResults()
    /// What Search shows: a game is one row, however many channels have it.
    public private(set) var results = LiveSearchResults()
    // parity: search.leagues
    /// The games of the league that the viewer typed. `results` has the rest.
    public private(set) var games: LiveLeagueGames?
    /// Games in Sports, independent of the current text search. Nil while the first guide loads.
    public private(set) var sports: LiveSports?
    /// Nothing was found, but not every channel is known yet and the server has not answered.
    public private(set) var isWaiting = false
    /// Something came for a search that had nothing, after the page had settled.
    public private(set) var isLate = false

    /// Runs after each change of the answer.
    @ObservationIgnored var changed: (() -> Void)?
    @ObservationIgnored let index: LiveSearchIndex
    @ObservationIgnored private let source: any LiveTVSource
    @ObservationIgnored private let settle: Duration
    @ObservationIgnored private var clock: @Sendable () -> Date = { .now }

    /// `settle` is how long the viewer stops typing before the server is asked.
    init(source: any LiveTVSource, index: LiveSearchIndex, settle: Duration = .milliseconds(300)) {
        self.source = source
        self.index = index
        self.settle = settle
    }

    /// Whether the page holds a place for the answer to `term`. An earlier answer stays until the next one is here, and
    /// more letters rarely find what fewer did not, so typing on does not open and close the place.
    public func isWaiting(for term: String) -> Bool {
        if results.term == term || !results.isEmpty || games != nil { return isWaiting }
        return isWaiting || results.term.isEmpty || !term.lowercased().hasPrefix(results.term.lowercased())
    }

    /// Searches until its task ends: more can come while the index loads. `leagues` puts the games of a league apart.
    func search(_ term: String, hidden: Set<String>, favorites: Set<String>, leagues: Bool = false, now: @escaping @Sendable () -> Date = { .now }) async {
        guard let term = term.nonBlank else {
            (found, results, games, isWaiting, isLate) = (LiveSearchResults(), LiveSearchResults(), nil, false, false)
            changed?()
            return
        }
        clock = now
        // the page came back with the same search: what the server added stays.
        let before = found.term == term ? found : LiveSearchResults()
        let changes = await index.changes()
        await index.prepare(forSearch: true)
        let league = leagues ? SportsLeague.named(term) : nil
        async let played = games(of: league, hidden: hidden, favorites: favorites, now: now())
        let known = await index.search(term, hidden: hidden, favorites: favorites, now: now()), isWhole = await index.isComplete
        let first = known.adding(before.current(at: now()))
        // with the first rows and not after them, or it would push them down.
        var games = await played
        await show(first, games, isWaiting: first.isEmpty && !isWhole, isLate: false)
        guard (try? await Task.sleep(for: settle)) != nil else { return }
        async let channels = Self.find(LiveTVModel.spellings(of: term), in: source)
        async let programs = source.searchLivePrograms(term)
        let answer = await index.results(term, channels: (try? channels) ?? [], programs: (try? programs) ?? [], hidden: hidden, favorites: favorites, now: now())
        let all = found.adding(answer)
        // a row that opens over the titles now would push them down, so it stays out of their way.
        await show(all, games, isWaiting: false, isLate: all.isEmpty || (isWhole && found.isEmpty))
        guard !Task.isCancelled else { return }
        await addPrograms(now: now())
        for await _ in changes {
            // a guide comes in hundreds of parts, and reading all of it for each one would keep the phone busy.
            if league != nil, (try? await Task.sleep(for: settle * 10)) == nil { return }
            let more = await index.search(term, hidden: hidden, favorites: favorites, now: now())
            games = await self.games(of: league, hidden: hidden, favorites: favorites, now: now())
            await show(found.adding(more), games, isWaiting: isWaiting, isLate: isLate)
            guard !Task.isCancelled else { return }
        }
    }

    /// Watch the guide while Sports is visible. Keep the filter text out of this task.
    func searchSports(hidden: Set<String>, favorites: Set<String>, now: @escaping @Sendable () -> Date = { .now }) async {
        // This session can have a different set of hidden channel groups.
        sports = nil
        let changes = await index.changes(every: .seconds(60))
        await index.prepare(forSearch: true, now: now())
        await showSports(hidden: hidden, favorites: favorites, now: now())
        for await _ in changes {
            // Coalesce the batches of a large guide.
            guard (try? await Task.sleep(for: settle * 10)) != nil else { return }
            await showSports(hidden: hidden, favorites: favorites, now: now())
        }
    }

    private func showSports(hidden: Set<String>, favorites: Set<String>, now: Date) async {
        let loading = await index.isLoadingFirstGuide
        let found = await index.games(of: nil, hidden: hidden, favorites: favorites, now: now)
        guard !Task.isCancelled else { return }
        let schedule = await Self.schedule(in: found, now: now)
        guard !Task.isCancelled else { return }
        sports = schedule.sports.isEmpty && loading ? nil : schedule
    }

    @concurrent
    private static func schedule(in found: LiveSearchResults, now: Date) async -> LiveSports {
        LiveSports(in: found, now: now)
    }

    /// Shows an answer, unless the viewer typed on.
    // "nfl" has hundreds of rows to put together, and the keyboard would stop for it on the main thread.
    private func show(_ next: LiveSearchResults, _ games: LiveLeagueGames?, isWaiting: Bool, isLate: Bool) async {
        let rows = await Self.rows(of: next, besides: games, now: clock())
        guard !Task.isCancelled else { return }
        (found, results, self.games, self.isWaiting, self.isLate) = (next, rows, games, isWaiting && games == nil, isLate)
        changed?()
    }

    @concurrent
    private static func rows(of found: LiveSearchResults, besides games: LiveLeagueGames?, now: Date) async -> LiveSearchResults {
        let rows = found.grouped(now: now)
        return games.map(rows.without) ?? rows
    }

    /// The games of the league, one row each.
    @concurrent
    private nonisolated func games(of league: SportsLeague?, hidden: Set<String>, favorites: Set<String>, now: Date) async -> LiveLeagueGames? {
        guard let league else { return nil }
        let found = await index.games(of: league, hidden: hidden, favorites: favorites, now: now)
        return LiveLeagueGames(league, in: found.grouped(now: now), now: now)
    }

    /// Asks the server what is on, for the channels that the index knows nothing about.
    private func addPrograms(now: Date) async {
        guard !(await index.hasPrograms) else { return }
        let silent = found.channels.map(\.channel).filter { $0.current == nil }.prefix(LiveSearchResults.scheduleLimit)
        guard !silent.isEmpty, let programs = try? await source.livePrograms(for: Array(silent), from: now, to: now), !Task.isCancelled else { return }
        let airing = Dictionary(programs.filter { $0.isAiring(at: now) }.map { ($0.channelID, $0) }, uniquingKeysWith: { first, _ in first })
        var known = found
        for place in known.channels.indices {
            if let program = airing[known.channels[place].channel.id] { known.channels[place].channel.current = program }
        }
        await show(known, games, isWaiting: isWaiting, isLate: isLate)
    }

    /// The answers to some searches, in order.
    static func find(_ terms: [String], in source: any LiveTVSource) async throws -> [LiveChannel] {
        try await withThrowingTaskGroup(of: (Int, [LiveChannel]).self) { group in
            for (index, term) in terms.enumerated() { group.addTask { (index, try await source.searchLiveChannels(term)) } }
            var answers: [Int: [LiveChannel]] = [:]
            for try await (index, found) in group { answers[index] = found }
            return answers.sorted { $0.key < $1.key }.flatMap(\.value)
        }
    }
}

private extension LiveSearchResults {
    /// Without what is over, and without what has begun since.
    func current(at now: Date) -> LiveSearchResults {
        var left = self
        left.airing.removeAll { $0.program?.isAiring(at: now) != true }
        left.later.removeAll { ($0.program?.start ?? now) <= now }
        return left
    }
}
