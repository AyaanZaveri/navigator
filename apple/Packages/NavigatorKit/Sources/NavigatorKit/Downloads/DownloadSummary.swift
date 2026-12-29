import Foundation

/// Where all the files of one movie or show stand, as one state. The shelf
/// card and the offline page show it, and it follows the same rules as the
/// Live Activity, so both say the same percent.
public struct DownloadSummary: Equatable, Sendable {
    public enum State: Equatable, Sendable {
        case queued
        case waiting(DownloadWait)
        case transferring
        case paused
        case failed
        case ready
    }

    public let state: State
    /// The bytes received, from 0 to 1. Nil when the length of a file is not known.
    public let fraction: Double?
    /// Files that need a retry.
    public let failedCount: Int

    public init(_ records: [DownloadRecord]) {
        let pending = records.filter { $0.state != .ready }
        failedCount = pending.count { $0.state == .failed }
        guard !pending.isEmpty else {
            state = .ready
            fraction = 1
            return
        }

        let live = pending.filter(\.isLive)
        // a file that you paused takes no part in the progress of the ones that move
        let moving = live.isEmpty ? pending.filter { $0.state != .failed } : live
        let progress = Self.progress(Self.batch(records, pending: pending) + moving)
        fraction = progress

        if !live.isEmpty {
            if live.allSatisfy({ $0.state == .waiting }) {
                state = .waiting(live[0].wait ?? .wifi)
            } else if live.contains(where: { $0.state == .transferring }) || (progress ?? 0) > 0 {
                // between two files nothing transfers for a moment. the title still downloads
                state = .transferring
            } else {
                state = .queued
            }
        } else {
            state = failedCount > 0 ? .failed : .paused
        }
    }

    /// The saved files that belong with the ones on their way: they finished
    /// after the oldest of these was added. They keep their share of the
    /// progress, so it does not jump back when a file finishes. A file you
    /// saved last week takes no part.
    private static func batch(_ records: [DownloadRecord], pending: [DownloadRecord]) -> [DownloadRecord] {
        guard let start = pending.map(\.createdAt).min() else { return [] }
        return records.filter { $0.state == .ready && ($0.finishedAt ?? .distantPast) >= start }
    }

    private static func progress(_ records: [DownloadRecord]) -> Double? {
        var received = 0.0
        var total = 0.0
        for record in records {
            guard let expected = record.expectedBytes, expected > 0 else { return nil }
            received += Double(min(max(0, record.receivedBytes), expected))
            total += Double(expected)
        }
        return total > 0 ? min(1, received / total) : nil
    }
}
