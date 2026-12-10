import Foundation
import NavigatorKit
import NavigatorPlayer
import Observation
import SwiftUI

/// One playback: the engine, the server session and reports, and the chrome
/// state the overlay draws. Ported from `mobile/components/playback/player-overlay.tsx`.
@MainActor
@Observable
final class PlayerModel {
    enum Drawer: String {
        case tracks
        case chapters

        var title: String {
            switch self {
            case .tracks: "Audio & subtitles"
            case .chapters: "Chapters"
            }
        }
    }

    struct SeekFeedback: Equatable {
        var forward: Bool
        var amount: Int
    }

    let item: MediaItem
    /// The version to play, or nil for the server's default.
    let mediaSourceID: String?
    let metadata: PlayerMetadata
    private(set) var engine: (any PlayerEngine)?
    private(set) var session: PlaybackSession?
    /// The server or the engine could not open the stream.
    private(set) var loadFailed = false

    // Chrome
    var chromeVisible = true
    var drawer: Drawer?
    private(set) var scrubbing = false
    private(set) var scrubTime: Double?
    private(set) var seekFeedback: SeekFeedback?
    private(set) var speedBoost = false
    var showTotalDuration = false
    private(set) var progressed = false

    let scrubPreviews = ScrubPreviewLoader()
    let chapterPreviews = ChapterPreviewLoader()

    @ObservationIgnored private let appModel: AppModel
    @ObservationIgnored private var schedule = PlaybackReportSchedule()
    @ObservationIgnored private var reportChain: Task<Void, Never>?
    @ObservationIgnored private var loop: Task<Void, Never>?
    @ObservationIgnored private var startTask: Task<Void, Never>?
    @ObservationIgnored private var feedbackTask: Task<Void, Never>?
    @ObservationIgnored private var lastInteraction = ProcessInfo.processInfo.systemUptime
    @ObservationIgnored private var lastCanAutoHide = false
    @ObservationIgnored private var pendingSeek: (time: Double, at: Double)?
    @ObservationIgnored private var savedRate = 1.0
    @ObservationIgnored private var closed = false
    @ObservationIgnored private var progressStart: Double?
    @ObservationIgnored private var chapterImagesStarted = false

    init(request: PlaybackRequest, appModel: AppModel) {
        let item = request.item
        self.item = item
        mediaSourceID = request.mediaSourceID
        self.appModel = appModel
        let service = appModel.service
        // Library artwork first, then the catalog artwork of the screen that
        // started playback (the Home hero has no library images).
        let artwork = (item.backdrop ?? item.poster).flatMap { service?.imageURL($0, maxWidth: 1920) } ?? request.artwork?.backdrop
        let fallback = item.poster.flatMap { service?.imageURL($0, maxWidth: 1280) }
        metadata = PlayerMetadata(
            title: item.kind == .episode ? (item.seriesName ?? item.name) : item.name,
            episodeTitle: item.kind == .episode ? item.name : nil,
            episodeCode: item.episodeCode,
            releaseYear: item.kind == .episode ? nil : item.year,
            artwork: artwork,
            fallbackArtwork: fallback,
            logo: item.logo.flatMap { service?.imageURL($0, maxWidth: 1200) } ?? request.artwork?.logo
        )
    }

    // MARK: Derived state

    var firstFrame: Bool { engine?.hasFirstFrame ?? false }
    var failed: Bool { loadFailed || engine?.failed == true }
    var ended: Bool { engine?.ended ?? false }
    var isPlaying: Bool { engine?.isPlaying ?? false }
    var duration: Double { engine?.duration ?? session?.durationSeconds ?? 0 }

    /// The clock the labels and the bar show: the scrub position, then a
    /// pending seek until the clock reaches it, then the engine clock.
    var displayTime: Double {
        if let scrubTime { return scrubTime }
        return effectiveTime
    }

