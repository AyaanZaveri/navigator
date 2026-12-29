#if os(iOS)
import NavigatorKit
import SwiftUI
import UIKit

// parity: downloads.background
extension AppModel {
    /// The signed-in account that owns local downloads, or nil when signed out.
    var downloadAccount: DownloadAccount? { service?.downloadAccount }
}

extension DownloadManager {
    /// The records the signed-in account can see, or every sample while
    /// the preview library is on.
    func records(for account: DownloadAccount?) -> [DownloadRecord] {
        if isPreviewing { return records }
        guard let account else { return [] }
        return records.filter { $0.account == account }
    }

    /// The record a title's controls show. When several versions of one
    /// title are saved, the one that needs attention wins: an active
    /// transfer, then a paused or failed one, then a ready file.
    func record(forItem itemID: String, account: DownloadAccount?) -> DownloadRecord? {
        records(for: account)
            .filter { $0.item.id == itemID }
            .min { $0.state.displayOrder < $1.state.displayOrder }
    }

    /// Resolves the authorized file and adds it to the queue. A nil source
    /// takes the server's default version.
    func start(_ item: MediaItem, sourceID: String?, service: JellyfinService,
               metadata: MetadataClient? = nil) async throws {
        let plan = try await service.downloadPlan(for: item, mediaSourceID: sourceID, metadata: metadata)
        try enqueue(plan)
        DownloadDetailsLoader.shared.fill()
    }

    /// Resumes or retries with a freshly signed request. A sample in the
    /// preview library needs no server.
    func resume(_ record: DownloadRecord, service: JellyfinService?) async throws {
        if isPreviewing { return try resume(record.id, request: URLRequest(url: record.account.server)) }
        guard let service else { throw DownloadResumeError.signedOut }
        let request = try await service.downloadRequest(for: record)
        try resume(record.id, request: request)
    }

    /// Pauses every file of a title that is on its way.
    func pause(_ title: DownloadTitle) {
        for record in title.pending where DownloadRingAction(record, canResume: canResume(record.id)) == .pause {
            pause(record.id)
        }
    }

    /// Resumes or retries every file of a title that stands still. One file
    /// that cannot start does not hold back the rest; its error comes last.
    func resume(_ title: DownloadTitle, service: JellyfinService?) async throws {
        var failure: (any Error)?
        for record in title.pending where DownloadRingAction(record, canResume: canResume(record.id)) == .resume {
            do { try await resume(record, service: service) } catch { failure = failure ?? error }
        }
        if let failure { throw failure }
    }

    /// Goes on with the files that iOS stopped, such as when you force quit
    /// the app. You did not pause them, so you do not have to resume them.
    /// A file that cannot start stays as it is until the next time.
    func resumeInterrupted(service: JellyfinService?) async {
        guard let service, !isPreviewing else { return }
        let stopped = await interruptedRecords()
        // iOS can start the app with nobody looking. a force quit means stop until you come
        // back, and the "Paused" card it left cannot change from there
        guard UIApplication.shared.applicationState != .background else { return }
        for record in stopped where isStalled(record.id) {
            try? await resume(record, service: service)
        }
    }
}

enum DownloadResumeError: LocalizedError {
    case signedOut

    var errorDescription: String? { "Sign in to Jellyfin to resume this download." }
}

extension DownloadState {
    /// Sort order for the record a title shows.
    var displayOrder: Int {
        switch self {
        case .transferring: 0
        case .queued: 1
        case .waiting: 2
        case .paused: 3
        case .failed: 4
        case .ready: 5
        }
    }
}

/// Plays one success haptic, or one failure haptic, and tells VoiceOver, when a download finishes
/// while the app is open, wherever you are in it. Rings on screen show the
/// visual side.
/// It lives in its own view so progress updates redraw only this.
struct DownloadFinishHaptic: View {
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(HapticsService.self) private var haptics

    var body: some View {
        let records = downloads.records(for: app.downloadAccount)
        let pending = Set(records.filter { $0.state != .ready }.map(\.id))
        let failed = Set(records.filter { $0.state == .failed }.map(\.id))
        Color.clear
            // a failed download stays in `pending`, so its own set tells when
            // one new file fails. a retry that fails again counts as new
            .onChange(of: failed) { old, new in
                guard !new.subtracting(old).isEmpty else { return }
                haptics.play(.failure)
            }
            .onChange(of: pending) { old, new in
                let finished = old.subtracting(new)
                let ready = records.filter { finished.contains($0.id) && $0.state == .ready }
                guard let first = ready.first else { return }
                haptics.play(.success)
                AccessibilityNotification.Announcement(ready.count == 1
                    ? "\(first.item.name) downloaded"
                    : "\(ready.count) downloads finished").post()
            }
            .accessibilityHidden(true)
    }
}

/// A title's menu buttons: pause while files move, and resume or retry the
/// ones that stand still. Both show when a title has both.
struct DownloadTransferButtons: View {
    let title: DownloadTitle
    let pause: () -> Void
    let resume: () -> Void

    @Environment(DownloadManager.self) private var downloads

    var body: some View {
        let actions = title.pending.map { ($0, DownloadRingAction($0, canResume: downloads.canResume($0.id))) }
        let moving = actions.count { $0.1 == .pause }
        let stopped = actions.filter { $0.1 == .resume }.map(\.0)
        if moving > 0 {
            Button(moving == 1 ? "Pause download" : "Pause downloads", systemImage: "pause.fill", action: pause)
        }
        if !stopped.isEmpty {
            let retries = stopped.contains { $0.state == .failed }
            Button(retries ? (stopped.count == 1 ? "Retry download" : "Retry downloads")
                       : (stopped.count == 1 ? "Resume download" : "Resume downloads"),
                   systemImage: retries ? "arrow.clockwise" : "arrow.down.circle", action: resume)
        }
    }
}

/// What tapping a ring does for a record in its current state.
enum DownloadRingAction {
    case pause
    case resume
    case play

    init(_ record: DownloadRecord, canResume: Bool) {
        switch record.state {
        case .ready: self = .play
        case .transferring, .queued: self = .pause
        case .waiting: self = canResume ? .resume : .pause
        case .paused, .failed: self = .resume
        }
    }

    func title(for record: DownloadRecord) -> String {
        switch self {
        case .pause: "Pause download"
        case .resume: record.state == .failed ? "Retry download" : "Resume download"
        case .play: record.isPlayed || record.positionSeconds == 0 ? "Play offline" : "Resume offline"
        }
    }
}
#endif
