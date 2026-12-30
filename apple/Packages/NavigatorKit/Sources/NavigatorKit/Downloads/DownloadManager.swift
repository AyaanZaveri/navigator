import CryptoKit
import Foundation
import Observation

/// The app-level owner of a native file transfer session and offline library.
///
/// The background daemon carries the media bytes. The main actor owns only
/// metadata, scheduling and short file operations. The session delegate uses
/// the main operation queue so transaction and callback order are explicit.
@MainActor
@Observable
public final class DownloadManager {
    public static let sessionIdentifier = "app.navigator.apple.downloads.v1"
    public static let shared = DownloadManager()

    private let storage: DownloadStorage
    @ObservationIgnored private let configuration: URLSessionConfiguration
    @ObservationIgnored private let delegate: DownloadSessionDelegate
    @ObservationIgnored private var session: URLSession?
    @ObservationIgnored private var sidecarSession: URLSession?
    @ObservationIgnored private var tasks: [UUID: URLSessionDownloadTask] = [:]
    @ObservationIgnored private var requests: [UUID: URLRequest] = [:]
    @ObservationIgnored private var sidecarTasks: [UUID: Task<Void, Never>] = [:]
    private var activationResolved = false
    @ObservationIgnored private var resumedAttempts: Set<DownloadAttempt> = []
    @ObservationIgnored private var retryTasks: [UUID: Task<Void, Never>] = [:]
    @ObservationIgnored private var progressSamples: [UUID: ProgressSample] = [:]
    @ObservationIgnored private var backgroundCompletions: [() -> Void] = []
    @ObservationIgnored private var lastProgressSave = Date.distantPast
    @ObservationIgnored private var networkMonitor: DownloadNetworkMonitor?
    @ObservationIgnored private var stallWatch: Task<Void, Never>?
    /// Matches the saved records with the tasks iOS still has.
    @ObservationIgnored private var settling: Task<Void, Never>?
    /// Why no file can move now, or nil when the downloads may use the network.
    public private(set) var networkWait: DownloadWait?
    @ObservationIgnored private var storageAvailable = true
    private var allRecords: [UUID: DownloadRecord] = [:]
    private var account: DownloadAccount?
    /// Sample records that stand in for the library while `isPreviewing`.
    /// They live in memory only and are never saved.
    private var previewRecords: [UUID: DownloadRecord] = [:]
    @ObservationIgnored private var previewArtwork: [UUID: [DownloadArtwork: URL]] = [:]
    @ObservationIgnored private var previewTicker: Task<Void, Never>?
    /// True while sample records replace the library, for design review.
    public private(set) var isPreviewing = false

    /// Current account only. Hidden records retain their own local playback state.
    public var records: [DownloadRecord] {
        if isPreviewing { return previewRecords.values.sorted { $0.createdAt > $1.createdAt } }
        guard let account else { return [] }
        return allRecords.values.filter { $0.account == account }.sorted { $0.createdAt > $1.createdAt }
    }

    /// The records the Live Activity follows. When iOS wakes the app in the
    /// background, nobody has restored the account yet, but the transfers
    /// still finish, so every record counts until the account is known.
    public var activityRecords: [DownloadRecord] {
        isPreviewing || activationResolved ? records : Array(allRecords.values)
    }

    /// Runs after a background wake has delivered its events and before iOS
    /// suspends the app again, so the Live Activity can show the result.
    @ObservationIgnored public var beforeSuspension: (() async -> Void)?

    private struct ProgressSample {
        let date: Date
        let bytes: Int64
    }

    public init(directory: URL? = nil, configuration: URLSessionConfiguration? = nil) {
        let root = directory ?? URL.applicationSupportDirectory.appending(path: "Navigator/Downloads", directoryHint: .isDirectory)
        storage = DownloadStorage(root: root)
        if let configuration {
            self.configuration = configuration
        } else {
            #if os(iOS)
            self.configuration = URLSessionConfiguration.background(withIdentifier: Self.sessionIdentifier)
            self.configuration.sessionSendsLaunchEvents = true
            self.configuration.isDiscretionary = false
            #else
            // macOS package tests can inject a foreground session; tvOS has no download UI.
            self.configuration = URLSessionConfiguration.default
            #endif
            self.configuration.allowsCellularAccess = false
            self.configuration.allowsExpensiveNetworkAccess = false
            self.configuration.allowsConstrainedNetworkAccess = false
            self.configuration.waitsForConnectivity = true
            self.configuration.httpMaximumConnectionsPerHost = 2
            self.configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
            self.configuration.timeoutIntervalForRequest = 120
            self.configuration.timeoutIntervalForResource = 7 * 24 * 60 * 60
        }
        // Server authorization travels explicitly in its header. Do not let
        // the shared cookie or credential stores add it to provider requests.
        self.configuration.httpShouldSetCookies = false
        self.configuration.httpCookieStorage = nil
        self.configuration.httpCookieAcceptPolicy = .never
        self.configuration.urlCredentialStorage = nil
        delegate = DownloadSessionDelegate()
        delegate.manager = self
        do {
            try storage.prepare()
            for var record in try storage.load() {
                record.bytesPerSecond = 0
                allRecords[record.id] = record
                recoverFile(for: record.id)
            }
            try persist()
            // A crash after committing a deletion but before removing its
            // files can leave a UUID folder with no record.
            try? storage.removeOrphans(keeping: Set(allRecords.keys))
        } catch {
            // Never replace an unreadable manifest with an empty library.
            storageAvailable = false
        }
        #if !os(tvOS)
        if storageAvailable { attachSession() }
        // an injected session has its own rules, and its tests set the network
        if configuration == nil {
            networkMonitor = DownloadNetworkMonitor { [weak self] in self?.networkChanged($0) }
        }
        #endif
    }

    /// Cancel the previous account's actively scheduled work, but keep its
    /// records and files private until the same account signs in again.
    public func activate(account nextAccount: DownloadAccount?) {
        guard nextAccount != account || !activationResolved else { return }
        activationResolved = true
        account = nextAccount
        // On a cold launch, restoration may discover a different account
        // from the account that originally scheduled the daemon tasks.
        let inactiveIDs = allRecords.values.filter { $0.account != nextAccount }.map(\.id)
        for id in inactiveIDs {
            sidecarTasks.removeValue(forKey: id)?.cancel()
            if allRecords[id]?.state.acceptsTransferEvents == true { pauseTransfer(id) }
            requests.removeValue(forKey: id)
        }
    }