    /// The engine clock, holding a fresh seek target for up to 1.4 seconds
    /// so the bar does not jump back while the seek lands.
    var effectiveTime: Double {
        let position = engine?.position ?? 0
        if let pendingSeek, abs(position - pendingSeek.time) >= 0.8, ProcessInfo.processInfo.systemUptime - pendingSeek.at < 1.4 {
            return pendingSeek.time
        }
        return position
    }

    var controlsVisible: Bool { !firstFrame || failed || ended || drawer != nil || scrubbing || chromeVisible }
    var secondaryVisible: Bool { controlsVisible && !scrubbing }
    var centerVisible: Bool { secondaryVisible && firstFrame && !failed && drawer == nil }

    /// Server chapters carry images; the container's chapters are the fallback.
    var chapters: [PlayerChapter] {
        if let session, !session.chapters.isEmpty {
            return session.chapters.enumerated().map { index, chapter in
                PlayerChapter(title: chapter.name ?? "Chapter \(index + 1)", time: chapter.startSeconds, imageURL: chapter.imageURL)
            }
        }
        return engine?.chapters ?? []
    }

    var hasTracks: Bool { !(engine?.audioTracks.isEmpty ?? true) || !(engine?.subtitleTracks.isEmpty ?? true) }
    var canChangeSpeed: Bool { (engine?.maxRate ?? 1) >= 2 }

    private var canAutoHide: Bool {
        PlayerTimelineMath.shouldAutoHide(.init(
            firstFrame: firstFrame,
            isPlaying: isPlaying,
            ended: ended,
            failed: failed,
            isBuffering: engine?.isBuffering ?? false,
            isScrubbing: scrubbing,
            hasOpenPanel: drawer != nil || speedMenuOpen,
            isSpeedBoost: speedBoost
        ))
    }

    // MARK: Lifecycle

    func start() {
        guard startTask == nil, !closed else { return }
        loadFailed = false
        startTask = Task { [weak self] in
            await self?.open(preferAether: true)
            self?.startTask = nil
        }
        startLoop()
    }

    func retry() {
        engine?.stop()
        engine = nil
        session = nil
        startTask?.cancel()
        startTask = nil
        chromeVisible = true
        start()
    }

    private func open(preferAether: Bool) async {
        guard let service = appModel.service else {
            loadFailed = true
            return
        }
        let engine: any PlayerEngine
        if preferAether, let aether = try? AetherPlayerEngine() {
            engine = aether
        } else {
            engine = AVPlayerEngine()
        }
        do {
            let session = try await service.playbackSession(for: item, client: engine.client, mediaSourceID: mediaSourceID)
            guard !closed, !Task.isCancelled else { return }
            self.session = session
            schedule = PlaybackReportSchedule(resumePosition: session.startSeconds)
            self.engine = engine
            scrubPreviews.attach(engine)
            let nowPlaying = PlayerNowPlaying(title: metadata.title, subtitle: metadata.metadataLine, artwork: metadata.artwork)
            try await engine.load(PlayerLoadRequest(session: session, nowPlaying: nowPlaying))
        } catch is CancellationError {
            return
        } catch {
            guard !closed else { return }
            if preferAether, engine.client == .aether {
                // AVPlayer with the server's HLS is the fallback for a stream
                // the engine cannot open.
                engine.stop()
                await open(preferAether: false)
            } else {
                loadFailed = true
            }
        }
    }

    /// Ends playback, reports the stop, and refreshes Continue Watching.
    func close() {
        guard !closed else { return }
        closed = true
        loop?.cancel()
        startTask?.cancel()
        scrubPreviews.reset()
        chapterPreviews.close()
        let final = schedule.close()
        let engine = engine
        engine?.stop()
        setIdleTimer(disabled: false)
        let service = appModel.service
        let session = session
        let appModel = appModel
        let previous = reportChain
        Task {
            await previous?.value
            if let final, let service, let session {
                for event in final.events {
                    try? await service.reportPlayback(event, session: session, positionSeconds: final.sample.position, isPaused: true)
                }
            }
            await appModel.loadHome(force: true)
        }
    }

