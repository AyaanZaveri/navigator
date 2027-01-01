import Foundation
@testable import NavigatorKit
import Testing

/// What a download says and does when it cannot move: no Wi-Fi, a transfer
/// that iOS stopped, a server error.
@Suite(.serialized)
@MainActor
struct DownloadRecoveryTests {
    private let account = DownloadAccount(server: URL(string: "https://library.example.test")!, userID: "A")

    private func plan(_ id: String = "source") -> JellyfinDownloadPlan {
        JellyfinDownloadPlan(
            account: account, item: MediaItem(id: id, kind: .movie, name: "Film"), mediaSourceID: id, container: "mkv",
            technicalLine: nil, expectedBytes: 64, durationSeconds: nil, streams: [], chapters: [],
            request: URLRequest(url: account.server.appending(path: "Items/\(id)/Download"))
        )
    }

    private func withManager(_ answer: StubProtocol.Answer, _ body: (DownloadManager) async throws -> Void) async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        StubProtocol.set(answer)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StubProtocol.self]
        let manager = DownloadManager(directory: directory, configuration: configuration)
        manager.activate(account: account)
        try await body(manager)
    }

    private func wait(for manager: DownloadManager, until predicate: (DownloadRecord) -> Bool,
                      sourceLocation: SourceLocation = #_sourceLocation) async throws {
        let deadline = ContinuousClock.now + .seconds(8)
        while manager.records.first.map(predicate) != true {
            let record = manager.records.first
            try #require(ContinuousClock.now < deadline,
                         "timed out as \(String(describing: record?.state)), \(String(describing: record?.wait)), \(record?.errorMessage ?? "no message")",
                         sourceLocation: sourceLocation)
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    @Test func aFileIsQueuedUntilItsFirstBytes() async throws {
        try await withManager(.silence) { manager in
            try manager.enqueue(plan())
            #expect(manager.records.first?.state == .queued)
            #expect(manager.records.first?.isLive == true)
        }
    }

    @Test func aLostNetworkShowsOnEveryLiveFileAndClearsAgain() async throws {
        try await withManager(.silence) { manager in
            try manager.enqueue(plan("one"))
            try manager.enqueue(plan("two"))
            let paused = try #require(manager.records.first { $0.item.id == "two" })
            manager.pause(paused.id)

            manager.networkChanged(.wifi)
            let waiting = try #require(manager.records.first { $0.item.id == "one" })
            #expect(waiting.state == .waiting)
            #expect(waiting.wait == .wifi)
            // iOS continues it by itself, so there is nothing to resume.
            #expect(!manager.canResume(waiting.id))
            #expect(!manager.isStalled(waiting.id))
            #expect(manager.records.first { $0.id == paused.id }?.state == .paused)

            try manager.enqueue(plan("three"))
            #expect(manager.records.first { $0.item.id == "three" }?.wait == .wifi)

            manager.networkChanged(.lowData)
            #expect(manager.records.first { $0.id == waiting.id }?.wait == .lowData)
            manager.networkChanged(nil)
            #expect(manager.records.first { $0.id == waiting.id }?.state == .queued)
            #expect(manager.records.first { $0.id == waiting.id }?.wait == nil)
        }
    }

    @Test func aTransferThatStopsLosesItsSpeed() async throws {
        try await withManager(.part) { manager in
            try manager.enqueue(plan())
            try await wait(for: manager) { $0.state == .transferring }
            #expect(manager.clearStalls(now: Date()))
            // the last bytes arrived after the network went
            manager.networkChanged(.wifi)
            #expect(manager.records.first?.wait == .wifi)
            #expect(manager.records.first?.bytesPerSecond == 0)
            #expect(!manager.clearStalls(now: Date(timeIntervalSinceNow: 30)))
        }
    }

    @Test func aTransferIOSStoppedIsInterruptedAndNotPaused() async throws {
        let stopped = NSError(domain: NSURLErrorDomain, code: NSURLErrorCancelled, userInfo: [
            NSURLErrorBackgroundTaskCancelledReasonKey: NSURLErrorCancelledReasonUserForceQuitApplication,
        ])
        try await withManager(.failure(stopped)) { manager in
            try manager.enqueue(plan())
            try await wait(for: manager) { $0.wait == .interrupted }
            let record = try #require(manager.records.first)
            #expect(record.state == .waiting)
            #expect(!record.isLive)
            #expect(manager.canResume(record.id))
            #expect(await manager.interruptedRecords().map(\.id) == [record.id])

            // you paused this one, so the app must leave it alone
            StubProtocol.set(.silence)
            try manager.resume(record.id, request: plan().request)
            #expect(await manager.interruptedRecords().isEmpty)
            manager.pause(record.id)
            #expect(await manager.interruptedRecords().isEmpty)
        }
    }

    @Test func aServerErrorSaysWhyAndTriesAgain() async throws {
        try await withManager(.status(503)) { manager in
            try manager.enqueue(plan())
            try await wait(for: manager) { $0.wait == .retry }
            let record = try #require(manager.records.first)
            #expect(record.errorMessage == "The server returned an error (503).")
            #expect(record.isLive)
            #expect(!manager.isStalled(record.id))
            StubProtocol.set(.file)
            try await wait(for: manager) { $0.state == .ready }
            #expect(manager.records.first?.errorMessage == nil)
            #expect(manager.records.first?.finishedAt != nil)
        }
    }

    @Test func aFinalErrorKeepsItsReason() async throws {
        try await withManager(.status(403)) { manager in
            try manager.enqueue(plan())
            try await wait(for: manager) { $0.state == .failed }
            #expect(manager.records.first?.errorMessage == "The server denied the download. Check your account.")
            #expect(manager.records.first?.wait == nil)
        }
    }

    @Test func theNetworkRulesMatchTheSession() {
        func wait(_ satisfied: Bool, _ expensive: Bool, _ constrained: Bool) -> DownloadWait? {
            DownloadNetworkMonitor.wait(isSatisfied: satisfied, isExpensive: expensive, isConstrained: constrained)
        }
        #expect(wait(true, false, false) == nil)
        #expect(wait(false, false, false) == .wifi)
        // a personal hotspot
        #expect(wait(true, true, false) == .wifi)
        #expect(wait(true, false, true) == .lowData)
    }

    @Test func anOlderManifestStillReads() throws {
        var record = DownloadRecord(plan: plan())
        record.state = .ready
        var json = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(record)) as? [String: Any])
        json.removeValue(forKey: "wait")
        json.removeValue(forKey: "finishedAt")
        let old = try JSONDecoder().decode(DownloadRecord.self, from: JSONSerialization.data(withJSONObject: json))
        #expect(old.state == .ready)
        #expect(old.finishedAt == nil)
    }

    private final class StubProtocol: URLProtocol, @unchecked Sendable {
        enum Answer: @unchecked Sendable {
            case silence, part, file, status(Int), failure(NSError)
        }

        private static let lock = NSLock()
        private nonisolated(unsafe) static var answer = Answer.silence
        static func set(_ next: Answer) { lock.withLock { answer = next } }

        override class func canInit(with request: URLRequest) -> Bool { true }
        override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
        override func stopLoading() {}

        override func startLoading() {
            switch Self.lock.withLock({ Self.answer }) {
            case .silence: break
            case .part: respond(200, body: Data(repeating: 1, count: 16), ends: false)
            case .file: respond(200, body: Data(repeating: 1, count: 64), ends: true)
            case .status(let code): respond(code, body: Data("no".utf8), ends: true)
            case .failure(let error): client?.urlProtocol(self, didFailWithError: error)
            }
        }

        private func respond(_ status: Int, body: Data, ends: Bool) {
            let length = status == 200 ? 64 : body.count
            let response = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: "HTTP/1.1",
                                           headerFields: ["Content-Type": "video/x-matroska", "Content-Length": "\(length)"])!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: body)
            if ends { client?.urlProtocolDidFinishLoading(self) }
        }
    }
}

