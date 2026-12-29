import Foundation

/// What the downloads Live Activity says at one moment. Pure values, so the
/// rules have tests. The app turns them into ActivityKit state.
///
/// iOS suspends the app while the system goes on with the transfer, so the
/// card can stay on screen for many minutes with no update. Everything here
/// stays true in that time: names, counts and sizes do not change, and the
/// progress is a time range that the system animates.
public struct DownloadActivityContent: Equatable, Sendable {
    public enum Phase: String, Sendable {
        case downloading
        /// No network that the downloads may use. `wait` says why.
        case waiting
        case paused
        case failed
        case finished
    }

    public var phase: Phase
    /// Set only while `phase` is `.waiting`.
    public var wait: DownloadWait?
    /// The movie or show. "3 downloads" for files of different titles.
    public var title: String
    /// "S2 E3" for one episode, "3 episodes" for one show. Nil for a movie or a mixed batch.
    public var detail: String?
    public var fileCount: Int
    public var finishedCount: Int
    /// Nil when the length of one file is not known.
    public var totalBytes: Int64?
    /// 0 to 1. Below 1 until every file is ready.
    public var fraction: Double
    /// The time range a transfer at this speed runs through: now is at
    /// `fraction` of it. Nil when nothing moves or the speed is not known.
    public var projection: ClosedRange<Date>?
    /// The files whose posters the card shows, the one moving now first. One
    /// for each title, and three at most: more would not be readable.
    public var posterIDs: [UUID]

    /// Files that need a retry once the batch is over.
    public var failedCount: Int { phase == .failed ? fileCount - finishedCount : 0 }

    /// Nothing more happens without you, so the activity ends.
    public var isFinal: Bool { phase == .finished || phase == .failed }

    /// True when this differs enough from what the card shows to send it.
    /// The card moves by itself, so a small change in speed needs no update.
    public func isWorthSending(after shown: DownloadActivityContent, now: Date) -> Bool {
        if phase != shown.phase || wait != shown.wait || title != shown.title || detail != shown.detail || fileCount != shown.fileCount
            || finishedCount != shown.finishedCount || totalBytes != shown.totalBytes || posterIDs != shown.posterIDs {
            return true
        }
        switch (projection, shown.projection) {
        case (nil, nil):
            return abs(fraction - shown.fraction) >= 0.02
        case let (next?, old?):
            let drift = abs(next.upperBound.timeIntervalSince(old.upperBound))
            return drift > max(5, next.upperBound.timeIntervalSince(now) * 0.1)
        default:
            return true
        }
    }
}

/// The files one Live Activity follows, from the first that starts to the
/// last that ends. A file that finishes stays in the batch, so the progress
/// does not jump back when the next one goes on.
public struct DownloadActivityBatch: Codable, Equatable, Sendable {
    public private(set) var ids: Set<UUID> = []
    /// Smoothed bytes per second for the whole batch.
    private var speed: Double?
    private var sample: Sample?

    private struct Sample: Codable, Equatable {
        var date: Date
        var bytes: Int64
        var ids: Set<UUID>
    }

    // the speed belongs to one run of the app, so only the files are saved.
    private enum CodingKeys: String, CodingKey { case ids }

    public init() {}

    /// Takes in the current records and returns what the card says, or nil
    /// when there is nothing to follow. `isStalled` is true for a waiting
    /// file with no task, which needs you to resume it.
    public mutating func update(records: [DownloadRecord], isStalled: (UUID) -> Bool, now: Date = Date()) -> DownloadActivityContent? {
        ids.formIntersection(records.map(\.id))
        ids.formUnion(records.filter { Self.isLive($0, isStalled: isStalled) }.map(\.id))
        let members = records.filter { ids.contains($0.id) }.sorted { ($0.createdAt, $0.id.uuidString) < ($1.createdAt, $1.id.uuidString) }
        guard !members.isEmpty else {
            self = DownloadActivityBatch()
            return nil
        }

        let phase = Self.phase(members, isStalled: isStalled)
        // a paused file takes no part in the time left of the ones that move.
        let counted = phase == .downloading || phase == .waiting
            ? members.filter { $0.state == .ready || Self.isLive($0, isStalled: isStalled) }
            : members
        let received = counted.reduce(Int64(0)) { Self.sum($0, Self.received($1)) }
        let total: Int64? = counted.allSatisfy { ($0.expectedBytes ?? 0) > 0 }
            ? counted.reduce(Int64(0)) { Self.sum($0, $1.expectedBytes ?? 0) } : nil
        measure(received, of: Set(counted.map(\.id)), moving: phase == .downloading, now: now)

        let progress = total.map { Double(received) / Double(max(1, $0)) } ?? 0
        // held below full until the last file is checked and saved, like the rings in the app.
        let fraction = phase == .finished ? 1 : min(0.99, max(0, progress))
        let lead = counted.first { $0.state == .transferring } ?? counted.first { $0.state != .ready } ?? counted[0]
        let names = Self.names(counted, lead: lead)
        let content = DownloadActivityContent(
            phase: phase, wait: phase == .waiting ? lead.wait ?? .wifi : nil, title: names.title, detail: names.detail,
            fileCount: counted.count, finishedCount: counted.count { $0.state == .ready },
            totalBytes: total, fraction: fraction,
            projection: phase == .downloading ? projection(received: received, total: total, fraction: fraction, now: now) : nil,
            posterIDs: Self.posters(counted, lead: lead)
        )
        // the next download starts a new batch and a new card.
        if content.isFinal { self = DownloadActivityBatch() }
        return content
    }

