#if os(iOS)
@preconcurrency import ActivityKit
import NavigatorKit
import OSLog
import UIKit

// parity: downloads.notifications
/// Runs the downloads Live Activity: one card on the Lock Screen and in the
/// Dynamic Island for every file on its way.
///
/// iOS lets an app start an activity only while it is open, but update and
/// end one at any time it runs. In the background it runs for about 30
/// seconds, then again when the transfers end. The last update before the
/// pause carries a time range, so the card keeps moving with no app behind it.
@MainActor
final class DownloadActivityController {
    static let shared = DownloadActivityController()

    private typealias DownloadActivity = Activity<DownloadActivityAttributes>

    private let downloads = DownloadManager.shared
    private let log = Logger(subsystem: "app.navigator.apple", category: "DownloadActivity")
    private var model: AppModel?
    private var batch = DownloadActivityBatch()
    private var activity: DownloadActivity?
    private var shown: DownloadActivityContent?
    private var posters: (ids: [UUID], backdrop: URL?, count: Int, images: DownloadActivityPoster.Encoded, hasBackdrop: Bool)?
    /// You swiped the card away, so it stays away until the next batch.
    private var isDismissed = false
    private var scheduled: Task<Void, Never>?
    private var running: Task<Void, Never>?
    private var dismissalWatch: Task<Void, Never>?
    private var lastRefresh = Date.distantPast
    /// iOS lets the card's button start an activity with the app in the background.
    private var isPerformingIntent = false

    private static let batchKey = "navigator.downloads.activityBatch"
    /// The files a "Download failed" card can retry. The batch is over by then.
    private static let failedKey = "navigator.downloads.activityFailed"