/// Which saved file plays, and where it starts.
@MainActor
struct DownloadPlaybackChoiceTests {
    private let account = DownloadAccount(server: URL(string: "https://library.example.test")!, userID: "A")

    private func record(_ id: String, source: String? = nil, season: Int = 1, episode: Int, state: DownloadState = .ready,
                        added: TimeInterval = 0) -> DownloadRecord {
        var record = DownloadRecord(plan: JellyfinDownloadPlan(
            account: account,
            item: MediaItem(id: id, kind: .episode, name: id, seriesID: "show", seasonNumber: season, episodeNumber: episode),
            mediaSourceID: source ?? id, container: "mkv", technicalLine: nil, expectedBytes: 8, durationSeconds: 600,
            streams: [], chapters: [], request: URLRequest(url: account.server)
        ), createdAt: Date(timeIntervalSince1970: added))
        record.state = state
        record.receivedBytes = 8
        return record
    }

    private func withLibrary(_ records: [DownloadRecord], _ body: (DownloadManager) throws -> Void) throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = DownloadStorage(root: directory)
        try store.prepare()
        for record in records where record.state == .ready {
            try store.prepareRecord(record.id)
            try Data(repeating: 1, count: 8).write(to: store.mediaURL(record))
        }
        try store.save(records)
        let manager = DownloadManager(directory: directory, configuration: .ephemeral)
        manager.activate(account: account)
        try body(manager)
    }

    @Test func aSavedFilePlaysInPlaceOfAStream() throws {
        let hd = record("one", source: "hd", episode: 1, added: 2)
        let uhd = record("one", source: "uhd", episode: 1, added: 1)
        try withLibrary([hd, uhd, record("two", episode: 2, state: .paused)]) { manager in
            #expect(manager.savedRecord(forItem: "one")?.id == hd.id)
            #expect(manager.savedRecord(forItem: "one", sourceID: "uhd")?.id == uhd.id)
            // another version streams
            #expect(manager.savedRecord(forItem: "one", sourceID: "remux") == nil)
            #expect(manager.savedRecord(forItem: "two") == nil)
            manager.saveProgress(id: uhd.id, position: 30, played: false)
            #expect(manager.savedRecord(forItem: "one")?.id == uhd.id)
        }
    }

    @Test func onlyTheEpisodeRightAfterFollows() throws {
        let one = record("one", episode: 1)
        try withLibrary([one, record("two", episode: 2), record("four", episode: 4), record("next season", season: 2, episode: 1)]) { manager in
            #expect(manager.savedEpisode(after: one.item)?.item.id == "two")
            let two = try #require(manager.records.first { $0.item.id == "two" })
            // episode 3 is not here, and offline nothing says so
            #expect(manager.savedEpisode(after: two.item) == nil)
        }
    }

    @Test func markingFilesWatchedWaitsForTheNextSync() throws {
        let one = record("one", episode: 1), two = record("two", episode: 2)
        try withLibrary([one, two]) { manager in
            manager.saveProgress(id: one.id, position: 200, played: false)
            manager.setPlayed(true, ids: [one.id, two.id])
            #expect(manager.records.allSatisfy { $0.isPlayed && $0.positionSeconds == 0 })
            #expect(manager.pendingProgressRecords.count == 2)
            manager.setPlayed(false, ids: [two.id])
            #expect(manager.records.first { $0.item.id == "two" }?.isPlayed == false)
        }
    }

    @Test func aNewerPlayElsewhereMovesTheLocalPosition() throws {
        let one = record("one", episode: 1)
        try withLibrary([one]) { manager in
            // never played here: the server's position is newer than the one saved with the file
            manager.adoptProgress(.init(positionSeconds: 100, isPlayed: false, playedAt: nil), id: one.id)
            #expect(manager.records.first?.positionSeconds == 100)
            #expect(manager.pendingProgressRecords.isEmpty)

            manager.saveProgress(id: one.id, position: 200, played: false)
            manager.adoptProgress(.init(positionSeconds: 50, isPlayed: false, playedAt: .distantPast), id: one.id)
            manager.adoptProgress(.init(positionSeconds: 50, isPlayed: false, playedAt: nil), id: one.id)
            #expect(manager.records.first?.positionSeconds == 200)

            manager.adoptProgress(.init(positionSeconds: 300, isPlayed: false, playedAt: Date(timeIntervalSinceNow: 60)), id: one.id)
            #expect(manager.records.first?.positionSeconds == 300)
            #expect(manager.pendingProgressRecords.isEmpty)
        }
    }
}

