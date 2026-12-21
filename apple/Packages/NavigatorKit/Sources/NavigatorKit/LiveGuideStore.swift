import Foundation
import Observation

/// One group's channels and their schedules, loaded only for the rows on
/// screen. A provider can list more than ten thousand channels.
@MainActor
@Observable
public final class LiveGuideStore {
    public enum Phase: Equatable, Sendable {
        case loading, loaded, failed
    }

    public static let pageSize = 60
    /// Channels asked for in one schedule request.
    public static let scheduleBatch = 20

    public let group: LiveChannelGroup
    public private(set) var phase = Phase.loading
    /// How many channels the group has. Nil until the first page arrives.
    public private(set) var total: Int?
    private var channels: [Int: LiveChannel] = [:]
    private var programs: [String: [LiveProgram]] = [:]
    /// The schedule chunks each channel has.
    private var loadedChunks: [String: Set<Int>] = [:]

    @ObservationIgnored private let source: any LiveTVSource
    @ObservationIgnored private var pagesInFlight: Set<Int> = []
    @ObservationIgnored private var schedulesInFlight: Set<ScheduleKey> = []
    @ObservationIgnored private var showTask: Task<Void, Never>?
    /// A reload makes answers to older requests stale.
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var shown: (rows: Range<Int>, from: Date, to: Date)?

    private struct ScheduleKey: Hashable {
        let channelID: String
        let chunk: Int
    }

    public init(group: LiveChannelGroup, source: any LiveTVSource) {
        self.group = group
        self.source = source
    }

    public func channel(at index: Int) -> LiveChannel? { channels[index] }

    /// The row for a channel between two times.
    public func blocks(for channel: LiveChannel, from: Date, to: Date) -> [LiveGuideBlock] {
        LiveGuideTimeline.blocks(channelID: channel.id, programs: programs[channel.id] ?? [],
                                 loaded: loadedChunks[channel.id] ?? [], from: from, to: to)
    }

    public func program(on channelID: String, at date: Date) -> LiveProgram? {
        programs[channelID]?.first { $0.isAiring(at: date) }
    }

    /// The loaded channels around a row, in order and without holes, for
    /// the player's channel up and down.
    public func lineup(around index: Int, reach: Int = 200) -> [LiveChannel] {
        guard let channel = channels[index] else { return [] }
        var lineup = [channel]
        for step in 1...reach {
            guard let next = channels[index + step] else { break }
            lineup.append(next)
        }
        for step in 1...reach {
            guard let previous = channels[index - step] else { break }
            lineup.insert(previous, at: 0)
        }
        return lineup
    }

    /// Loads the first page. Does nothing once it is there.
    public func start() async {
        guard total == nil else { return }
        phase = .loading
        await loadPage(0)
    }

    /// Loads the group again and keeps the old rows until the answer.
    public func reload() async {
        generation += 1
        let mine = generation
        showTask?.cancel()
        pagesInFlight = []
        schedulesInFlight = []
        if total == nil { phase = .loading }
        do {
            let page = try await source.liveChannels(in: group, startIndex: 0, limit: Self.pageSize)
            guard mine == generation else { return }
            channels = [:]
            programs = [:]
            loadedChunks = [:]
            take(page, startIndex: 0)
            if let shown { show(rows: shown.rows, from: shown.from, to: shown.to) }
        } catch {
            guard mine == generation, !Task.isCancelled, total == nil else { return }
            phase = .failed
        }
    }

    /// Loads what the rows and times on screen lack. A fling passes
    /// hundreds of rows, so it waits until the rows hold still a moment.
    public func show(rows: Range<Int>, from: Date, to: Date) {
        shown = (rows, from, to)
        showTask?.cancel()
        showTask = Task { [weak self] in
            guard (try? await Task.sleep(for: .milliseconds(80))) != nil else { return }
            await self?.load(rows: rows, from: from, to: to)
        }
    }

