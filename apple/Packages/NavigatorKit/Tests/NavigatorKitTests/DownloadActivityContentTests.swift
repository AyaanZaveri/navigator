import Foundation
@testable import NavigatorKit
import Testing

struct DownloadActivityContentTests {
    // a macro cannot call a mutating method, so the update runs here first.
    private func next(_ batch: inout DownloadActivityBatch, _ records: [DownloadRecord], at now: Date) throws -> DownloadActivityContent {
        let content = batch.update(records: records, isStalled: { _ in false }, now: now)
        return try #require(content)
    }

    private let start = Date(timeIntervalSince1970: 1_000_000)

    private func movie(_ name: String, state: DownloadState = .transferring, received: Int64 = 0, size: Int64? = 1000,
                       order: Double = 0) -> DownloadRecord {
        record(MediaItem(id: name, kind: .movie, name: name), state: state, received: received, size: size, order: order)
    }

    private func episode(_ number: Int, show: String = "Severance", state: DownloadState = .transferring,
                         received: Int64 = 0) -> DownloadRecord {
        record(MediaItem(id: "\(show)-\(number)", kind: .episode, name: "Episode", seriesName: show, seasonNumber: 2, episodeNumber: number),
               state: state, received: received, size: 1000, order: Double(number))
    }

    private func record(_ item: MediaItem, state: DownloadState, received: Int64, size: Int64?, order: Double) -> DownloadRecord {
        let server = URL(string: "https://jellyfin.example.test")!
        var record = DownloadRecord(plan: JellyfinDownloadPlan(
            account: DownloadAccount(server: server, userID: "user"), item: item, mediaSourceID: item.id,
            container: "mkv", technicalLine: nil, expectedBytes: size, durationSeconds: nil,
            streams: [], chapters: [], request: URLRequest(url: server)
        ), createdAt: start.addingTimeInterval(order))
        record.state = state
        record.receivedBytes = received
        return record
    }

    @Test func nothingLiveStartsNoActivity() {
        var batch = DownloadActivityBatch()
        let records = [movie("Done", state: .ready), movie("Paused", state: .paused), movie("Failed", state: .failed)]
        let content = batch.update(records: records, isStalled: { _ in false }, now: start)
        #expect(content == nil)
        #expect(batch.ids.isEmpty)
    }

    @Test func namesFitTheFilesInTheBatch() {
        func names(_ records: [DownloadRecord]) -> [String?] {
            var batch = DownloadActivityBatch()
            let content = batch.update(records: records, isStalled: { _ in false }, now: start)
            return [content?.title, content?.detail]
        }
        #expect(names([movie("Dune")]) == ["Dune", nil])
        #expect(names([episode(3)]) == ["Severance", "S2 E3"])
        #expect(names([episode(3), episode(4), episode(5)]) == ["Severance", "3 episodes"])
        #expect(names([episode(3), episode(4), movie("Dune", order: 9)]) == ["3 downloads", nil])
    }

    @Test func eachTitleGivesOnePosterAndTheMovingFileLeads() throws {
        var batch = DownloadActivityBatch()
        var records = [episode(1), episode(2), movie("Dune", order: 3), movie("F1", order: 4), movie("Heat", order: 5)]
        let first = try next(&batch, records, at: start)
        #expect(first.posterIDs == [records[0].id, records[2].id, records[3].id])
        // both episodes are done, so the show leaves the front.
        records[0].state = .ready
        records[1].state = .ready
        let later = try next(&batch, records, at: start)
        #expect(later.posterIDs == [records[2].id, records[3].id, records[4].id])
    }

    @Test func aFinishedFileStaysInItsBatch() throws {
        var batch = DownloadActivityBatch()
        var records = [episode(1, received: 500), episode(2)]
        let quarter = try next(&batch, records, at: start)
        #expect(quarter.fraction == 0.25)
        records[0].state = .ready
        records[0].receivedBytes = 1000
        let half = try next(&batch, records, at: start)
        #expect(half.fraction == 0.5)
        #expect(half.finishedCount == 1)
        #expect(half.fileCount == 2)
        #expect(!half.isFinal)

        records[1].state = .ready
        records[1].receivedBytes = 1000
        let done = try next(&batch, records, at: start)
        #expect(done.phase == .finished)
        #expect(done.fraction == 1)
        // the finished batch is over and does not come back.
        let after = batch.update(records: records, isStalled: { _ in false }, now: start)
        #expect(after == nil)
    }

    @Test func projectionPutsNowAtTheCurrentFraction() throws {
        var batch = DownloadActivityBatch()
        var dune = movie("Dune", received: 100)
        let first = try next(&batch, [dune], at: start)
        #expect(first.projection == nil)
        let now = start.addingTimeInterval(1)
        dune.receivedBytes = 200
        let content = try next(&batch, [dune], at: now)
        let range = try #require(content.projection)
        // 800 bytes left at 100 a second, held back by the safety margin.
        #expect(abs(range.upperBound.timeIntervalSince(now) - 800 / 85) < 0.001)
        let length = range.upperBound.timeIntervalSince(range.lowerBound)
        #expect(abs(now.timeIntervalSince(range.lowerBound) / length - 0.2) < 0.001)
    }