/// The one state a show's card and page give all its episodes.
struct DownloadSummaryTests {
    private let start = Date(timeIntervalSince1970: 1_000_000)

    private func episode(_ number: Int, _ state: DownloadState, received: Int64 = 0, wait: DownloadWait? = nil,
                         added: TimeInterval = 0, finished: TimeInterval? = nil, size: Int64? = 100) -> DownloadRecord {
        let server = URL(string: "https://jellyfin.example.test")!
        var record = DownloadRecord(plan: JellyfinDownloadPlan(
            account: DownloadAccount(server: server, userID: "user"),
            item: MediaItem(id: "\(number)", kind: .episode, name: "Episode", seriesName: "Severance"), mediaSourceID: "\(number)",
            container: "mkv", technicalLine: nil, expectedBytes: size, durationSeconds: nil, streams: [], chapters: [],
            request: URLRequest(url: server)
        ), createdAt: start.addingTimeInterval(added))
        record.state = state
        record.wait = wait
        record.receivedBytes = state == .ready ? size ?? 0 : received
        record.finishedAt = finished.map(start.addingTimeInterval)
        return record
    }

    @Test func aFinishedEpisodeKeepsItsShareOfTheProgress() {
        let before = DownloadSummary([episode(1, .transferring, received: 99), episode(2, .queued), episode(3, .queued)])
        #expect(before.state == .transferring)
        #expect(before.fraction == 0.33)
        let after = DownloadSummary([episode(1, .ready, finished: 60), episode(2, .transferring, received: 50), episode(3, .queued)])
        #expect(after.fraction == 0.5)
    }