    public func enqueue(_ plan: JellyfinDownloadPlan) throws {
        try requireStorage()
        guard account == plan.account else { throw DownloadError.accountMismatch }
        guard DownloadValidation.isValidRequest(plan.request, account: plan.account, sourceID: plan.mediaSourceID,
                                                delivery: plan.delivery),
              plan.delivery == .serverFile || (plan.expectedBytes ?? 0) > 0 else {
            throw DownloadError.invalidRequest
        }
        guard !allRecords.values.contains(where: {
            $0.account == plan.account && $0.item.id == plan.item.id && $0.mediaSourceID == plan.mediaSourceID
        }) else { throw DownloadError.alreadyDownloaded }
        let record = DownloadRecord(plan: plan)
        try checkSpace(adding: record.expectedBytes)
        try storage.prepareRecord(record.id)
        allRecords[record.id] = record
        do {
            try persist()
            try start(record.id, request: plan.request, permitResume: false)
        } catch {
            allRecords.removeValue(forKey: record.id)
            requests.removeValue(forKey: record.id)
            try? persist()
            try? storage.removeRecord(record.id)
            throw error
        }
        fetchSidecars(for: record.id, plan: plan)
    }

    public func pause(_ id: UUID) {
        if isPreviewing { return setPreviewState(id, .paused) }
        guard ownRecord(id) != nil else { return }
        pauseTransfer(id)
    }

    private func pauseTransfer(_ id: UUID) {
        guard var record = allRecords[id], record.state.acceptsTransferEvents else { return }
        retryTasks.removeValue(forKey: id)?.cancel()
        record.state = .paused
        record.errorMessage = nil
        record.bytesPerSecond = 0
        allRecords[id] = record
        saveBestEffort()
        if let task = tasks.removeValue(forKey: id), let generation = record.attempt {
            record.receivedBytes = max(record.receivedBytes, task.countOfBytesReceived)
            allRecords[id] = record
            resumedAttempts.remove(DownloadAttempt(id: id, generation: generation))
            task.cancel(byProducingResumeData: { [weak self] data in
                Task { @MainActor in self?.capturePauseData(data, id: id, generation: generation) }
            })
        }
        requests.removeValue(forKey: id)
        progressSamples.removeValue(forKey: id)
    }

    public func canResume(_ id: UUID) -> Bool {
        if isPreviewing { return previewRecords[id].map { $0.state == .paused || $0.state == .failed } ?? false }
        guard let record = ownRecord(id), tasks[id] == nil, retryTasks[id] == nil else { return false }
        return record.state == .paused || record.state == .failed || record.state == .waiting
    }

    /// True for a file that iOS stopped, such as when you force quit the app.
    /// It has no task, so it does not move again until something resumes it.
    public func isStalled(_ id: UUID) -> Bool {
        !isPreviewing && allRecords[id]?.state == .waiting && tasks[id] == nil && retryTasks[id] == nil
    }

    /// The files that iOS stopped and you did not pause. The app resumes
    /// them when it opens. Waits for the events iOS held back while the app
    /// was closed, so a file that finished in that time is not started again.
    public func interruptedRecords() async -> [DownloadRecord] {
        await settling?.value
        return records.filter { isStalled($0.id) }
    }

    public func resume(_ id: UUID, request: URLRequest) throws {
        if isPreviewing { return setPreviewState(id, .transferring) }
        try requireStorage()
        guard var record = ownRecord(id) else { throw DownloadError.notFound }
        guard record.state == .paused || record.state == .waiting || record.state == .failed,
              tasks[id] == nil else { throw DownloadError.invalidState }
        guard DownloadValidation.isValidRequest(request, account: record.account, sourceID: record.mediaSourceID,
                                                delivery: record.delivery) else {
            throw DownloadError.invalidRequest
        }
        retryTasks.removeValue(forKey: id)?.cancel()
        record.retryCount = 0
        allRecords[id] = record
        try start(id, request: request, permitResume: true)
    }

    public func remove(_ id: UUID) {
        if isPreviewing {
            previewRecords.removeValue(forKey: id)
            previewArtwork.removeValue(forKey: id)
            return
        }
        guard let record = ownRecord(id) else { return }
        // Invalidate the generation in persistent storage first. A delayed
        // completion event must never recreate the deleted record.
        allRecords.removeValue(forKey: id)
        do {
            try persist()
        } catch {
            allRecords[id] = record
            return
        }
        tasks.removeValue(forKey: id)?.cancel()
        retryTasks.removeValue(forKey: id)?.cancel()
        sidecarTasks.removeValue(forKey: id)?.cancel()
        requests.removeValue(forKey: id)
        progressSamples.removeValue(forKey: id)
        try? storage.removeRecord(id)
    }

    public func localURL(for id: UUID) -> URL? {
        guard let record = ownRecord(id), record.state == .ready else { return nil }
        let url = storage.mediaURL(record)
        guard let size = storage.fileSize(at: url), size > 0,
              record.expectedBytes == nil || record.expectedBytes == size,
              size == record.receivedBytes else { return nil }
        return url
    }

    /// The saved poster.
    public func artworkURL(for id: UUID) -> URL? {
        artworkURL(for: id, kind: .poster)
    }

    /// A saved artwork file, or nil when it was not saved.
    public func artworkURL(for id: UUID, kind: DownloadArtwork) -> URL? {
        if isPreviewing { return previewArtwork[id]?[kind] }
        guard let record = ownRecord(id) else { return nil }
        let saved = kind == .poster ? record.posterAvailable : record.artwork?.contains(kind) == true
        guard saved else { return nil }
        let url = storage.artworkURL(record, kind: kind)
        return storage.fileSize(at: url).map { $0 > 0 } == true ? url : nil
    }

    public func localPlaybackSession(for id: UUID) -> PlaybackSession? {
        guard let record = ownRecord(id), let url = localURL(for: id) else { return nil }
        let subtitles: [ExternalSubtitle] = record.subtitles.compactMap {
            let url = storage.subtitleURL(record, index: $0.streamIndex)
            guard storage.fileSize(at: url).map({ $0 > 0 }) == true else { return nil }
            return ExternalSubtitle(streamIndex: $0.streamIndex, url: url, language: $0.language,
                                    title: $0.title, codec: $0.codec, isForced: $0.isForced,
                                    isDefault: $0.isDefault)
        }
        return PlaybackSession(itemID: record.item.id, mediaSourceID: record.mediaSourceID,
                               playSessionID: nil, url: url, method: .directPlay,
                               startSeconds: record.isPlayed ? 0 : record.positionSeconds,
                               durationSeconds: record.durationSeconds, container: record.container,
                               streams: record.streams, externalSubtitles: subtitles,
                               secondarySubtitleURLs: SecondarySubtitle.vttURLs(subtitles), chapters: record.chapters,
                               technicalLine: record.technicalLine, hasSegments: nil)
    }