    // MARK: Rules

    private static func isLive(_ record: DownloadRecord, isStalled: (UUID) -> Bool) -> Bool {
        switch record.state {
        case .queued, .transferring: true
        case .waiting: !isStalled(record.id)
        case .paused, .failed, .ready: false
        }
    }

    private static func phase(_ members: [DownloadRecord], isStalled: (UUID) -> Bool) -> DownloadActivityContent.Phase {
        let live = members.filter { isLive($0, isStalled: isStalled) }
        // iOS starts the next try with the app suspended, so a card that says
        // "trying again" would still say it while the file arrives.
        if live.contains(where: { $0.state != .waiting || $0.wait == .retry }) { return .downloading }
        if !live.isEmpty { return .waiting }
        if members.contains(where: { $0.state == .paused || $0.state == .waiting }) { return .paused }
        return members.contains { $0.state == .failed } ? .failed : .finished
    }

    private static func names(_ records: [DownloadRecord], lead: DownloadRecord) -> (title: String, detail: String?) {
        guard records.count > 1 else { return (name(lead), lead.item.episodeCode) }
        var titles: [String] = []
        for title in records.map(name) where !titles.contains(title) { titles.append(title) }
        if titles.count == 1 {
            // two versions of one movie are also one title with two files.
            let episodes = records.allSatisfy { $0.item.kind == .episode }
            return (titles[0], "\(records.count) \(episodes ? "episodes" : "files")")
        }
        // the names would push the time left off the end of the line.
        return ("\(records.count) downloads", nil)
    }

    /// Files still on their way come before the finished ones.
    private static func posters(_ records: [DownloadRecord], lead: DownloadRecord) -> [UUID] {
        var seen: Set<String> = []
        let ordered = [lead] + records.filter { $0.state != .ready } + records.filter { $0.state == .ready }
        return Array(ordered.filter { seen.insert(name($0)).inserted }.map(\.id).prefix(3))
    }

    /// The show for an episode, as the Downloads list groups it.
    private static func name(_ record: DownloadRecord) -> String {
        record.item.kind == .episode ? record.item.seriesName ?? record.item.name : record.item.name
    }

    private static func received(_ record: DownloadRecord) -> Int64 {
        min(max(0, record.receivedBytes), record.expectedBytes ?? .max)
    }

    private static func sum(_ total: Int64, _ next: Int64) -> Int64 {
        let (sum, overflow) = total.addingReportingOverflow(next)
        return overflow ? .max : sum
    }

    // MARK: Speed

    private mutating func measure(_ bytes: Int64, of files: Set<UUID>, moving: Bool, now: Date) {
        guard moving else {
            speed = nil
            sample = nil
            return
        }
        guard let last = sample, last.ids == files, bytes >= last.bytes else {
            // a new file brings its own bytes, which are not speed.
            sample = Sample(date: now, bytes: bytes, ids: files)
            return
        }
        let elapsed = now.timeIntervalSince(last.date)
        guard elapsed >= 0.9 else { return }
        let measured = Double(bytes - last.bytes) / elapsed
        // weighs a sample by its length, so one long gap counts for more than one second.
        let weight = 1 - exp(-elapsed / 6)
        speed = speed.map { $0 + (measured - $0) * weight } ?? measured
        sample = Sample(date: now, bytes: bytes, ids: files)
    }

    private func projection(received: Int64, total: Int64?, fraction: Double, now: Date) -> ClosedRange<Date>? {
        guard let total, let speed, speed > 1 else { return nil }
        // a little slower than measured: late is worse than early, and a card
        // that finishes before the file does looks broken.
        let left = max(1, Double(total - received) / (speed * 0.85))
        guard left < 24 * 60 * 60 else { return nil }
        let end = now.addingTimeInterval(left)
        return end.addingTimeInterval(-left / (1 - fraction))...end
    }
}