    /// A favorite changed somewhere else.
    func setFavorite(_ favorite: Bool, channelID: String) {
        for (index, channel) in channels where channel.id == channelID { channels[index]?.isFavorite = favorite }
    }

    private func load(rows: Range<Int>, from: Date, to: Date) async {
        guard let total, !rows.isEmpty else { return }
        // half a page of margin, so a slow scroll does not meet skeletons.
        let near = max(0, rows.lowerBound - Self.pageSize / 2)..<min(total, rows.upperBound + Self.pageSize / 2)
        guard !near.isEmpty else { return }
        for page in (near.lowerBound / Self.pageSize)...((near.upperBound - 1) / Self.pageSize)
        where channels[page * Self.pageSize] == nil {
            Task { await loadPage(page) }
        }
        loadSchedules(rows: rows.clamped(to: 0..<total), from: from, to: to)
    }

    private func loadPage(_ page: Int) async {
        guard pagesInFlight.insert(page).inserted else { return }
        let mine = generation
        let startIndex = page * Self.pageSize
        do {
            let answer = try await source.liveChannels(in: group, startIndex: startIndex, limit: Self.pageSize)
            guard mine == generation else { return }
            pagesInFlight.remove(page)
            take(answer, startIndex: startIndex)
            // the rows that waited for this page now have channels to look up.
            if let shown, shown.rows.overlaps(startIndex..<startIndex + Self.pageSize) {
                loadSchedules(rows: shown.rows, from: shown.from, to: shown.to)
            }
        } catch {
            guard mine == generation else { return }
            pagesInFlight.remove(page)
            if total == nil, !Task.isCancelled { phase = .failed }
        }
    }

    private func take(_ page: LiveChannelPage, startIndex: Int) {
        var next = channels
        for (offset, channel) in page.channels.enumerated() { next[startIndex + offset] = channel }
        channels = next
        total = page.total
        phase = .loaded
    }

    private func loadSchedules(rows: Range<Int>, from: Date, to: Date) {
        // one row more on each side: a half-shown row counts too.
        let ids = (rows.lowerBound - 1..<rows.upperBound + 1).compactMap { channels[$0]?.id }
        for chunk in LiveGuideTimeline.chunks(from: from, to: to) {
            let missing = ids.filter {
                loadedChunks[$0]?.contains(chunk) != true && !schedulesInFlight.contains(ScheduleKey(channelID: $0, chunk: chunk))
            }
            for start in stride(from: 0, to: missing.count, by: Self.scheduleBatch) {
                let batch = Array(missing[start..<min(missing.count, start + Self.scheduleBatch)])
                Task { await loadSchedule(batch, chunk: chunk) }
            }
        }
    }

    private func loadSchedule(_ ids: [String], chunk: Int) async {
        let keys = ids.map { ScheduleKey(channelID: $0, chunk: chunk) }
        // checked again: the task that asked may start after another one did.
        guard schedulesInFlight.isDisjoint(with: keys) else { return }
        schedulesInFlight.formUnion(keys)
        let mine = generation
        let times = LiveGuideTimeline.interval(ofChunk: chunk)
        let found = try? await source.livePrograms(channelIDs: ids, from: times.start, to: times.end)
        guard mine == generation else { return }
        schedulesInFlight.subtract(keys)
        // a failed request stays unloaded, so the next scroll asks again.
        guard let found else { return }
        var nextPrograms = programs
        for (id, new) in Dictionary(grouping: found, by: \.channelID) {
            // a program that crosses two chunks comes with both.
            var seen = Set<String>()
            nextPrograms[id] = ((nextPrograms[id] ?? []) + new).filter { seen.insert($0.id).inserted }.sorted { $0.start < $1.start }
        }
        programs = nextPrograms
        var nextLoaded = loadedChunks
        for id in ids { nextLoaded[id, default: []].insert(chunk) }
        loadedChunks = nextLoaded
    }
}