    /// The saved file that plays for an item, so the app uses no network for
    /// something it has. `sourceID` asks for that version only. With several
    /// versions saved, the one you watched last plays.
    public func savedRecord(forItem itemID: String, sourceID: String? = nil) -> DownloadRecord? {
        records
            .filter { $0.item.id == itemID && (sourceID == nil || $0.mediaSourceID == sourceID) && localURL(for: $0.id) != nil }
            .max { ($0.lastPlayedAt ?? .distantPast, $0.createdAt) < ($1.lastPlayedAt ?? .distantPast, $1.createdAt) }
    }

    /// The saved episode right after `item`. Only the next number of the same
    /// season counts: with no server to ask, a gap could hide an episode, and
    /// nothing says where a season ends.
    public func savedEpisode(after item: MediaItem) -> DownloadRecord? {
        guard item.kind == .episode, let seriesID = item.seriesID,
              let season = item.seasonNumber, let number = item.episodeNumber else { return nil }
        let next = records.first {
            $0.item.kind == .episode && $0.item.seriesID == seriesID && $0.item.seasonNumber == season
                && $0.item.episodeNumber == number + 1 && $0.state == .ready
        }
        return next.flatMap { savedRecord(forItem: $0.item.id) }
    }

    /// Takes over what you watched on another device since the last local play.
    public func adoptProgress(_ remote: DownloadRemoteProgress, id: UUID) {
        guard var record = ownRecord(id), remote.isNewer(than: record) else { return }
        record.positionSeconds = max(0, min(remote.positionSeconds, record.durationSeconds ?? remote.positionSeconds))
        record.isPlayed = remote.isPlayed
        if let playedAt = remote.playedAt {
            record.lastPlayedAt = playedAt
            // it came from the server, so there is nothing to send back
            record.progressSyncedAt = playedAt
        }
        allRecords[id] = record
        saveBestEffort()
    }

    /// Marks saved files watched or not, also with no server. The next sync
    /// tells the server. A file still on its way has nothing to mark.
    public func setPlayed(_ played: Bool, ids: [UUID]) {
        for id in ids {
            if isPreviewing {
                previewRecords[id]?.isPlayed = played
                previewRecords[id]?.positionSeconds = 0
            } else {
                saveProgress(id: id, position: 0, played: played)
            }
        }
    }

    public func saveProgress(id: UUID, position: Double, played: Bool) {
        guard var record = ownRecord(id), record.state == .ready, position.isFinite else { return }
        record.positionSeconds = max(0, min(position, record.durationSeconds ?? position))
        guard record.positionSeconds != allRecords[id]?.positionSeconds || record.isPlayed != played else { return }
        record.isPlayed = played
        record.lastPlayedAt = Date()
        allRecords[id] = record
        saveBestEffort()
    }

    /// Only unacknowledged progress for the active account.
    public var pendingProgressRecords: [DownloadRecord] {
        records.filter { record in
            guard let date = record.lastPlayedAt else { return false }
            return record.progressSyncedAt.map { $0 < date } ?? true
        }.sorted { ($0.lastPlayedAt ?? .distantPast) < ($1.lastPlayedAt ?? .distantPast) }
    }

    public func markProgressSynced(id: UUID, playedAt: Date) {
        guard var record = ownRecord(id), record.lastPlayedAt == playedAt else { return }
        record.progressSyncedAt = playedAt
        allRecords[id] = record
        saveBestEffort()
    }

    /// Used by the app delegate when iOS wakes the app for a background session.
    public func handleBackgroundEvents(identifier: String, completion: @escaping () -> Void) {
        guard identifier == configuration.identifier, storageAvailable else {
            completion()
            return
        }
        backgroundCompletions.append(completion)
        attachSession()
    }

    // MARK: Session setup and recovery