    /// Called once at launch, also when iOS launches the app in the
    /// background, where no screen appears.
    func start(model: AppModel) {
        guard self.model == nil else { return }
        self.model = model
        DownloadActivityActions.handler = { [weak self] in await self?.perform($0) }
        downloads.beforeSuspension = { [weak self] in await self?.refresh(force: true) }
        if !downloads.isPreviewing, let data = UserDefaults.standard.data(forKey: Self.batchKey) {
            batch = (try? JSONDecoder().decode(DownloadActivityBatch.self, from: data)) ?? batch
        }
        adoptLeftover()

        let center = NotificationCenter.default
        center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.enterBackground() }
        }
        center.addObserver(forName: UIApplication.willTerminateNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.stopForForceQuit() }
        }
        center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.becomeActive() }
        }
        observe()
        schedule()
    }

    // MARK: Following the records

    private func observe() {
        withObservationTracking {
            _ = downloads.activityRecords
        } onChange: { [weak self] in
            // the change is not applied yet when this runs.
            Task { @MainActor in
                self?.observe()
                self?.schedule()
            }
        }
    }

    /// Progress arrives twice a second for each file. One look a second is enough.
    private func schedule() {
        guard scheduled == nil else { return }
        let wait = max(0, 1 - Date().timeIntervalSince(lastRefresh))
        scheduled = Task {
            try? await Task.sleep(for: .seconds(wait))
            scheduled = nil
            await refresh()
        }
    }

    /// Brings the card in line with the records. Calls run one at a time, so
    /// an old state cannot land after a newer one.
    private func refresh(force: Bool = false) async {
        let previous = running
        let task = Task {
            await previous?.value
            await apply(force: force)
        }
        running = task
        await task.value
    }

    private func apply(force: Bool) async {
        let now = Date()
        lastRefresh = now
        let before = batch.ids
        let content = batch.update(records: downloads.activityRecords, isStalled: downloads.isStalled, now: now)
        if batch.ids != before { saveBatch() }

        guard let content else {
            // every file was removed, or another account signed in.
            isDismissed = false
            await end(nil)
            return
        }
        if content.isFinal {
            isDismissed = false
            let failed = downloads.activityRecords.filter { before.contains($0.id) && $0.state == .failed }
            UserDefaults.standard.set(failed.map(\.id.uuidString), forKey: Self.failedKey)
            await finish(content)
            return
        }
        if let activity, activity.activityState == .active || activity.activityState == .stale {
            await loadPosters(for: content)
            let hasNewPosters = posters != nil && activity.content.state.posters != posters?.images.data
            guard force || hasNewPosters || shown.map({ content.isWorthSending(after: $0, now: now) }) ?? true else { return }
            shown = content
            await activity.update(card(content))
        } else {
            await begin(content)
        }
    }

    private func begin(_ content: DownloadActivityContent) async {
        guard !isDismissed, content.phase == .downloading || content.phase == .waiting,
              UIApplication.shared.applicationState != .background || isPerformingIntent,
              ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        await loadPosters(for: content)
        do {
            let activity = try DownloadActivity.request(attributes: DownloadActivityAttributes(), content: card(content))
            shown = content
            follow(activity)
            clearEndedCards()
        } catch {
            // the downloads go on without a card.
            log.error("The Live Activity did not start: \(error.localizedDescription, privacy: .public)")
        }
    }

    private func finish(_ content: DownloadActivityContent) async {
        guard let activity else { return }
        // in the app, the ring and the haptic already say so.
        guard UIApplication.shared.applicationState == .background else { return await end(nil) }
        await loadPosters(for: content)
        let final = card(content)
        await withBackgroundTime {
            let title: LocalizedStringResource = switch (content.phase, content.fileCount) {
            case (.finished, _): "Download finished"
            case (_, 1): "Download failed"
            default: "\(content.failedCount) of \(content.fileCount) downloads failed"
            }
            let alert = AlertConfiguration(title: title, body: "\(content.title)", sound: .default)
            await activity.update(final, alertConfiguration: alert)
            // an ended activity leaves the island at once, which would cut the alert short.
            try? await Task.sleep(for: .seconds(5))
            await end(final)
        }
    }

    /// With a last card, the Lock Screen keeps it for 15 minutes.
    private func end(_ last: ActivityContent<DownloadActivityAttributes.ContentState>?) async {
        dismissalWatch?.cancel()
        dismissalWatch = nil
        shown = nil
        posters = nil
        guard let activity else { return }
        self.activity = nil
        await activity.end(last, dismissalPolicy: last == nil ? .immediate : .after(Date(timeIntervalSinceNow: 15 * 60)))
    }

    private func follow(_ activity: DownloadActivity) {
        self.activity = activity
        dismissalWatch?.cancel()
        dismissalWatch = Task { [weak self] in
            for await state in activity.activityStateUpdates where state == .dismissed {
                self?.isDismissed = true
                self?.activity = nil
                self?.shown = nil
            }
        }
    }

    /// An activity outlives the app. Take the running one over, and clear any other.
    private func adoptLeftover() {
        for leftover in DownloadActivity.activities {
            if activity == nil, leftover.activityState == .active || leftover.activityState == .stale {
                follow(leftover)
            } else if leftover.activityState != .ended {
                Task { await leftover.end(nil, dismissalPolicy: .immediate) }
            }
        }
    }

    private func saveBatch() {
        guard !downloads.isPreviewing else { return }
        UserDefaults.standard.set(try? JSONEncoder().encode(batch), forKey: Self.batchKey)
    }

    // MARK: App state

    private func enterBackground() {
        Task {
            await withBackgroundTime {
                await refresh(force: true)
                // you paused in the app, so there is nothing to follow outside it.
                if shown?.phase == .paused { return await end(nil) }
                // use the time iOS gives to keep the estimate close to the real speed.
                while activity != nil, UIApplication.shared.applicationState == .background,
                      UIApplication.shared.backgroundTimeRemaining > 6 {
                    try? await Task.sleep(for: .seconds(1))
                }
                if UIApplication.shared.applicationState == .background { await refresh(force: true) }
            }
        }
    }

    /// You force quit the app, so iOS cancels its downloads. The card would
    /// go on counting down, so it says that they stand still. Its button can
    /// still resume them. iOS sends this only while the app runs; a suspended
    /// app gets no word, and its card ends at the stale date.
    private func stopForForceQuit() {
        guard let activity, var last = batch.update(records: downloads.activityRecords, isStalled: downloads.isStalled),
              !last.isFinal else { return }
        last.phase = .paused
        last.wait = nil
        last.projection = nil
        let final = card(last)
        let ended = DispatchSemaphore(value: 0)
        // off the main thread, which waits here. the process ends when this returns
        Task.detached {
            await activity.end(final, dismissalPolicy: .after(Date(timeIntervalSinceNow: 15 * 60)))
            ended.signal()
        }
        _ = ended.wait(timeout: .now() + 2)
    }

    private func becomeActive() {
        // a "Downloaded" card has done its job once the app is open.
        clearEndedCards()
        schedule()
    }

    private func clearEndedCards() {
        for ended in DownloadActivity.activities where ended.activityState == .ended {
            Task { await ended.end(nil, dismissalPolicy: .immediate) }
        }
    }

    private func withBackgroundTime(_ work: () async -> Void) async {
        let application = UIApplication.shared
        var id = UIBackgroundTaskIdentifier.invalid
        id = application.beginBackgroundTask(withName: "Download activity") {
            application.endBackgroundTask(id)
            id = .invalid
        }
        await work()
        if id != .invalid { application.endBackgroundTask(id) }
    }

    // MARK: The card's button

    /// iOS may have launched the app only for this tap, with no screen and no account yet.
    private func perform(_ action: ToggleDownloadsIntent.Action) async {
        guard let model else { return }
        model.restore()
        // with no readable session, `activate(nil)` would pause the transfers.
        if let account = model.downloadAccount { downloads.activate(account: account) }
        isPerformingIntent = true
        defer { isPerformingIntent = false }
        // after a force quit, iOS first says which files it stopped
        if action == .resume { _ = await downloads.interruptedRecords() }
        let failed = (UserDefaults.standard.stringArray(forKey: Self.failedKey) ?? []).compactMap(UUID.init)
        let ids = batch.ids.isEmpty ? Set(failed) : batch.ids
        let records = downloads.records.filter { ids.contains($0.id) }
        switch action {
        case .pause:
            for record in records where record.state != .ready && !downloads.canResume(record.id) { downloads.pause(record.id) }
        case .resume:
            for record in records where downloads.canResume(record.id) {
                try? await downloads.resume(record, service: model.service)
            }
        }
        await refresh(force: true)
    }

    // MARK: Content

    private func card(_ content: DownloadActivityContent) -> ActivityContent<DownloadActivityAttributes.ContentState> {
        let state = DownloadActivityAttributes.ContentState(
            phase: .init(rawValue: content.phase.rawValue) ?? .downloading,
            isLowData: content.wait == .lowData ? true : nil,
            title: content.title, detail: content.detail,
            fileCount: content.fileCount, finishedCount: content.finishedCount,
            totalBytes: content.totalBytes, fraction: content.fraction,
            runsFrom: content.projection?.lowerBound, endsAt: content.projection?.upperBound,
            posters: posters?.images.data ?? activity?.content.state.posters,
            artwork: posters.map(\.images.artwork) ?? activity?.content.state.artwork,
            posterCount: posters?.count ?? activity?.content.state.posterCount ?? 1,
            hasBackdrop: posters?.hasBackdrop ?? activity?.content.state.hasBackdrop
        )
        // past this time the card says less. the estimate was wrong, or the
        // network came back while the app could not hear of it.
        let stale: Date? = switch content.phase {
        case .downloading: content.projection?.upperBound.addingTimeInterval(30)
        case .waiting: Date(timeIntervalSinceNow: 120)
        case .paused, .failed, .finished: nil
        }
        return ActivityContent(state: state, staleDate: stale)
    }

    /// A new download saves its poster a moment after it starts, so a missing
    /// one is looked for again on the next update. So is its backdrop.
    private func loadPosters(for content: DownloadActivityContent) async {
        let available = content.posterIDs.filter { downloads.artworkURL(for: $0) != nil }
        // a card for several titles has a fan of posters and no room for a backdrop
        let backdropURL = content.posterIDs.count == 1 ? available.first.flatMap { downloads.artworkURL(for: $0, kind: .backdrop) } : nil
        guard !available.isEmpty, posters?.ids != available || posters?.backdrop != backdropURL else { return }
        var images: [UIImage] = []
        for url in available.compactMap({ downloads.artworkURL(for: $0) }) {
            if let image = await ImagePipeline.shared.image(for: url) { images.append(image) }
        }
        if images.count == 1, let backdropURL, let backdrop = await ImagePipeline.shared.image(for: backdropURL),
           let encoded = await DownloadActivityPoster.encode(poster: images[0], backdrop: backdrop) {
            posters = (available, backdropURL, 1, encoded, true)
            return
        }
        guard let encoded = await DownloadActivityPoster.encode(images) else {
            log.error("The Live Activity has no picture: \(images.count) of \(available.count) posters opened")
            return
        }
        posters = (available, backdropURL, images.count, encoded, false)
    }
}
#endif