    // MARK: Clock loop

    private func startLoop() {
        guard loop == nil else { return }
        loop = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(250))
                self?.tick()
            }
        }
    }

    private func tick() {
        guard let engine, !closed else { return }
        let now = ProcessInfo.processInfo.systemUptime

        // Progressed: the clock moved a second past where the first frame
        // showed, which a resumed title must also earn.
        if !progressed, engine.hasFirstFrame {
            if let progressStart {
                if engine.position - progressStart > 1 { progressed = true }
            } else {
                progressStart = engine.position
            }
        }
        if let pendingSeek, abs(engine.position - pendingSeek.time) < 0.8 || now - pendingSeek.at >= 1.4 {
            self.pendingSeek = nil
        }

        // Auto-hide restarts its five seconds whenever hiding becomes allowed.
        let can = canAutoHide
        if can, !lastCanAutoHide { lastInteraction = now }
        lastCanAutoHide = can
        if chromeVisible, can, controlsVisible, now - lastInteraction >= 5 {
            withAnimation(PlayerStyle.ease(0.16)) { chromeVisible = false }
        }

        // The origin preview readers open after the first frame, so their
        // index reads do not compete with the player's own start. Chapter
        // images then load in the background, as on mobile.
        if engine.hasFirstFrame, let session {
            scrubPreviews.openOrigin(url: session.url, headers: session.httpHeaders, playhead: engine.position)
            scrubPreviews.playback(position: engine.position, ahead: engine.buffered - engine.position, stalled: engine.isBuffering)
            if !chapterImagesStarted, !engine.isBuffering, !scrubbing, !chapters.isEmpty {
                chapterImagesStarted = true
                loadChapterImages(engine: engine)
            }
        }

        setIdleTimer(disabled: engine.isPlaying)
        report(engine: engine, now: now)
    }

    private func report(engine: any PlayerEngine, now: Double) {
        let events = schedule.update(
            position: engine.position,
            duration: engine.duration,
            ended: engine.ended,
            paused: engine.status == .paused,
            firstFrame: engine.hasFirstFrame,
            now: now
        )
        guard !events.isEmpty, let sample = schedule.lastSample, let session, let service = appModel.service else { return }
        let previous = reportChain
        reportChain = Task {
            await previous?.value
            for event in events {
                try? await service.reportPlayback(event, session: session, positionSeconds: sample.position, isPaused: sample.paused)
            }
        }
    }

    private func setIdleTimer(disabled: Bool) {
        #if os(iOS) || os(tvOS)
        if UIApplication.shared.isIdleTimerDisabled != disabled {
            UIApplication.shared.isIdleTimerDisabled = disabled
        }
        #endif
    }

    // MARK: Interaction

    /// Restart the auto-hide countdown.
    func bumpAutoHide() {
        lastInteraction = ProcessInfo.processInfo.systemUptime
    }

    func showChrome() {
        if !chromeVisible { withAnimation(PlayerStyle.ease(0.2)) { chromeVisible = true } }
        bumpAutoHide()
    }

    func togglePlay() {
        guard let engine else { return }
        if engine.isPlaying { engine.pause() } else { engine.play() }
        showChrome()
    }

    func seek(to time: Double) {
        guard let engine, let target = PlayerTimelineMath.clampSeekTime(time, duration: engine.duration) else { return }
        pendingSeek = (target, ProcessInfo.processInfo.systemUptime)
        Task { await engine.seek(to: target) }
        bumpAutoHide()
    }

    func seek(by delta: Double) {
        guard let engine, engine.canSeek,
              let target = PlayerTimelineMath.seekByDelta(effectiveTime, delta: delta, duration: engine.duration)
        else { return }
        seek(to: target)
        flashSeekFeedback(forward: delta > 0)
    }

    private func flashSeekFeedback(forward: Bool) {
        let step = Int(PlayerTimelineMath.seekStep)
        let amount = seekFeedback.map { $0.forward == forward ? $0.amount + step : step } ?? step
        seekFeedback = SeekFeedback(forward: forward, amount: amount)
        feedbackTask?.cancel()
        feedbackTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(750))
            guard !Task.isCancelled else { return }
            self?.seekFeedback = nil
        }
    }

    func surfaceTap() {
        if drawer != nil {
            closeDrawer()
            return
        }
        guard firstFrame, !failed else { return }
        withAnimation(PlayerStyle.ease(chromeVisible ? 0.16 : 0.2)) { chromeVisible.toggle() }
        if chromeVisible { bumpAutoHide() }
    }

    func surfaceDoubleTap(x: Double, width: Double) {
        guard firstFrame, !failed else { return }
        if drawer != nil {
            closeDrawer()
            return
        }
        PlayerHaptics.selection()
        switch PlayerTimelineMath.doubleTapZone(x: x, width: width) {
        case .backward: seek(by: -PlayerTimelineMath.seekStep)
        case .forward: seek(by: PlayerTimelineMath.seekStep)
        case .center: togglePlay()
        }
    }

    func beginSpeedBoost() {
        guard let engine, canChangeSpeed, firstFrame, !failed, !ended, drawer == nil, !speedBoost else { return }
        savedRate = engine.rate
        speedBoost = true
        PlayerHaptics.selection()
        engine.setRate(2)
    }

    func endSpeedBoost() {
        guard speedBoost else { return }
        speedBoost = false
        engine?.setRate(savedRate)
        bumpAutoHide()
    }

    /// The speed menu is open. The chrome stays up under it.
    private(set) var speedMenuOpen = false

    func setSpeedMenuOpen(_ open: Bool) {
        speedMenuOpen = open
        bumpAutoHide()
    }

    func setSpeed(_ rate: Double) {
        engine?.setRate(rate)
        bumpAutoHide()
    }

    func cycleVideoFit() {
        guard let engine else { return }
        engine.videoFit = engine.videoFit.next
        bumpAutoHide()
    }

    func toggleDrawer(_ panel: Drawer) {
        withAnimation(PlayerStyle.ease(0.24)) {
            chromeVisible = true
            drawer = drawer == panel ? nil : panel
        }
        if drawer == .chapters, let engine { loadChapterImages(engine: engine) }
        bumpAutoHide()
    }

    private func loadChapterImages(engine: any PlayerEngine) {
        chapterPreviews.load(chapters, duration: duration, playhead: engine.position, engine: engine, source: session.map { ($0.url, $0.httpHeaders) })
    }

    func closeDrawer() {
        withAnimation(PlayerStyle.ease(0.18)) { drawer = nil }
        bumpAutoHide()
    }

    func selectAudio(_ id: Int) {
        engine?.selectAudioTrack(id)
        bumpAutoHide()
    }

    func selectSubtitle(_ id: Int?) {
        engine?.selectSubtitleTrack(id)
        bumpAutoHide()
    }

    func selectChapter(_ chapter: PlayerChapter) {
        seek(to: chapter.time)
        closeDrawer()
    }

    func toggleTimeDisplay() {
        guard controlsVisible else { return }
        PlayerHaptics.selection()
        showTotalDuration.toggle()
        bumpAutoHide()
    }

    // MARK: Scrubbing

    func beginScrub(at time: Double) {
        scrubbing = true
        scrubTime = time
        chromeVisible = true
        if let engine { scrubPreviews.attach(engine) }
        scrubPreviews.request(time, duration: duration)
    }

    func scrub(to time: Double) {
        scrubTime = time
        scrubPreviews.request(time, duration: duration)
    }

    func endScrub(commit time: Double?) {
        scrubPreviews.end()
        scrubbing = false
        scrubTime = nil
        if let time { seek(to: time) }
        bumpAutoHide()
    }
}