    private func attachSession() {
        guard session == nil, storageAvailable else { return }
        let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: .main)
        self.session = session
        // Snapshot the generation before requesting the native tasks. New
        // jobs created while the daemon replies cannot be marked missing.
        let attempts = allRecords.values.compactMap { record in
            record.attempt.map { DownloadAttempt(id: record.id, generation: $0) }
        }
        let holdsEvents = configuration.identifier != nil
        settling = Task { [weak self] in
            let existing = await session.allTasks
            self?.reconcile(existing, attempts: attempts)
            // a finished or cancelled task is not in that list. its event comes right after
            if holdsEvents { try? await Task.sleep(for: .seconds(2)) }
        }
    }

    private func reconcile(_ existing: [URLSessionTask], attempts: [DownloadAttempt]) {
        for task in existing {
            guard let task = task as? URLSessionDownloadTask,
                  let attempt = DownloadAttempt(task.taskDescription),
                  let record = allRecords[attempt.id], record.attempt == attempt.generation else {
                task.cancel()
                continue
            }
            // it ended while this list was on its way. its own event says what comes next
            guard task.state != .completed, retryTasks[record.id] == nil else { continue }
            if record.state == .paused || (activationResolved && record.account != account) {
                if let current = tasks[record.id], current.taskIdentifier != task.taskIdentifier {
                    task.cancel()
                } else {
                    task.cancel(byProducingResumeData: { [weak self] data in
                        Task { @MainActor in self?.capturePauseData(data, id: record.id, generation: attempt.generation) }
                    })
                }
                continue
            }
            guard record.state.acceptsTransferEvents else {
                task.cancel()
                continue
            }
            if let current = tasks[attempt.id], current.taskIdentifier != task.taskIdentifier {
                // Keep the already-authoritative task, not a stale duplicate.
                task.cancel()
                continue
            }
            tasks[attempt.id] = task
            if task.state == .suspended {
                task.resume()
            }
            var adopted = record
            let isDelayed = task.earliestBeginDate.map { $0 > Date() } == true && record.wait == .retry
            // a file that moved when the app closed most likely still does. its next bytes will say
            if !isDelayed, networkWait != nil || record.state != .transferring { hold(&adopted) }
            if !isDelayed { adopted.errorMessage = nil }
            adopted.receivedBytes = max(0, task.countOfBytesReceived)
            adopted.bytesPerSecond = 0
            allRecords[record.id] = adopted
        }
        for attempt in attempts {
            guard var record = allRecords[attempt.id], record.attempt == attempt.generation,
                  record.state.acceptsTransferEvents, tasks[record.id] == nil, retryTasks[record.id] == nil else { continue }
            recoverFile(for: record.id)
            record = allRecords[record.id] ?? record
            if record.state.acceptsTransferEvents {
                // Keep the attempt. A pending daemon completion may arrive
                // after this snapshot and still needs to be accepted.
                interrupt(&record)
                allRecords[record.id] = record
            }
        }
        saveBestEffort()
    }

    private func recoverFile(for id: UUID) {
        guard var record = allRecords[id] else { return }
        let url = storage.mediaURL(record)
        if let size = storage.fileSize(at: url), size > 0,
           record.expectedBytes == nil || size == record.expectedBytes,
           record.attempt != nil || record.state == .ready {
            // Only validated successful delegate events publish to this path.
            record.receivedBytes = size
            if record.state != .ready { record.finishedAt = Date() }
            record.state = .ready
            record.errorMessage = nil
            record.attempt = nil
            record.credentialDigest = nil
            try? storage.storeResume(nil, for: record)
        } else if record.state == .queued, record.attempt == nil {
            interrupt(&record)
        } else if record.state == .ready {
            record.state = .failed
            record.receivedBytes = 0
            record.errorMessage = "The saved video file is missing or incomplete."
        }
        allRecords[id] = record
    }

    // MARK: Waiting

    /// Called when Wi-Fi comes or goes. iOS keeps the tasks and continues
    /// them by itself, so only what the records say changes.
    func networkChanged(_ wait: DownloadWait?) {
        guard wait != networkWait else { return }
        networkWait = wait
        for (id, var record) in allRecords where tasks[id] != nil && record.state.acceptsTransferEvents {
            // with the network back, a file that waits for its next try still does
            if wait == nil, record.state != .waiting || record.wait == .retry { continue }
            hold(&record)
            progressSamples[id] = nil
            allRecords[id] = record
        }
        saveBestEffort()
    }

    /// iOS has the file but no byte of it moves: it is in line behind other
    /// files, or no network may carry it.
    private func hold(_ record: inout DownloadRecord) {
        record.state = networkWait == nil ? .queued : .waiting
        record.wait = networkWait
        record.bytesPerSecond = 0
    }

    /// No task is left, and you did not ask for that.
    private func interrupt(_ record: inout DownloadRecord) {
        record.state = .waiting
        record.wait = .interrupted
        record.errorMessage = nil
        record.bytesPerSecond = 0
    }

    /// Bytes give a speed, but their absence sends no event. This looks for
    /// it, so a transfer that stops does not keep its last speed on screen.
    private func watchForStalls() {
        guard stallWatch == nil else { return }
        stallWatch = Task { [weak self] in
            repeat {
                try? await Task.sleep(for: .seconds(3))
            } while !Task.isCancelled && self?.clearStalls(now: Date()) == true
            self?.stallWatch = nil
        }
    }

    /// Returns true while a transfer still needs a look.
    func clearStalls(now: Date) -> Bool {
        var isMoving = false
        for (id, var record) in allRecords where record.state == .transferring {
            guard let sample = progressSamples[id] else { continue }
            if now.timeIntervalSince(sample.date) < 6 {
                isMoving = true
                continue
            }
            progressSamples[id] = nil
            record.bytesPerSecond = 0
            // the last bytes can arrive after the news that the network is gone
            if networkWait != nil { hold(&record) }
            allRecords[id] = record
        }
        return isMoving
    }

    // MARK: Transfer lifecycle

    /// `delay` asks iOS to begin later. It has an effect only in a background session.
    private func start(_ id: UUID, request: URLRequest, permitResume: Bool, delay: TimeInterval? = nil) throws {
        guard var record = transferRecord(id) else { throw DownloadError.notFound }
        attachSession()
        guard let session else { throw DownloadError.unavailableStorage }
        let original = record
        let digest = Self.credentialDigest(request)
        let resumeData = permitResume && record.credentialDigest == digest ? storage.loadResume(record) : nil
        // The daemon can discard its partial file at any time. Reserve the
        // full resource in case the opaque resume request restarts the GET.
        try checkSpace(adding: record.expectedBytes, excluding: record.id)
        let attempt = DownloadAttempt(id: record.id, generation: UUID())
        record.attempt = attempt.generation
        record.credentialDigest = digest
        // iOS moves two files at a time and does not say which. the first bytes do
        hold(&record)
        if delay != nil, networkWait == nil {
            record.state = .waiting
            record.wait = .retry
        }
        // a retry keeps the reason for it
        if delay == nil { record.errorMessage = nil }
        var request = request
        request.httpShouldHandleCookies = false
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        if resumeData == nil {
            try storage.storeResume(nil, for: record)
            record.receivedBytes = 0
        }
        allRecords[id] = record
        do {
            // Durable generation mapping must exist before task.resume().
            try persist()
        } catch {
            allRecords[id] = original
            throw error
        }
        let task: URLSessionDownloadTask
        if let resumeData {
            task = session.downloadTask(withResumeData: resumeData)
            resumedAttempts.insert(attempt)
        } else {
            task = session.downloadTask(with: request)
        }
        if let expectedBytes = record.expectedBytes {
            task.countOfBytesClientExpectsToReceive = max(0, expectedBytes - record.receivedBytes)
        }
        if let delay { task.earliestBeginDate = Date(timeIntervalSinceNow: delay) }
        task.taskDescription = attempt.description
        tasks[id] = task
        requests[id] = request
        progressSamples[id] = nil
        task.resume()
    }

    static func credentialDigest(_ request: URLRequest) -> String {
        // The opaque resume blob can contain the previous request. A changed
        // server token or signed provider URL invalidates it. Only this hash,
        // not the header or provider URL, enters our durable manifest.
        let header = request.value(forHTTPHeaderField: "Authorization") ?? ""
        let identity = (request.url?.absoluteString ?? "") + "\n" + header
        return SHA256.hash(data: Data(identity.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private func capturePauseData(_ data: Data?, id: UUID, generation: UUID) {
        guard let record = allRecords[id], record.attempt == generation, record.state == .paused,
              let data, !data.isEmpty else { return }
        do {
            try storage.storeResume(data, for: record)
        } catch {
            try? storage.storeResume(nil, for: record)
        }
    }

    fileprivate func didWrite(_ task: URLSessionDownloadTask, written: Int64, expected: Int64) {
        guard let attempt = DownloadAttempt(task.taskDescription),
              var record = allRecords[attempt.id], record.attempt == attempt.generation,
              record.state.acceptsTransferEvents else { return }
        let now = Date()
        let old = progressSamples[record.id]
        if let old, now.timeIntervalSince(old.date) < 0.5 { return }
        if let old, written >= old.bytes {
            record.bytesPerSecond = Double(written - old.bytes) / max(0.001, now.timeIntervalSince(old.date))
        }
        record.receivedBytes = max(0, written)
        // A server-reported length is only an estimate; preserve the selected
        // version's known size. Final validation checks the actual response.
        if record.expectedBytes == nil, let response = task.response as? HTTPURLResponse {
            if response.statusCode == 200, expected > 0 {
                record.expectedBytes = expected
            } else if response.statusCode == 206,
                      let range = response.value(forHTTPHeaderField: "Content-Range"),
                      let total = range.split(separator: "/").last.flatMap({ Int64($0) }), total > 0 {
                record.expectedBytes = total
            }
        }
        record.state = .transferring
        record.errorMessage = nil
        progressSamples[record.id] = ProgressSample(date: now, bytes: written)
        allRecords[record.id] = record
        watchForStalls()
        if now.timeIntervalSince(lastProgressSave) > 3 {
            lastProgressSave = now
            saveBestEffort()
        }
    }

    fileprivate func didWait(_ task: URLSessionTask) {
        guard let attempt = DownloadAttempt(task.taskDescription), var record = allRecords[attempt.id],
              record.attempt == attempt.generation, record.state.acceptsTransferEvents else { return }
        // a background session never sends this. the network monitor does its work there
        record.state = .waiting
        record.wait = networkWait ?? .wifi
        record.bytesPerSecond = 0
        allRecords[record.id] = record
        saveBestEffort()
    }

    fileprivate func didFinish(_ task: URLSessionDownloadTask, location: URL) {
        guard let attempt = DownloadAttempt(task.taskDescription), var record = allRecords[attempt.id],
              record.attempt == attempt.generation, record.state.acceptsTransferEvents else { return }
        do {
            guard let size = storage.fileSize(at: location),
                  let url = task.response?.url,
                  DownloadValidation.isValidResponseURL(url, account: record.account, delivery: record.delivery),
                  record.delivery == .serverFile || (record.expectedBytes ?? 0) > 0 else {
                throw DownloadError.invalidResponse
            }
            try DownloadValidation.validate(response: task.response, fileSize: size,
                                            expectedBytes: record.expectedBytes, delivery: record.delivery)
            try storage.prepareRecord(record.id)
            // Move before the delegate returns. Only a validated response is
            // published to this path; that makes a crash before persist recoverable.
            try storage.publish(location, to: storage.mediaURL(record))
            record.state = .ready
            record.finishedAt = Date()
            record.receivedBytes = size
            record.expectedBytes = size
            record.bytesPerSecond = 0
            record.attempt = nil
            record.credentialDigest = nil
            record.errorMessage = nil
            allRecords[record.id] = record
            resumedAttempts.remove(attempt)
            try? storage.storeResume(nil, for: record)
            saveBestEffort()
            finishTracking(record.id)
        } catch let error as DownloadError {
            resumedAttempts.remove(attempt)
            try? storage.storeResume(nil, for: record)
            let status = (task.response as? HTTPURLResponse)?.statusCode
            let retry = status == 429 || (status.map { (500...599).contains($0) } ?? false)
            fail(record, error: error.localizedDescription, retryable: retry, request: task.originalRequest,
                 retryAfter: (task.response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Retry-After"))
        } catch {
            resumedAttempts.remove(attempt)
            fail(record, error: DownloadError.unavailableStorage.localizedDescription, retryable: false)
        }
    }

    fileprivate func didComplete(_ task: URLSessionTask, error: Error?) {
        guard let attempt = DownloadAttempt(task.taskDescription), let record = allRecords[attempt.id],
              record.attempt == attempt.generation else { return }
        let wasResuming = resumedAttempts.remove(attempt) != nil
        let nsError = error as NSError?
        if record.state == .paused {
            capturePauseData(nsError?.userInfo[NSURLSessionDownloadTaskResumeData] as? Data,
                             id: record.id, generation: attempt.generation)
            return
        }
        // didFinish marked successful or HTTP-failed jobs before this callback.
        guard record.state.acceptsTransferEvents, retryTasks[record.id] == nil else { return }
        if let data = nsError?.userInfo[NSURLSessionDownloadTaskResumeData] as? Data {
            try? storage.storeResume(data, for: record)
        } else {
            try? storage.storeResume(nil, for: record)
        }
        let urlCode = (error as? URLError)?.code
        let temporary: Set<URLError.Code> = [.networkConnectionLost, .timedOut, .notConnectedToInternet,
                                              .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed,
                                              .resourceUnavailable, .cannotDecodeRawData]
        let suspended = nsError?.userInfo[NSURLErrorBackgroundTaskCancelledReasonKey] != nil
        if suspended || urlCode == .cancelled {
            // you did not pause it, so it must not say so. the app resumes it when it opens
            var stopped = record
            interrupt(&stopped)
            allRecords[record.id] = stopped
            saveBestEffort()
            finishTracking(record.id)
            return
        }
        // A stale/unusable resume blob has no data in the next attempt. Retry
        // using the fresh authorized GET rather than parsing the opaque blob.
        let transientNetworkError = urlCode.map { temporary.contains($0) } == true
        if wasResuming && !transientNetworkError { try? storage.storeResume(nil, for: record) }
        let retryable = transientNetworkError || (error != nil && wasResuming)
        fail(record, error: DownloadError.message(for: urlCode), retryable: retryable, request: task.originalRequest)
    }

    /// `original` is the task's own request. After iOS relaunches the app in
    /// the background it is the only one there is.
    private func fail(_ record: DownloadRecord, error: String, retryable: Bool, request original: URLRequest? = nil,
                      retryAfter: String? = nil) {
        var updated = record
        updated.bytesPerSecond = 0
        updated.errorMessage = error
        tasks[record.id] = nil
        progressSamples[record.id] = nil
        let serverDelay = Self.retryDelay(retryAfter) ?? 0
        if retryable, updated.retryCount < 3, serverDelay <= 24 * 60 * 60,
           let request = requests[record.id] ?? retryRequest(original, for: record),
           transferRecord(record.id) != nil, let generation = record.attempt {
            updated.state = .waiting
            updated.wait = .retry
            updated.retryCount += 1
            allRecords[record.id] = updated
            saveBestEffort()
            let delay = max(Double(1 << updated.retryCount) + Double.random(in: 0...0.5),
                            serverDelay)
            if configuration.identifier != nil {
                // iOS counts the delay. it suspends the app within seconds, and a
                // timer in here would stop with it.
                restart(record.id, request: request, delay: delay)
                return
            }
            retryTasks[record.id] = Task { [weak self] in
                do { try await Task.sleep(for: .seconds(delay)) } catch { return }
                guard let self, self.transferRecord(record.id)?.attempt == generation,
                      self.transferRecord(record.id)?.state == .waiting else { return }
                self.retryTasks[record.id] = nil
                self.restart(record.id, request: request, delay: nil)
            }
            return
        }
        updated.state = .failed
        allRecords[record.id] = updated
        saveBestEffort()
        finishTracking(record.id)
    }

    private func restart(_ id: UUID, request: URLRequest, delay: TimeInterval?) {
        do {
            try start(id, request: request, permitResume: true, delay: delay)
        } catch {
            guard var failed = allRecords[id] else { return }
            failed.state = .failed
            failed.bytesPerSecond = 0
            failed.errorMessage = (error as? DownloadError)?.localizedDescription ?? "The download could not restart."
            allRecords[id] = failed
            saveBestEffort()
            finishTracking(id)
        }
    }

    /// The request of a task from an earlier run, for a new try. Nil when it
    /// is not one that this record may send.
    private func retryRequest(_ original: URLRequest?, for record: DownloadRecord) -> URLRequest? {
        guard var request = original else { return nil }
        // a continued task asks for the rest of the file. a new try can start over
        for header in ["Range", "If-Range"] { request.setValue(nil, forHTTPHeaderField: header) }
        guard DownloadValidation.isValidRequest(request, account: record.account, sourceID: record.mediaSourceID,
                                                delivery: record.delivery) else { return nil }
        return request
    }

    private static func retryDelay(_ header: String?) -> Double? {
        guard let header else { return nil }
        if let seconds = Double(header), seconds.isFinite { return max(0, seconds) }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return formatter.date(from: header).map { max(0, $0.timeIntervalSinceNow) }
    }

    private func finishTracking(_ id: UUID) {
        tasks[id] = nil
        requests[id] = nil
        retryTasks.removeValue(forKey: id)?.cancel()
        progressSamples[id] = nil
    }

    fileprivate func redirectRequest(for task: URLSessionTask, request: URLRequest) -> URLRequest? {
        if let attempt = DownloadAttempt(task.taskDescription) {
            guard let record = allRecords[attempt.id], record.attempt == attempt.generation,
                  record.state.acceptsTransferEvents else { return nil }
            if record.delivery == .authorizedRemote {
                guard DownloadValidation.isAuthorizedRemoteRequest(request, allowRange: true) else { return nil }
                var sanitized = request
                sanitized.httpShouldHandleCookies = false
                return sanitized
            }
        }
        // Original Jellyfin and metadata requests may only redirect within
        // the same server origin. Never forward server authorization elsewhere.
        guard let origin = task.originalRequest?.url, let next = request.url,
              DownloadValidation.sameOrigin(origin, next) else { return nil }
        return request
    }

    fileprivate func backgroundEventsFinished() {
        saveBestEffort()
        let completions = backgroundCompletions
        backgroundCompletions.removeAll()
        guard let beforeSuspension else { return completions.forEach { $0() } }
        Task {
            await beforeSuspension()
            completions.forEach { $0() }
        }
    }

    // MARK: Preview library

    /// Replaces the library with sample records, for design review and
    /// screenshots without a server. Samples are never saved, have no
    /// media file and draw their artwork from the given URLs. Transfers
    /// advance on their own, so rings fill and finish.
    public func showPreview(_ samples: [DownloadPreviewSample]) {
        previewRecords = [:]
        previewArtwork = [:]
        let account = DownloadPreviewSample.account
        for (index, sample) in samples.enumerated() {
            let plan = JellyfinDownloadPlan(
                account: account, item: sample.item, mediaSourceID: sample.item.id, container: "mkv",
                technicalLine: sample.technicalLine, versionTitle: sample.versionTitle,
                expectedBytes: sample.expectedBytes, durationSeconds: sample.durationSeconds,
                streams: [], chapters: [], request: URLRequest(url: account.server)
            )
            var record = DownloadRecord(plan: plan, createdAt: Date(timeIntervalSinceNow: Double(index - samples.count)))
            record.state = sample.state
            if sample.state == .waiting { record.wait = sample.wait ?? .wifi }
            record.receivedBytes = Int64(Double(sample.expectedBytes) * min(1, max(0, sample.received)))
            record.bytesPerSecond = sample.state == .transferring ? sample.bytesPerSecond : 0
            record.positionSeconds = (sample.durationSeconds ?? 0) * min(1, max(0, sample.watched))
            record.isPlayed = sample.isPlayed
            record.errorMessage = sample.state == .failed ? "Could not reach the server." : nil
            previewRecords[record.id] = record
            previewArtwork[record.id] = sample.artwork
        }
        isPreviewing = true
        previewTicker?.cancel()
        previewTicker = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(500))
                self?.advancePreview(by: 0.5)
            }
        }
    }

    /// Moves sample transfers forward. A finished transfer starts the next
    /// queued sample.
    func advancePreview(by seconds: Double) {
        for (id, var record) in previewRecords where record.state == .transferring {
            let expected = record.expectedBytes ?? 0
            record.receivedBytes = min(expected, record.receivedBytes + Int64(record.bytesPerSecond * seconds))
            if record.receivedBytes >= expected {
                record.state = .ready
                record.bytesPerSecond = 0
            }
            previewRecords[id] = record
        }
        if !previewRecords.values.contains(where: { $0.state == .transferring }),
           let next = previewRecords.values.filter({ $0.state == .queued }).min(by: { $0.createdAt < $1.createdAt }) {
            setPreviewState(next.id, .transferring)
        }
    }

    private func setPreviewState(_ id: UUID, _ state: DownloadState) {
        guard var record = previewRecords[id] else { return }
        record.state = state
        record.errorMessage = nil
        let expected = Double(record.expectedBytes ?? 0)
        // About two minutes for a whole file, so a demo ring visibly moves.
        record.bytesPerSecond = state == .transferring ? max(1, expected / 120) : 0
        previewRecords[id] = record
    }

    // MARK: Optional metadata assets

    private func openSidecarSession() -> URLSession {
        if let sidecarSession { return sidecarSession }
        let config = URLSessionConfiguration.ephemeral
        // the video waits for wi-fi, but a few small pictures do not, as everywhere else in the app.
        // a file that waits had no poster on the lock screen
        config.allowsConstrainedNetworkAccess = configuration.allowsConstrainedNetworkAccess
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.httpCookieAcceptPolicy = .never
        config.urlCredentialStorage = nil
        config.timeoutIntervalForResource = 60
        if let protocolClasses = configuration.protocolClasses {
            config.protocolClasses = protocolClasses
        }
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: .main)
        sidecarSession = session
        return session
    }

    private func fetchSidecars(for id: UUID, plan: JellyfinDownloadPlan) {
        guard !plan.artworkRequests.isEmpty || !plan.subtitleRequests.isEmpty else { return }
        let sidecarSession = openSidecarSession()
        sidecarTasks[id] = Task { [weak self] in
            // Sequential subtitle requests avoid Jellyfin's concurrent
            // extraction edge cases. Media transfer does not wait for them.
            defer { self?.sidecarTasks[id] = nil }
            var isComplete = true
            // The poster first: Downloads shows it while the rest arrive.
            for kind in DownloadArtwork.allCases {
                guard !Task.isCancelled, self?.ownRecord(id) != nil else { return }
                guard let request = plan.artworkRequests[kind] else { continue }
                let answer = await Self.picture(kind, session: sidecarSession, request: request, server: plan.account.server)
                guard !Task.isCancelled else { return }
                switch answer {
                case .saved(let data): if self?.storeArtwork(data, kind: kind, id: id) != true { isComplete = false }
                case .none: break
                case .failed: isComplete = false
                }
            }
            if isComplete, let self, var record = self.ownRecord(id) {
                record.artworkRevision = plan.artworkRevision
                self.allRecords[id] = record
                self.saveBestEffort()
            }
            for subtitle in plan.subtitleRequests {
                guard !Task.isCancelled, self?.ownRecord(id) != nil else { return }
                guard let origin = subtitle.request.url, DownloadValidation.sameOrigin(plan.account.server, origin),
                      case .data(let data) = await Self.sidecarData(session: sidecarSession, request: subtitle.request, limit: 4 * 1024 * 1024),
                      !Task.isCancelled, Self.isWebVTT(data), let self, var record = self.ownRecord(id) else { continue }
                do {
                    try self.storage.storeSidecar(data, at: self.storage.subtitleURL(record, index: subtitle.streamIndex))
                    record.subtitles.removeAll { $0.streamIndex == subtitle.streamIndex }
                    record.subtitles.append(SavedDownloadSubtitle(streamIndex: subtitle.streamIndex, language: subtitle.language,
                                                                  title: subtitle.title, codec: subtitle.codec,
                                                                  isForced: subtitle.isForced, isDefault: subtitle.isDefault))
                    self.allRecords[id] = record
                    self.saveBestEffort()
                } catch {}
            }
        }
    }

    private func storeArtwork(_ data: Data, kind: DownloadArtwork, id: UUID) -> Bool {
        guard var record = ownRecord(id) else { return false }
        do {
            try storage.storeSidecar(data, at: storage.artworkURL(record, kind: kind))
        } catch {
            return false
        }
        if kind == .poster {
            record.posterAvailable = true
        } else {
            record.artwork = (record.artwork ?? []).union([kind])
        }
        allRecords[id] = record
        saveBestEffort()
        return true
    }

    /// Whether a download's pictures did not all arrive, or came from another
    /// metadata source than `revision`.
    public func needsArtwork(_ id: UUID, revision: Int) -> Bool {
        guard !isPreviewing, sidecarTasks[id] == nil, let record = ownRecord(id) else { return false }
        return record.artworkRevision != revision
    }

    /// Loads the pictures of `plan` and puts them in place of the saved ones,
    /// all at once, so a card never mixes two sources. When some do not
    /// arrive, the saved ones stay.
    public func replaceArtwork(of id: UUID, with plan: DownloadArtworkPlan) async {
        guard sidecarTasks[id] == nil, ownRecord(id)?.account == plan.account else { return }
        let session = openSidecarSession()
        let task = Task { [weak self] in
            defer { self?.sidecarTasks[id] = nil }
            var pictures: [DownloadArtwork: Data] = [:]
            var isComplete = plan.revision != nil
            for kind in DownloadArtwork.allCases {
                guard let request = plan.requests[kind] else { continue }
                let answer = await Self.picture(kind, session: session, request: request, server: plan.account.server)
                guard !Task.isCancelled else { return }
                switch answer {
                case .saved(let data): pictures[kind] = data
                case .none: break
                case .failed: isComplete = false
                }
            }
            self?.commitArtwork(pictures, isComplete: isComplete, plan: plan, id: id)
        }
        sidecarTasks[id] = task
        await task.value
    }

    private func commitArtwork(_ pictures: [DownloadArtwork: Data], isComplete: Bool, plan: DownloadArtworkPlan, id: UUID) {
        guard let old = ownRecord(id) else { return }
        var record = old
        if isComplete { record.artworkRevision = plan.revision }
        // an incomplete set is still better than an empty card. a source with no poster is not
        // better than the poster we have
        let replaces = pictures[.poster] != nil ? isComplete || !old.posterAvailable : !old.posterAvailable && !pictures.isEmpty
        if replaces {
            record.artworkVersion = (old.artworkVersion ?? 0) + 1
            do {
                for (kind, data) in pictures { try storage.storeSidecar(data, at: storage.artworkURL(record, kind: kind)) }
            } catch {
                for kind in pictures.keys { try? storage.removeFile(storage.artworkURL(record, kind: kind)) }
                return
            }
            record.posterAvailable = pictures[.poster] != nil
            record.artwork = Set(pictures.keys).subtracting([.poster])
            record.artworkTitle = plan.title
        }
        guard record != old else { return }
        allRecords[id] = record
        // the old files go only once no saved record names them
        guard (try? persist()) != nil, replaces else { return }
        for kind in DownloadArtwork.allCases { try? storage.removeFile(storage.artworkURL(old, kind: kind)) }
    }

    /// Artwork may come from the signed-in Jellyfin server or from a
    /// credential-free public HTTPS metadata host (TMDB, Metahub). Never allow
    /// Authorization or other credentials on off-origin requests.
    nonisolated static func isAllowedArtworkRequest(_ request: URLRequest, server: URL) -> Bool {
        guard let origin = request.url else { return false }
        if DownloadValidation.sameOrigin(server, origin) { return true }
        guard let components = URLComponents(url: origin, resolvingAgainstBaseURL: false),
              components.scheme?.lowercased() == "https",
              components.host?.isEmpty == false,
              components.user == nil, components.password == nil, components.fragment == nil,
              request.httpMethod == nil || request.httpMethod == "GET" else {
            return false
        }
        let forbiddenHeaders = Set(["authorization", "cookie", "proxy-authorization",
                                    "x-emby-token", "x-mediabrowser-token"])
        return (request.allHTTPHeaderFields ?? [:]).keys.allSatisfy {
            !forbiddenHeaders.contains($0.lowercased())
        }
    }

    private enum Picture {
        case saved(Data)
        /// The server has no such picture, or it is not one we can use.
        case none
        /// No answer for now. Worth another try later.
        case failed
    }

    private static func picture(_ kind: DownloadArtwork, session: URLSession, request: URLRequest, server: URL) async -> Picture {
        guard isAllowedArtworkRequest(request, server: server) else { return .none }
        var request = request
        request.httpShouldHandleCookies = false
        let redirects = ArtworkRedirects(server: server, width: kind.maxWidth)
        switch await sidecarData(session: session, request: request, limit: 8 * 1024 * 1024, redirects: redirects) {
        case .data(let data): return isImage(data) ? .saved(data) : .none
        case .status(let status):
            return (300..<500).contains(status) && ![401, 403, 408, 425, 429].contains(status) ? .none : .failed
        case .tooLarge: return .none
        case .failed: return .failed
        }
    }

    private enum SidecarAnswer {
        case data(Data)
        case status(Int)
        case tooLarge
        case failed
    }

    /// `redirects` decides where a picture may come from. Without it, the
    /// answer must come from the address that was asked.
    @concurrent
    private static func sidecarData(session: URLSession, request: URLRequest, limit: Int,
                                    redirects: ArtworkRedirects? = nil) async -> SidecarAnswer {
        // Stream small metadata responses with a hard upper bound, never
        // hold an unbounded response in memory.
        do {
            let (bytes, response) = try await session.bytes(for: request, delegate: redirects)
            guard let http = response as? HTTPURLResponse, let origin = request.url, let final = http.url else { return .failed }
            guard http.statusCode == 200 else { return .status(http.statusCode) }
            guard redirects != nil || DownloadValidation.sameOrigin(origin, final) else { return .failed }
            guard http.expectedContentLength <= Int64(limit) else { return .tooLarge }
            var data = Data()
            data.reserveCapacity(min(limit, max(0, Int(http.expectedContentLength))))
            for try await byte in bytes {
                guard data.count < limit else { return .tooLarge }
                data.append(byte)
            }
            return data.isEmpty ? .failed : .data(data)
        } catch {
            return .failed
        }
    }

    private static func isWebVTT(_ data: Data) -> Bool {
        data.starts(with: "WEBVTT".utf8) || data.starts(with: [0xef, 0xbb, 0xbf] + Array("WEBVTT".utf8))
    }

    private static func isImage(_ data: Data) -> Bool {
        data.starts(with: [0xff, 0xd8, 0xff]) || // JPEG
        data.starts(with: [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]) || // PNG
        data.starts(with: "GIF8".utf8) ||
        (data.starts(with: "RIFF".utf8) && data.dropFirst(8).starts(with: "WEBP".utf8))
    }

    // MARK: Durable metadata and disk admission

    private func ownRecord(_ id: UUID) -> DownloadRecord? {
        guard let account, let record = allRecords[id], record.account == account else { return nil }
        return record
    }

    /// A record whose transfer may go on. iOS can wake the app for a transfer
    /// before anything restores the account, and a retry must not wait for that.
    private func transferRecord(_ id: UUID) -> DownloadRecord? {
        activationResolved ? ownRecord(id) : allRecords[id]
    }

    private func requireStorage() throws {
        guard storageAvailable else { throw DownloadError.unavailableStorage }
    }

    private func persist() throws {
        try storage.save(allRecords.values.sorted { $0.createdAt < $1.createdAt })
    }

    private func saveBestEffort() {
        // Keep the record in memory on a transient write failure. Do not
        // turn an already-loaded store into an empty or irrecoverable library.
        try? persist()
    }

    private func checkSpace(adding bytes: Int64?, excluding: UUID? = nil) throws {
        guard let available = storage.capacity() else { return }
        let outstanding = allRecords.values.filter {
            $0.id != excluding && $0.state.acceptsTransferEvents
        }.reduce(Int64(0)) { sum, record in
            let remaining = max(0, (record.expectedBytes ?? 0) - record.receivedBytes)
            let (next, overflow) = sum.addingReportingOverflow(remaining)
            return overflow ? Int64.max : next
        }
        let margin = Int64(64 * 1024 * 1024)
        guard available > margin, outstanding <= available - margin,
              (bytes ?? 0) <= available - margin - outstanding else { throw DownloadError.insufficientSpace }
    }
}