    @Test func anEpisodeFromLastWeekTakesNoPart() {
        let summary = DownloadSummary([
            episode(1, .ready, added: -600_000, finished: -599_000), episode(2, .ready, added: -600_000),
            episode(3, .transferring, received: 25),
        ])
        #expect(summary.fraction == 0.25)
    }

    @Test func theGapBetweenTwoFilesStillDownloads() {
        #expect(DownloadSummary([episode(1, .ready, finished: 60), episode(2, .queued)]).state == .transferring)
        #expect(DownloadSummary([episode(1, .queued), episode(2, .queued)]).state == .queued)
    }

    @Test func aWaitNamesItsReason() {
        #expect(DownloadSummary([episode(1, .waiting, wait: .wifi), episode(2, .waiting, wait: .wifi)]).state == .waiting(.wifi))
        #expect(DownloadSummary([episode(1, .waiting, wait: .retry), episode(2, .transferring)]).state == .transferring)
        // iOS stopped it, so it stands still like a paused file
        #expect(DownloadSummary([episode(1, .waiting, received: 40, wait: .interrupted)]).state == .paused)
    }

    @Test func oneFailureDoesNotStopTheOthers() {
        let running = DownloadSummary([episode(1, .failed, received: 10), episode(2, .transferring, received: 50)])
        #expect(running.state == .transferring)
        #expect(running.fraction == 0.5)
        #expect(running.failedCount == 1)
        let over = DownloadSummary([episode(1, .failed), episode(2, .ready, finished: 60)])
        #expect(over.state == .failed)
        #expect(over.failedCount == 1)
        #expect(DownloadSummary([episode(1, .ready)]).state == .ready)
    }

    @Test func anUnknownLengthGivesNoPercent() {
        let summary = DownloadSummary([episode(1, .transferring, received: 10, size: nil), episode(2, .transferring, received: 10)])
        #expect(summary.state == .transferring)
        #expect(summary.fraction == nil)
    }
}
