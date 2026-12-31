import Foundation
import Observation

// parity: search.live-tv
/// Live TV in Search: what the device knows at once, and then what only the
/// server found, at the end.
@MainActor
@Observable
public final class LiveSearchStore {
    /// Each channel on its own. A search in the guide needs them all.
    private(set) var found = LiveSearchResults() {
        didSet {
            results = found.grouped(now: clock())
            changed?()
        }
    }
    /// What Search shows: a game is one row, however many channels have it.
    public private(set) var results = LiveSearchResults()
    /// Nothing was found, but not every channel is known yet and the server has not answered.
    public private(set) var isWaiting = false { didSet { changed?() } }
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
        if results.term == term || !results.isEmpty { return isWaiting }
        return isWaiting || results.term.isEmpty || !term.lowercased().hasPrefix(results.term.lowercased())
    }

    /// Searches until its task ends: more can come while the index loads.
    func search(_ term: String, hidden: Set<String>, favorites: Set<String>, now: @escaping @Sendable () -> Date = { .now }) async {
        guard let term = term.nonBlank else {
            (found, isWaiting, isLate) = (LiveSearchResults(), false, false)
            return
        }
        clock = now
        // the page came back with the same search: what the server added stays.
        let before = found.term == term ? found : LiveSearchResults()
        let changes = await index.changes()
        await index.prepare(forSearch: true)
        let known = await index.search(term, hidden: hidden, favorites: favorites, now: now()), isWhole = await index.isComplete
        guard !Task.isCancelled else { return }
        found = known.adding(before.current(at: now()))
        isLate = false
        isWaiting = found.isEmpty && !isWhole
        guard (try? await Task.sleep(for: settle)) != nil else { return }
        async let channels = Self.find(LiveTVModel.spellings(of: term), in: source)
        async let programs = source.searchLivePrograms(term)
        let answer = await index.results(term, channels: (try? channels) ?? [], programs: (try? programs) ?? [], hidden: hidden, favorites: favorites, now: now())
        guard !Task.isCancelled else { return }
        // a row that opens over the titles now would push them down, so it stays out of their way.
        isLate = isWhole && found.isEmpty
        found = found.adding(answer)
        if found.isEmpty { isLate = true }
        isWaiting = false
        await addPrograms(now: now())
        for await _ in changes {
            let more = await index.search(term, hidden: hidden, favorites: favorites, now: now())
            guard !Task.isCancelled else { return }
            found = found.adding(more)
        }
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
        found = known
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