/// Follows a picture to where it really is. Some servers, such as AIOStreams,
/// keep no images: they answer every image request with a redirect to TMDB,
/// Metahub or another public host. The app's own image loader follows it, and
/// a download must save the same picture.
///
/// Another host gets a new request with nothing from the first one, so the
/// account's token never leaves its server.
final class ArtworkRedirects: NSObject, URLSessionTaskDelegate {
    private let server: URL
    private let width: Int

    init(server: URL, width: Int) {
        self.server = server
        self.width = width
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        Self.next(request, server: server, width: width)
    }

    static func next(_ request: URLRequest, server: URL, width: Int) -> URLRequest? {
        guard let url = request.url else { return nil }
        if DownloadValidation.sameOrigin(server, url) { return request }
        var clean = URLRequest(url: ArtworkURL.saved(url, width: width), cachePolicy: request.cachePolicy,
                               timeoutInterval: request.timeoutInterval)
        clean.httpShouldHandleCookies = false
        return DownloadManager.isAllowedArtworkRequest(clean, server: server) ? clean : nil
    }
}

/// The main operation queue is explicit at session initialization. Synchronous
/// delivery preserves ordering and lets us move the temporary file before
/// URLSession removes it.
@MainActor
private final class DownloadSessionDelegate: NSObject, URLSessionDownloadDelegate {
    weak var manager: DownloadManager?

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask,
                                didWriteData bytesWritten: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        MainActor.assumeIsolated {
            manager?.didWrite(downloadTask, written: totalBytesWritten, expected: totalBytesExpectedToWrite)
        }
    }

    nonisolated func urlSession(_ session: URLSession, taskIsWaitingForConnectivity task: URLSessionTask) {
        MainActor.assumeIsolated { manager?.didWait(task) }
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        MainActor.assumeIsolated { manager?.didFinish(downloadTask, location: location) }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        MainActor.assumeIsolated { manager?.didComplete(task, error: error) }
    }

    nonisolated func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        MainActor.assumeIsolated { manager?.backgroundEventsFinished() }
    }

    // Foreground tests use a normal session. Reject cross-origin redirects
    // when Foundation delivers this callback. Background sessions can follow
    // redirects without invoking it; completion validation also checks origin.
    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                                newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        MainActor.assumeIsolated {
            completionHandler(manager?.redirectRequest(for: task, request: request))
        }
    }
}