    @Test func aNewFileDoesNotCountAsSpeed() throws {
        var batch = DownloadActivityBatch()
        var a = movie("A", received: 100)
        _ = try next(&batch, [a], at: start)
        a.receivedBytes = 200
        let one = try next(&batch, [a], at: start.addingTimeInterval(1))
        #expect(one.projection != nil)
        // "B" resumes with 900 bytes already saved: 100 + 700 left at 100 a second.
        a.receivedBytes = 300
        let records = [a, movie("B", received: 900, order: 1)]
        let later = start.addingTimeInterval(2)
        let both = try next(&batch, records, at: later)
        #expect(abs(try #require(both.projection).upperBound.timeIntervalSince(later) - 800 / 85) < 0.001)
    }

    @Test func unknownLengthHasNoProjectionOrTotal() throws {
        var batch = DownloadActivityBatch()
        var dune = movie("Dune", received: 100, size: nil)
        _ = try next(&batch, [dune], at: start)
        dune.receivedBytes = 200
        let content = try next(&batch, [dune], at: start.addingTimeInterval(1))
        #expect(content.projection == nil)
        #expect(content.totalBytes == nil)
        #expect(content.fraction == 0)
    }

    @Test func phaseFollowsTheMostActiveFile() throws {
        func phase(_ states: [DownloadState], stalled: Bool = false) -> DownloadActivityContent.Phase? {
            var batch = DownloadActivityBatch()
            var records = states.indices.map { episode($0 + 1) }
            _ = batch.update(records: records, isStalled: { _ in false }, now: start)
            for index in states.indices { records[index].state = states[index] }
            return batch.update(records: records, isStalled: { _ in stalled }, now: start)?.phase
        }
        #expect(phase([.transferring, .paused, .failed]) == .downloading)
        #expect(phase([.waiting, .paused]) == .waiting)
        #expect(phase([.waiting, .ready], stalled: true) == .paused)
        #expect(phase([.paused, .failed, .ready]) == .paused)
        #expect(phase([.failed, .ready]) == .failed)
        #expect(phase([.ready, .ready]) == .finished)
    }

    @Test func aWaitSaysWhyButARetryStillDownloads() throws {
        var batch = DownloadActivityBatch()
        var records = [episode(1), episode(2)]
        let shown = try next(&batch, records, at: start)
        for index in records.indices {
            records[index].state = .waiting
            records[index].wait = .wifi
        }
        let waiting = try next(&batch, records, at: start)
        #expect(waiting.phase == .waiting)
        #expect(waiting.wait == .wifi)
        #expect(waiting.isWorthSending(after: shown, now: start))
        records[0].wait = .retry
        let retrying = try next(&batch, records, at: start)
        #expect(retrying.phase == .downloading)
        #expect(retrying.wait == nil)
    }

    @Test func aFinishedBatchCountsWhatFailed() throws {
        var batch = DownloadActivityBatch()
        var records = [episode(1), episode(2), episode(3)]
        _ = try next(&batch, records, at: start)
        records[0].state = .ready
        records[1].state = .failed
        records[2].state = .ready
        let content = try next(&batch, records, at: start)
        #expect(content.phase == .failed)
        #expect(content.failedCount == 1)
    }

    @Test func aPausedFileLeavesTheTimeLeftAlone() throws {
        var batch = DownloadActivityBatch()
        var records = [episode(1, received: 500), episode(2)]
        _ = batch.update(records: records, isStalled: { _ in false }, now: start)
        records[1].state = .paused
        let content = try next(&batch, records, at: start)
        #expect(content.fraction == 0.5)
        #expect(content.fileCount == 1)
        #expect(content.detail == "S2 E1")
    }

    @Test func aRemovedFileLeavesTheBatch() {
        var batch = DownloadActivityBatch()
        _ = batch.update(records: [movie("Dune")], isStalled: { _ in false }, now: start)
        let content = batch.update(records: [], isStalled: { _ in false }, now: start)
        #expect(content == nil)
        #expect(batch.ids.isEmpty)
    }

    @Test func aSavedBatchKeepsItsFiles() throws {
        var batch = DownloadActivityBatch()
        var records = [episode(1), episode(2)]
        _ = batch.update(records: records, isStalled: { _ in false }, now: start)
        var restored = try JSONDecoder().decode(DownloadActivityBatch.self, from: JSONEncoder().encode(batch))
        records[0].state = .ready
        records[1].state = .ready
        let content = try next(&restored, records, at: start)
        #expect(content.phase == .finished)
    }

    @Test func smallSpeedChangesAreNotSent() {
        let shown = DownloadActivityContent(phase: .downloading, title: "Dune", detail: nil, fileCount: 1, finishedCount: 0,
                                            totalBytes: 1000, fraction: 0.5, projection: start...start.addingTimeInterval(200), posterIDs: [UUID()])
        var next = shown
        next.fraction = 0.52
        next.projection = start...start.addingTimeInterval(208)
        #expect(!next.isWorthSending(after: shown, now: start.addingTimeInterval(100)))
        next.projection = start...start.addingTimeInterval(230)
        #expect(next.isWorthSending(after: shown, now: start.addingTimeInterval(100)))
        next = shown
        next.phase = .paused
        #expect(next.isWorthSending(after: shown, now: start))
    }
}
