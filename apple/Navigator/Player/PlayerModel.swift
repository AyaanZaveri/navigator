import Foundation
import NavigatorKit
import NavigatorPlayer
import Observation
import SwiftUI

// parity: player.engine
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
    // parity: player.offline
    private let downloadID: UUID?
    /// The version to play, or nil for the server's default.
    private(set) var mediaSourceID: String?
    let metadata: PlayerMetadata
    private(set) var engine: (any PlayerEngine)?
    private(set) var session: PlaybackSession?
    /// The server or the engine could not open the stream.
    private(set) var loadFailed = false

    private(set) var streamingQuality: StreamingQuality = .original

    private struct QualityResume {
        let position: Double
        let autoplay: Bool
        let rate: Double
        let fit: PlayerVideoFit
        // the reopened stream should keep the tracks on screen, not re-run preferences.
        let tracks: RememberedTracks
    }

    @ObservationIgnored private var qualityResume: QualityResume?

    struct StatsSnapshot: Equatable {
        var playMethod: String
        var engineName: String
        var videoLine: String
        var audioLine: String
        var bufferAhead: Double
        var videoRange: String?
        var qualityLine: String?
        var bufferSamples: [Double]

        var diagnosticText: String {
            var lines = [
                "Play method: \(playMethod)",
                "Engine: \(engineName)",
                "Video: \(videoLine)",
                "Audio: \(audioLine)",
                "Buffer ahead: \(String(format: "%.1f", bufferAhead)) s",
            ]
            if let videoRange { lines.append("Range: \(videoRange)") }
            if let qualityLine { lines.append("Quality: \(qualityLine)") }
            return lines.joined(separator: "\n")
        }
    }

    // Chrome
    var chromeVisible = true
    var drawer: Drawer?
    private(set) var scrubbing = false
    private(set) var scrubTime: Double?
    private(set) var seekFeedback: SeekFeedback?
    // parity: player.hold-speed
    private(set) var speedBoost = false
    var showTotalDuration = false
    // parity: player.progress-report
    private(set) var progressed = false
    private(set) var unlockHintVisible = false
    private(set) var sleepTimerRemaining: Int?
    private(set) var statsFrozen = false
    private(set) var bufferHistory: [Double] = Array(repeating: 0, count: 18)
    private(set) var openMenuIDs: Set<String> = []
    private(set) var volumeScrubbing = false
    /// Set once a sleep timer fires (timed expiry or End of video) so Up Next
    /// cannot start a countdown or autoplay another episode for this item.
    @ObservationIgnored private var stopAfterCurrentItem = false
    /// Tracks whether playback was observed paused/ended after `stopAfterCurrentItem`
    /// fired, so an external resume (lock screen / AirPods) clears the stop flag.
    @ObservationIgnored private var observedStopAfterSleep = false
    @ObservationIgnored private var frozenStatsSnapshot: StatsSnapshot?
    @ObservationIgnored private var statsTickCounter = 0
    @ObservationIgnored private var unlockHintTask: Task<Void, Never>?

    var controlsLocked: Bool { run.controlsLocked && firstFrame && !failed }
    var sleepTimer: PlayerSleepTimerPreset { run.sleepTimer }
    var showStats: Bool { run.showStats }

    let scrubPreviews = ScrubPreviewLoader()
    let chapterPreviews = ChapterPreviewLoader()

    // Skip segments
    /// The merged plan, from Jellyfin and the online sources the viewer
    /// turned on. Grows as providers answer.
    private(set) var segments: [SkipSegment] = []
    /// The pill's content. It stays after its segment ends, so the pill can
    /// fade out with its label.
    private(set) var skipPrompt: SkipPrompt?
    /// The prompt's segment is under the playhead, or Undo is on offer.
    private(set) var skipPromptActive = false
    /// The first 8 seconds of a prompt, when it shows without the chrome.
    private(set) var skipPromptHolding = false

    // Next episode
    /// The episode after this one, once the server answers.
    private(set) var nextEpisode: MediaItem?
    /// The server's autoplay setting. Off: the card never counts down.
    private(set) var autoplay = true
    private(set) var upNext: UpNextPhase = .hidden
    private(set) var countdown: PlayerCountdown?

    /// Called to move to the next episode. The screen swaps the model.
    @ObservationIgnored var onAdvance: ((PlayerModel, PreparedEpisode) -> Void)?
    /// Called when the viewer stops at "Still watching?".
    @ObservationIgnored var onStop: (() -> Void)?

    @ObservationIgnored private let appModel: AppModel
    @ObservationIgnored private let run: PlayerRun
    @ObservationIgnored private var prepared: PreparedEpisode?
    @ObservationIgnored private var preferences = PlaybackPreferenceValues()
    @ObservationIgnored private var skipState = SkipSegmentState()
    @ObservationIgnored private var skipShownAt: Double = 0
    @ObservationIgnored private var undoUntil: Double?
    @ObservationIgnored private var segmentTask: Task<Void, Never>?
    @ObservationIgnored private var continuationTask: Task<Void, Never>?
    @ObservationIgnored private var preloadTask: Task<Void, Never>?
    @ObservationIgnored private var preparedNext: PreparedEpisode?
    @ObservationIgnored private var endCountdownUsed = false
    @ObservationIgnored private var schedule = PlaybackReportSchedule()
    @ObservationIgnored private let trackSelection = PlayerTrackSelection()
    // parity: player.subtitle-secondary
    let secondarySubtitle = PlayerSecondarySubtitle()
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

    init(request: PlaybackRequest, appModel: AppModel, run: PlayerRun, prepared: PreparedEpisode? = nil) {
        let item = request.item
        self.item = item
        downloadID = request.downloadID
        mediaSourceID = request.mediaSourceID
        self.appModel = appModel
        self.run = run
        self.prepared = prepared
        let service = request.downloadID == nil ? appModel.service : nil
        // Library artwork first, then the catalog artwork of the screen that
        // started playback (the Home hero has no library images).
        let artwork = (item.backdrop ?? item.poster).flatMap { service?.imageURL($0, maxWidth: 1920) } ?? request.artwork?.backdrop
        // the catalog backdrop backs up a library image the server lacks;
        // it reads better than a poster stretched behind the wordmark.
        let catalogBackdrop = request.artwork?.backdrop.flatMap { $0 == artwork ? nil : $0 }
        let fallback = catalogBackdrop ?? item.poster.flatMap { service?.imageURL($0, maxWidth: 1280) }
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

    var controlsVisible: Bool { !controlsLocked && (!firstFrame || failed || ended || drawer != nil || scrubbing || chromeVisible) }
    var secondaryVisible: Bool { controlsVisible && !scrubbing }
    var centerVisible: Bool { secondaryVisible && firstFrame && !failed && drawer == nil }

    /// Server chapters carry images; the container's chapters are the fallback.
    private var authoredChapters: [PlayerChapter] {
        if let session, !session.chapters.isEmpty {
            return session.chapters.enumerated().map { index, chapter in
                PlayerChapter(title: chapter.name ?? "Chapter \(index + 1)", time: chapter.startSeconds, imageURL: chapter.imageURL)
            }
        }
        return engine?.chapters ?? []
    }

    private var generated: [AutoChapters.Mark] = []
    @ObservationIgnored private var chapterTask: Task<Void, Never>?

    var chapters: [PlayerChapter] {
        let source = authoredChapters
        guard !generated.isEmpty else { return source }
        if AutoChapters.markers(source.map { .init($0.time, $0.title) }, duration: duration) != nil {
            return generated.map { PlayerChapter(title: $0.title, time: $0.time) }
        }
        return source.map { chapter in
            guard AutoChapters.generic(chapter.title),
                  let name = generated.first(where: { $0.time == chapter.time }) else { return chapter }
            var named = chapter
            named.title = name.title
            return named
        }
    }

    private func resetAutoChapters() {
        chapterTask?.cancel()
        chapterTask = nil
        generated = []
        chapterImagesStarted = false
    }

    #if os(iOS)
    private func startAutoChapters(_ session: PlaybackSession) {
        guard preferences.autoChapters, chapterTask == nil, duration > 0 else { return }
        let pending = segmentTask
        chapterTask = Task { [weak self] in
            await pending?.value
            guard let self, !Task.isCancelled, !self.closed else { return }
            let account = self.appModel.service.map { "\($0.session.server.absoluteString)|\($0.session.userID)" }
                ?? self.downloadID?.uuidString ?? ""
            let original = self.authoredChapters
            let marks = await PlayerAutoChapters.load(
                session: session, account: account, original: original,
                duration: session.durationSeconds ?? self.duration,
                title: [self.metadata.title, self.metadata.metadataLine].compactMap { $0 }.joined(separator: " · "),
                episode: self.item.kind == .episode, segments: self.segments)
            guard !Task.isCancelled, !self.closed, self.authoredChapters == original else { return }
            self.generated = marks
        }
    }
    #endif

    /// The skip pill shows: Undo for 5 s after an auto-skip, or a segment
    /// under the playhead for 8 s and whenever the chrome shows. Never with
    /// a drawer, a scrub or the Up Next card.
    var skipPillVisible: Bool {
        guard let skipPrompt, skipPromptActive, firstFrame, !failed, drawer == nil, !scrubbing, !upNextVisible else { return false }
        return skipPrompt.undo || controlsVisible || skipPromptHolding
    }

    /// The Up Next card shows. A drawer hides it.
    var upNextVisible: Bool {
        nextEpisode != nil && upNext.showsCard && drawer == nil && firstFrame && !failed
    }

    /// The credits start, for marking the item played.
    private var creditsStart: Double? {
        segments.filter { $0.kind == .credits }.map(\.start).min()
    }

    /// Segments the pill offers. Credits that run to the end belong to the
    /// Up Next card when there is a next episode.
    private var pillSegments: [SkipSegment] {
        guard nextEpisode != nil, duration > 0 else { return segments }
        return segments.filter { !SkipSegmentPlan.creditsReachEnd($0, duration: duration) }
    }

    /// Segments drawn on the timeline: those the player acts on.
    var timelineSegments: [SkipSegment] {
        segments.filter { preferences.action(for: $0.kind) != .off }
    }

    var hasTracks: Bool { !(engine?.audioTracks.isEmpty ?? true) || !(engine?.subtitleTracks.isEmpty ?? true) }
    var canChangeStreamingQuality: Bool { downloadID == nil }
    var canChangeSpeed: Bool { (engine?.maxRate ?? 1) >= 2 }

    private var canAutoHide: Bool {
        PlayerTimelineMath.shouldAutoHide(.init(
            firstFrame: firstFrame,
            isPlaying: isPlaying,
            ended: ended,
            failed: failed,
            isBuffering: engine?.isBuffering ?? false,
            isScrubbing: scrubbing || volumeScrubbing,
            hasOpenPanel: drawer != nil || speedMenuOpen || !openMenuIDs.isEmpty,
            isSpeedBoost: speedBoost
        ))
    }

    // MARK: Lifecycle

    func start() {
        guard startTask == nil, !closed else { return }
        loadFailed = false
        stopAfterCurrentItem = false
        observedStopAfterSleep = false
        preferences = appModel.playbackPreferences.values
        streamingQuality = preferences.streamingQuality
        run.stillWatching.preset = preferences.stillWatching
        refreshSleepTimer(now: .now)
        beginOpen()
        startLoop()
        // A downloaded episode must not request an online next episode.
        guard downloadID == nil else { return }
        startContinuation()
    }

    private func beginOpen() {
        resetAutoChapters()
        let previous = reportChain
        startTask = Task { [weak self] in
            // finish the old playback session before starting another one.
            await previous?.value
            guard !Task.isCancelled else { return }
            await self?.open(preferAether: true)
            guard !Task.isCancelled else { return }
            self?.startTask = nil
        }
    }

    // parity: player.error-retry
    func retry() {
        unlockControls()
        startTask?.cancel()
        startTask = nil
        if downloadID == nil { enqueueStop(position: qualityResume?.position) }
        engine?.stop()
        engine = nil
        session = nil
        chromeVisible = true
        start()
    }

    /// Reopen the same version and resume without sending the viewer back
    /// to the title screen. The new quality also applies to later episodes.
    func selectStreamingQuality(_ quality: StreamingQuality) {
        guard canChangeStreamingQuality, quality != streamingQuality, !closed,
              let engine, let session else { return }
        recordInput()
        startTask?.cancel()
        startTask = nil
        let resume = QualityResume(position: effectiveTime, autoplay: engine.status != .paused,
                                   rate: speedBoost ? savedRate : engine.rate, fit: engine.videoFit,
                                   tracks: trackSelection.current(engine: engine, session: session))
        qualityResume = resume
        mediaSourceID = session.mediaSourceID
        streamingQuality = quality
        appModel.playbackPreferences.streamingQuality = quality
        preferences.streamingQuality = quality

        // stop the old session before the next transcode can start.
        if schedule.started {
            let tracks = trackSelection.report(engine: engine, session: session)
            if tracks != trackSelection.lastReport { enqueueTrackReport(tracks) }
        }
        enqueueStop(position: resume.position)
        scrubPreviews.reset()
        chapterPreviews.close()
        engine.stop()
        self.engine = nil
        self.session = nil
        pendingSeek = nil
        scrubbing = false
        scrubTime = nil
        speedBoost = false
        progressed = false
        progressStart = nil
        chapterImagesStarted = false

        // preloaded playback info was negotiated with the previous cap.
        preloadTask?.cancel()
        preloadTask = nil
        preparedNext = nil
        prepared?.session = nil
        closeDrawer()
        bumpAutoHide()
        beginOpen()
    }

    // parity: player.engine-fallback
    private func open(preferAether: Bool) async {
        #if os(iOS)
        if let downloadID {
            await openDownloaded(downloadID, preferAether: preferAether)
            return
        }
        #endif
        guard let service = appModel.service else {
            loadFailed = true
            return
        }
        var engine: any PlayerEngine
        if preferAether, let aether = try? AetherPlayerEngine() {
            engine = aether
        } else {
            engine = AVPlayerEngine()
        }
        do {
            await resolveVersion(service: service)
            guard !closed, !Task.isCancelled else { return }
            async let trackPreferences = try? service.trackPreferences()
            var session: PlaybackSession
            if let ready = prepared?.session, engine.client == .aether,
               ready.streamingQuality == streamingQuality,
               ready.mediaSourceID == mediaSourceID || mediaSourceID == nil {
                // Loaded while the last episode played.
                session = ready
                prepared?.session = nil
                await PlaybackPrefetch.shared.joinNextWarm(for: ready, name: item.name)
            } else if engine.client == .aether, streamingQuality == .original,
                      let early = await PlaybackPrefetch.shared.take(item, sourceID: mediaSourceID, service: service) {
                // looked up (and its bytes warmed) while the title page or
                // stream list was open. joins a lookup still in flight.
                // the prefetch asks for the original file, so a capped
                // quality looks up its own session
                session = early
            } else {
                if engine.client != .aether || streamingQuality != .original {
                    PlaybackPrefetch.log.info("play: prefetch not used (needs the Aether engine at Original quality)")
                }
                session = try await service.playbackSession(for: item, client: engine.client, mediaSourceID: mediaSourceID, streamingQuality: streamingQuality)
            }
            guard !closed, !Task.isCancelled else { return }
            if let resume = qualityResume {
                session.startSeconds = resume.position
            } else if let start = PlayerLaunchHook.startOverride(itemID: item.id, duration: session.durationSeconds) {
                session.startSeconds = start
            }
            // avplayer plays the server's hls; aether only direct plays here.
            if engine.client == .aether, session.method != .directPlay {
                engine = AVPlayerEngine()
            }
            let freshTracks = await trackPreferences
            guard !closed, !Task.isCancelled else { return }
            trackSelection.reset(account: service.session, seriesID: item.seriesID, fresh: freshTracks,
                                 carry: qualityResume?.tracks)
            self.session = session
            schedule = PlaybackReportSchedule(resumePosition: session.startSeconds)
            loadSegments(service: service, session: session)
            self.engine = engine
            scrubPreviews.attach(engine)
            #if os(iOS)
            scrubPreviews.setSource(ScrubPreviewSource(trickplay: session.trickplay, preferTrickplay: preferences.preferTrickplay,
                                                       isDownloaded: downloadID != nil))
            #endif
            let nowPlaying = PlayerNowPlaying(title: metadata.title, subtitle: metadata.metadataLine, artwork: metadata.artwork)
            let resume = qualityResume
            if let resume {
                engine.videoFit = resume.fit
                engine.setRate(resume.rate)
            }
            let shouldAutoplay = !stopAfterCurrentItem && (resume?.autoplay ?? true)
            try await engine.load(PlayerLoadRequest(session: session, nowPlaying: nowPlaying, autoplay: shouldAutoplay))
            guard !closed, !Task.isCancelled, self.engine === engine else { return }
            qualityResume = nil
            trackSelection.ready = true
            trackSelection.apply(engine: engine, session: session)
        } catch is CancellationError {
            return
        } catch {
            guard !closed, !Task.isCancelled else { return }
            if preferAether, engine.client == .aether {
                // AVPlayer with the server's HLS is the fallback for a stream
                // the engine cannot open.
                enqueueStop(position: qualityResume?.position)
                engine.stop()
                self.engine = nil
                self.session = nil
                await reportChain?.value
                guard !closed, !Task.isCancelled else { return }
                resetAutoChapters()
                await open(preferAether: false)
            } else {
                loadFailed = true
            }
        }
    }

    #if os(iOS)
    /// Resolve the media directly from durable storage. An engine failure
    /// can fall back to AVPlayer, but never to an online HLS stream.
    private func openDownloaded(_ id: UUID, preferAether: Bool) async {
        guard let local = DownloadManager.shared.localPlaybackSession(for: id), local.url.isFileURL,
              !closed, !Task.isCancelled else {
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
            trackSelection.reset(account: appModel.service?.session, seriesID: item.seriesID, fresh: nil)
            session = local
            schedule = PlaybackReportSchedule(resumePosition: local.startSeconds)
            self.engine = engine
            scrubPreviews.attach(engine)
            let nowPlaying = PlayerNowPlaying(title: metadata.title, subtitle: metadata.metadataLine, artwork: metadata.artwork)
            try await engine.load(PlayerLoadRequest(session: local, nowPlaying: nowPlaying, autoplay: !stopAfterCurrentItem))
            guard !closed, !Task.isCancelled, self.engine === engine else { return }
            trackSelection.ready = true
            trackSelection.apply(engine: engine, session: local)
        } catch is CancellationError {
            return
        } catch {
            guard !closed, !Task.isCancelled else { return }
            engine.stop()
            if preferAether, engine.client == .aether {
                await openDownloaded(id, preferAether: false)
            } else {
                loadFailed = true
            }
        }
    }

    private func saveDownloadedProgress(_ id: UUID, sample: PlaybackReportSchedule.Sample) {
        let played = sample.ended || SkipSegmentPlan.completesItem(
            position: sample.position, duration: sample.duration
        )
        DownloadManager.shared.saveProgress(id: id, position: sample.position, played: played)
    }
    #endif

    /// Ends playback, reports the stop, and refreshes Continue Watching.
    /// Moving to the next episode passes `advancing`: the item is marked
    /// played when it counts as watched, and Home reloads only after the
    /// last episode closes.
    func close(advancing: Bool = false) {
        guard !closed else { return }
        let markPlayed = advancing && engine.map {
            SkipSegmentPlan.completesItem(position: $0.ended ? $0.duration : $0.position, duration: $0.duration, creditsStart: creditsStart)
        } == true
        closed = true
        unlockHintTask?.cancel()
        unlockHintTask = nil
        resetAutoChapters()
        secondarySubtitle.cancel()
        loop?.cancel()
        startTask?.cancel()
        segmentTask?.cancel()
        continuationTask?.cancel()
        preloadTask?.cancel()
        scrubPreviews.reset()
        chapterPreviews.close()
        if downloadID == nil {
            // a change just before close should not wait for the 15 s progress cadence.
            if schedule.started, let engine, let session {
                let tracks = trackSelection.report(engine: engine, session: session)
                if tracks != trackSelection.lastReport { enqueueTrackReport(tracks) }
            }
            enqueueStop(position: qualityResume?.position)
        }
        let final = downloadID != nil ? schedule.close() : nil
        let engine = engine
        engine?.stop()
        setIdleTimer(disabled: false)
        #if os(iOS)
        if let downloadID {
            if let sample = final?.sample {
                saveDownloadedProgress(downloadID, sample: sample)
            }
            DownloadProgressSync.shared.flush(service: appModel.service, manager: DownloadManager.shared)
            return
        }
        #endif
        let service = appModel.service
        let appModel = appModel
        let previous = reportChain
        let itemID = item.id
        Task {
            await previous?.value
            // After the stop report, which would otherwise record a position.
            if markPlayed, let service {
                _ = try? await service.setPlayed(true, itemID: itemID)
            }
            // the title page under the player reloads what Play continues
            appModel.watchProgressChanged()
            if !advancing {
                await appModel.loadHome(force: true)
            }
        }
    }

    /// Send the latest track choice ahead of the stop report.
    private func enqueueTrackReport(_ tracks: PlayerTrackSelection.Report) {
        guard let session, let service = appModel.service,
              let position = schedule.lastSample?.position else { return }
        trackSelection.lastReport = tracks
        let previous = reportChain
        reportChain = Task {
            await previous?.value
            try? await service.reportPlayback(.progress, session: session, positionSeconds: position, isPaused: true,
                                              audioStreamIndex: tracks.audio, subtitleStreamIndex: tracks.subtitle)
        }
    }

    /// End the report chain for the current session. A transcode can be
    /// running before the first frame, so send a stop even without a sample.
    private func enqueueStop(position: Double? = nil) {
        let final = schedule.close()
        guard let session, let service = appModel.service else { return }
        let events: [PlaybackReportSchedule.Event] = final?.events ?? (session.method != .directPlay ? [.stop] : [])
        guard !events.isEmpty else { return }
        let time = position ?? final?.sample.position ?? session.startSeconds
        let previous = reportChain
        reportChain = Task {
            await previous?.value
            for event in events {
                try? await service.reportPlayback(event, session: session, positionSeconds: time, isPaused: true)
            }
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
        guard !closed else { return }
        let wallNow = Date.now
        refreshSleepTimer(now: wallNow)
        if failed, run.controlsLocked {
            unlockControls()
        }
        guard let engine else { return }
        let now = ProcessInfo.processInfo.systemUptime
        if let session { trackSelection.apply(engine: engine, session: session) }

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
        if engine.hasFirstFrame {
            if stopAfterCurrentItem {
                if !engine.isPlaying {
                    observedStopAfterSleep = true
                } else if observedStopAfterSleep, !engine.ended {
                    // Resumed externally (e.g. Lock Screen or AirPods): re-enable normal autoplay.
                    stopAfterCurrentItem = false
                    observedStopAfterSleep = false
                }
            }
            if run.sleepTimer == .endOfTitle, engine.ended {
                stopAfterCurrentItem = true
                observedStopAfterSleep = true
                run.sleepTimer = .off
                run.sleepTimerDeadline = nil
                sleepTimerRemaining = nil
                countdown = nil
                if upNext == .offered || upNext == .ended { upNext = .dismissed }
                chromeVisible = true
            }
            if showStats, !statsFrozen {
                statsTickCounter += 1
                if statsTickCounter >= 4 {
                    statsTickCounter = 0
                    let ahead = max(0, engine.buffered - engine.position)
                    var samples = bufferHistory
                    samples.removeFirst()
                    samples.append(min(1, ahead / 30))
                    bufferHistory = samples
                }
            }
            updateSkipPrompt(engine: engine, now: now)
            updateUpNext(engine: engine)
            guard !closed else { return }
        }

        if engine.hasFirstFrame, let session {
            #if os(iOS)
            startAutoChapters(session)
            #endif
            // parallel origin readers can restart the same server transcode.
            if session.streamingQuality == .original || session.method == .directPlay {
                scrubPreviews.openOrigin(url: session.url, headers: session.httpHeaders, playhead: engine.position)
            }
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
        guard trackSelection.ready, let session else { return }
        let tracks = trackSelection.report(engine: engine, session: session)
        let events = schedule.update(
            position: engine.position,
            duration: engine.duration,
            ended: engine.ended,
            paused: engine.status == .paused,
            firstFrame: engine.hasFirstFrame,
            now: now,
            forceProgress: downloadID == nil && tracks != trackSelection.lastReport
        )
        guard !events.isEmpty, let sample = schedule.lastSample else { return }
        #if os(iOS)
        if let downloadID {
            saveDownloadedProgress(downloadID, sample: sample)
            return
        }
        #endif
        guard let service = appModel.service else { return }
        trackSelection.lastReport = tracks
        let previous = reportChain
        reportChain = Task {
            await previous?.value
            for event in events {
                try? await service.reportPlayback(event, session: session, positionSeconds: sample.position, isPaused: sample.paused,
                                                  audioStreamIndex: tracks.audio, subtitleStreamIndex: tracks.subtitle)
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

    /// Restart the auto-hide countdown. Every caller is viewer input, so
    /// this also resets the still watching check.
    func bumpAutoHide() {
        lastInteraction = ProcessInfo.processInfo.systemUptime
        recordInput()
    }

    /// A touch, remote or keyboard input.
    func recordInput() {
        run.stillWatching.recordInput()
    }

    func showChrome() {
        if !chromeVisible { withAnimation(PlayerStyle.ease(0.2)) { chromeVisible = true } }
        bumpAutoHide()
    }

    func togglePlay() {
        guard let engine else { return }
        if engine.isPlaying {
            engine.pause()
        } else {
            stopAfterCurrentItem = false
            engine.play()
        }
        showChrome()
    }

    /// A seek the viewer made. Skipped segments ahead of the new playhead
    /// are offered again.
    func seek(to time: Double) {
        guard let target = engineSeek(to: time) else { return }
        stopAfterCurrentItem = false
        skipState.rearm(afterSeekTo: target)
        undoUntil = nil
        bumpAutoHide()
    }

    /// Moves the playhead without counting as the viewer's seek, for skips.
    @discardableResult
    private func engineSeek(to time: Double) -> Double? {
        guard let engine, let target = PlayerTimelineMath.clampSeekTime(time, duration: engine.duration) else { return nil }
        pendingSeek = (target, ProcessInfo.processInfo.systemUptime)
        Task { await engine.seek(to: target) }
        return target
    }

    func seek(by delta: Double, showEdgeFeedback: Bool = true) {
        guard let engine, engine.canSeek,
              let target = PlayerTimelineMath.seekByDelta(effectiveTime, delta: delta, duration: engine.duration)
        else { return }
        seek(to: target)
        if showEdgeFeedback {
            flashSeekFeedback(forward: delta > 0)
        }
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
        recordInput()
        if controlsLocked {
            toggleUnlockHint()
            return
        }
        if drawer != nil {
            closeDrawer()
            return
        }
        guard firstFrame, !failed else { return }
        withAnimation(PlayerStyle.ease(chromeVisible ? 0.16 : 0.2)) { chromeVisible.toggle() }
        if chromeVisible { bumpAutoHide() }
    }

    func surfaceDoubleTap(x: Double, width: Double) {
        recordInput()
        guard !controlsLocked, firstFrame, !failed else { return }
        if drawer != nil {
            closeDrawer()
            return
        }
        switch PlayerTimelineMath.doubleTapZone(x: x, width: width) {
        case .backward:
            PlayerHaptics.selection()
            seek(by: -PlayerTimelineMath.seekStep, showEdgeFeedback: true)
        case .forward:
            PlayerHaptics.selection()
            seek(by: PlayerTimelineMath.seekStep, showEdgeFeedback: true)
        case .center:
            // the same press as the play and pause button
            PlayerHaptics.play(.impact)
            togglePlay()
        }
    }

    func beginSpeedBoost() {
        guard let engine, !controlsLocked, canChangeSpeed, firstFrame, !failed, !ended, drawer == nil, !speedBoost else { return }
        savedRate = engine.rate
        speedBoost = true
        recordInput()
        PlayerHaptics.play(.hold)
        engine.setRate(2)
    }

    func endSpeedBoost() {
        guard speedBoost else { return }
        speedBoost = false
        PlayerHaptics.play(.drop)
        engine?.setRate(savedRate)
        bumpAutoHide()
    }

    /// The speed menu is open. The chrome stays up under it.
    private(set) var speedMenuOpen = false

    func setSpeedMenuOpen(_ open: Bool) {
        speedMenuOpen = open
        bumpAutoHide()
    }

    func setMenuOpen(_ id: String, open: Bool) {
        if open {
            openMenuIDs.insert(id)
        } else {
            openMenuIDs.remove(id)
        }
        bumpAutoHide()
    }

    func setVolumeScrubbing(_ scrubbing: Bool) {
        volumeScrubbing = scrubbing
        bumpAutoHide()
    }

    func setSpeed(_ rate: Double) {
        engine?.setRate(rate)
        bumpAutoHide()
    }

    // parity: player.video-fit
    func cycleVideoFit() {
        guard let engine else { return }
        engine.videoFit = engine.videoFit.next
        bumpAutoHide()
    }

    func setVideoFit(_ fit: PlayerVideoFit) {
        guard let engine else { return }
        engine.videoFit = fit
        bumpAutoHide()
    }

    func setSleepTimer(_ preset: PlayerSleepTimerPreset) {
        run.sleepTimer = preset
        stopAfterCurrentItem = false
        if let seconds = preset.seconds {
            run.sleepTimerDeadline = Date.now.addingTimeInterval(Double(seconds))
            sleepTimerRemaining = seconds
        } else {
            run.sleepTimerDeadline = nil
            sleepTimerRemaining = nil
        }
        bumpAutoHide()
    }

    private func refreshSleepTimer(now: Date) {
        guard let deadline = run.sleepTimerDeadline else {
            if sleepTimerRemaining != nil { sleepTimerRemaining = nil }
            return
        }
        let left = Int(ceil(deadline.timeIntervalSince(now)))
        if left > 0 {
            if sleepTimerRemaining != left { sleepTimerRemaining = left }
            return
        }
        // Sleep timer expired: pause playback, block any pending autoplay or Up Next countdown.
        run.sleepTimer = .off
        run.sleepTimerDeadline = nil
        sleepTimerRemaining = nil
        stopAfterCurrentItem = true
        observedStopAfterSleep = false
        countdown = nil
        if upNext == .offered || upNext == .ended { upNext = .dismissed }
        engine?.pause()
        if !controlsLocked {
            chromeVisible = true
        }
    }

    var sleepTimerChipText: String {
        if run.sleepTimer == .endOfTitle { return "End" }
        guard let remaining = sleepTimerRemaining else { return run.sleepTimer.rawValue }
        return String(format: "%d:%02d", remaining / 60, remaining % 60)
    }

    func lockControls() {
        withAnimation(PlayerStyle.ease(0.2)) {
            drawer = nil
            run.controlsLocked = true
            chromeVisible = false
        }
        showUnlockHintBriefly()
    }

    func unlockControls() {
        unlockHintTask?.cancel()
        unlockHintTask = nil
        withAnimation(PlayerStyle.ease(0.2)) {
            run.controlsLocked = false
            unlockHintVisible = false
            chromeVisible = true
        }
        bumpAutoHide()
    }

    func toggleUnlockHint() {
        if unlockHintVisible {
            unlockHintTask?.cancel()
            unlockHintTask = nil
            withAnimation(PlayerStyle.ease(0.16)) { unlockHintVisible = false }
        } else {
            showUnlockHintBriefly()
        }
    }

    private func showUnlockHintBriefly() {
        withAnimation(PlayerStyle.ease(0.2)) { unlockHintVisible = true }
        unlockHintTask?.cancel()
        guard !PlayerAccessibility.voiceOverRunning else { return }
        unlockHintTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(2500))
            guard !Task.isCancelled, let self, self.controlsLocked else { return }
            withAnimation(PlayerStyle.ease(0.16)) { self.unlockHintVisible = false }
        }
    }

    func toggleStats() {
        withAnimation(PlayerStyle.ease(0.16)) {
            run.showStats.toggle()
        }
        if !run.showStats {
            statsFrozen = false
            frozenStatsSnapshot = nil
        }
        bumpAutoHide()
    }

    func toggleStatsFrozen(engine: any PlayerEngine) {
        if statsFrozen {
            statsFrozen = false
            frozenStatsSnapshot = nil
        } else {
            frozenStatsSnapshot = liveStatsSnapshot(engine: engine)
            statsFrozen = true
        }
        bumpAutoHide()
    }

    func currentStatsSnapshot(engine: any PlayerEngine) -> StatsSnapshot {
        if statsFrozen, let frozenStatsSnapshot { return frozenStatsSnapshot }
        return liveStatsSnapshot(engine: engine)
    }

    private func liveStatsSnapshot(engine: any PlayerEngine) -> StatsSnapshot {
        let method: String
        if downloadID != nil {
            method = "Offline"
        } else {
            switch session?.method {
            case .directPlay: method = "Direct Play"
            case .directStream: method = "Direct Stream"
            case .transcode: method = "Transcode"
            case nil: method = "Direct Play"
            }
        }
        let engineName = engine.client == .aether ? "AetherEngine" : "AVPlayer"
        let videoStream = session?.streams.first { $0.kind == .video }
        let selectedAudio = engine.audioTracks.first { $0.id == engine.selectedAudioTrackID }
        let audioStream = selectedAudio?.serverStreamIndex.flatMap { idx in
            session?.streams.first { $0.kind == .audio && $0.index == idx }
        } ?? session?.streams.first { $0.kind == .audio }

        let coded = engine.codedVideoSize
        let width = coded.width > 0 ? Int(coded.width.rounded()) : videoStream?.width
        let height = coded.height > 0 ? Int(coded.height.rounded()) : videoStream?.height
        let resolution = (width != nil && height != nil) ? "\(width!)×\(height!)" : nil
        let videoCodec = videoStream?.codec?.uppercased()
        let videoLine = [videoCodec, resolution].compactMap { $0 }.joined(separator: " · ")

        let audioCodec = (selectedAudio?.codec ?? audioStream?.codec)?.uppercased()
        let channels: String? = audioStream?.channels.map { ch in
            switch ch {
            case 8: "7.1"
            case 6: "5.1"
            case 2: "2.0"
            case 1: "1.0"
            default: "\(ch)ch"
            }
        }
        let audioLine = [audioCodec, channels].compactMap { $0 }.joined(separator: " · ")

        let qualityLine: String? = canChangeStreamingQuality ? streamingQuality.title : "Downloaded"
        return StatsSnapshot(
            playMethod: method,
            engineName: engineName,
            videoLine: videoLine.isEmpty ? "—" : videoLine,
            audioLine: audioLine.isEmpty ? "—" : audioLine,
            bufferAhead: max(0, engine.buffered - engine.position),
            videoRange: videoStream?.videoRange,
            qualityLine: qualityLine,
            bufferSamples: bufferHistory
        )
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
        chapterPreviews.load(chapters, duration: duration, playhead: engine.position, engine: engine, source: session.flatMap { $0.streamingQuality == .original || $0.method == .directPlay ? ($0.url, $0.httpHeaders) : nil })
    }

    func closeDrawer() {
        withAnimation(PlayerStyle.ease(0.18)) { drawer = nil }
        bumpAutoHide()
    }

    func selectAudio(_ id: Int) {
        if let engine, let session { trackSelection.selectAudio(id, engine: engine, session: session) }
        bumpAutoHide()
    }

    func selectSubtitle(_ id: Int?) {
        if let engine, let session { trackSelection.selectSubtitle(id, engine: engine, session: session) }
        bumpAutoHide()
    }

    /// Text tracks the viewer can add as the second line: every text stream
    /// except the main one. Empty until the session and engine are up.
    var secondarySubtitleOptions: [SecondarySubtitleOption] {
        guard let engine, let session else { return [] }
        let main = trackSelection.selectedSubtitleServerIndex(engine: engine, session: session)
        return SecondarySubtitle.options(in: session.streams, urls: session.secondarySubtitleURLs, excluding: main)
    }

    func selectSecondarySubtitle(_ option: SecondarySubtitleOption?) {
        secondarySubtitle.select(option)
        bumpAutoHide()
    }

    /// The second line showing now. Hidden while the viewer has also chosen
    /// the same track as the main subtitle, so one track never shows twice.
    var secondarySubtitleText: String {
        guard let engine, let session, let index = secondarySubtitle.selectedIndex,
              session.secondarySubtitleURLs[index] != nil,
              index != trackSelection.selectedSubtitleServerIndex(engine: engine, session: session) else { return "" }
        return secondarySubtitle.text(clock: engine.position, delay: engine.subtitleDelay)
    }

    /// Retimes the subtitles of this file. Timing is kept for this file
    /// only, as on the web: another release of the episode is cut differently.
    func setSubtitleDelay(_ seconds: Double) {
        engine?.setSubtitleDelay(seconds)
        bumpAutoHide()
    }

    func setAudioDelay(_ seconds: Double) {
        engine?.setAudioDelay(seconds)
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

    func beginScrub(at time: Double, trackWidth: Double, windowHeight: Double, displayScale: Double) {
        recordInput()
        scrubbing = true
        scrubTime = time
        chromeVisible = true
        if let engine { scrubPreviews.attach(engine) }
        scrubPreviews.begin(time, duration: duration, trackWidth: trackWidth, windowHeight: windowHeight, displayScale: displayScale)
    }

    func scrub(to time: Double, updateClock: Bool) {
        if updateClock { scrubTime = time }
        scrubPreviews.request(time, duration: duration, updateNative: updateClock)
    }

    func endScrub(commit time: Double?) {
        scrubPreviews.end()
        scrubbing = false
        scrubTime = nil
        if let time { seek(to: time) }
        bumpAutoHide()
    }
}

// MARK: - Skip segments and the next episode

extension PlayerModel {
    // MARK: Version

    /// The version playing now, when the item has several.
    private var currentVersion: PlayerContinuationMath.Version? {
        guard let session, session.versions.count > 1,
              let version = session.versions.first(where: { $0.id == session.mediaSourceID }) else { return nil }
        return .init(id: version.id, title: version.title, technicalLine: version.technicalLine)
    }

    /// Plays the version that matches the last episode's, by name or
    /// technical line, when the preload has not matched it already.
    private func resolveVersion(service: JellyfinService) async {
        guard mediaSourceID == nil, let prepared, !prepared.versionResolved, let match = prepared.match else { return }
        self.prepared?.versionResolved = true
        guard let versions = try? await service.mediaVersions(for: item) else { return }
        mediaSourceID = PlayerContinuationMath.matchingVersion(current: match, in: versions.map(Self.version))
    }

    private static func version(_ version: MediaVersion) -> PlayerContinuationMath.Version {
        .init(id: version.id, title: version.title, technicalLine: version.technicalLine)
    }

    // MARK: Segments

    /// Starts the segment loader. Playback never waits for it.
    private func loadSegments(service: JellyfinService, session: PlaybackSession) {
        segmentTask?.cancel()
        skipState = SkipSegmentState(position: session.startSeconds)
        let duration = session.durationSeconds ?? 0
        if let fake = PlayerLaunchHook.fakeSegments(duration: duration) {
            segments = SkipSegmentPlan.merge(jellyfin: fake, online: [], duration: duration)
            return
        }
        if let ready = prepared?.segments {
            segments = ready
            return
        }
        let values = preferences
        let item = item
        segmentTask = Task { [weak self] in
            let stream = SkipSegmentLoader.segments(
                service: service, item: item, session: session, preferences: values,
                providers: SkipTimingProviders.lookups(enabled: values.activeOnlineSources)
            )
            for await plan in stream {
                guard let self, !Task.isCancelled else { return }
                if plan != self.segments { self.segments = plan }
            }
        }
    }

    /// Auto-skips a segment playback just crossed, and keeps the pill on the
    /// segment under the playhead.
    private func updateSkipPrompt(engine: any PlayerEngine, now: Double) {
        let time = effectiveTime
        let actions = preferences.actions
        if !scrubbing, let crossed = skipState.autoSkip(advancingTo: time, segments: segments, actions: actions) {
            if nextEpisode != nil, SkipSegmentPlan.creditsReachEnd(crossed, duration: engine.duration) {
                // Skipping credits that run to the end is moving on. With
                // autoplay off, the Up Next card offers it instead.
                requestAutomaticAdvance()
                return
            }
            engineSeek(to: crossed.end)
            PlayerHaptics.selection()
            undoUntil = now + PlayerContinuationMath.undoWindow
            showPrompt(SkipPrompt(segment: crossed, undo: true), now: now)
            AccessibilityNotification.Announcement(crossed.kind.skippedAnnouncement).post()
            return
        }

        if let until = undoUntil, skipPrompt?.undo == true {
            if now < until { return }
            undoUntil = nil
        }

        if let active = skipState.active(at: time, segments: pillSegments, actions: actions) {
            if let current = skipPrompt, !current.undo, current.segment.kind == active.kind,
               current.segment.start < active.end, active.start < current.segment.end {
                // The same segment, perhaps with new edges from a re-merge.
                if current.segment != active { skipPrompt = SkipPrompt(segment: active, undo: false) }
                if !skipPromptActive { skipPromptActive = true }
            } else {
                showPrompt(SkipPrompt(segment: active, undo: false), now: now)
                if !upNextVisible {
                    AccessibilityNotification.Announcement("\(active.kind.skipLabel) available").post()
                }
            }
        } else if skipPromptActive {
            skipPromptActive = false
        }

        let holding = skipPromptActive && (PlayerAccessibility.voiceOverRunning || now - skipShownAt < PlayerContinuationMath.skipPillHold)
        if skipPromptHolding != holding { skipPromptHolding = holding }
    }

    private func showPrompt(_ prompt: SkipPrompt, now: Double) {
        skipShownAt = now
        skipPrompt = prompt
        skipPromptActive = true
        skipPromptHolding = true
    }

    /// The pill's action: skip the segment, or take an auto-skip back.
    func activateSkipPrompt() {
        guard let prompt = skipPrompt, skipPromptActive else { return }
        bumpAutoHide()
        if prompt.undo {
            // The segment is offered again and only asks from now on.
            skipState.undoSkip(prompt.segment)
            undoUntil = nil
            engineSeek(to: prompt.segment.start)
            skipShownAt = ProcessInfo.processInfo.systemUptime
            skipPrompt = SkipPrompt(segment: prompt.segment, undo: false)
        } else if nextEpisode != nil, SkipSegmentPlan.creditsReachEnd(prompt.segment, duration: duration) {
            playNext()
        } else {
            // Marked before the seek: late position updates can land a few
            // frames before the segment's end.
            skipState.markSkipped(prompt.segment)
            engineSeek(to: prompt.segment.end)
            skipPromptActive = false
        }
    }

    // MARK: Next episode

    /// Looks up the next episode and the server's autoplay setting.
    private func startContinuation() {
        guard item.kind == .episode, let service = appModel.service else { return }
        let item = item
        let run = run
        continuationTask = Task { [weak self] in
            async let nextRequest = service.nextEpisode(after: item)
            if run.autoplay == nil {
                run.autoplay = (try? await service.nextEpisodeAutoplay()) ?? true
            }
            let next = try? await nextRequest
            guard let self, !self.closed, !Task.isCancelled else { return }
            self.autoplay = run.autoplay ?? true
            self.nextEpisode = next
        }
    }

    /// The Up Next card: when it shows, its countdown, and the end of the file.
    private func updateUpNext(engine: any PlayerEngine) {
        guard let next = nextEpisode else { return }
        let duration = engine.duration
        guard duration > 0 else { return }
        let position = effectiveTime
        let cardTime = SkipSegmentPlan.upNextTime(segments: segments, duration: duration)

        if preloadTask == nil, let cardTime,
           PlayerContinuationMath.shouldPreloadNext(position: position, duration: duration, cardTime: cardTime) {
            preload(next)
        }

        let canAutoAdvance = autoplay && run.sleepTimer != .endOfTitle && !stopAfterCurrentItem
        if engine.ended {
            switch upNext {
            case .offered where countdown != nil && canAutoAdvance:
                // The countdown ran into the end of the file.
                requestAutomaticAdvance()
                return
            case .hidden, .dismissed, .offered:
                // At the real end a 5 s countdown runs once more unless sleep timer stops playback.
                if !endCountdownUsed {
                    endCountdownUsed = true
                    showCard(.ended, countdown: canAutoAdvance ? SkipSegmentPlan.endCountdown : nil)
                }
            case .ended, .stillWatching, .advancing:
                break
            }
        } else if let cardTime {
            switch upNext {
            case .hidden:
                if SkipSegmentPlan.offersUpNext(at: position, segments: segments, duration: duration) {
                    showCard(.offered, countdown: canAutoAdvance ? SkipSegmentPlan.countdownLength(remaining: duration - position) : nil)
                }
            case .offered, .dismissed, .ended:
                // Seeking back before the card hides it. It can come back.
                if position < cardTime - 1 {
                    upNext = .hidden
                    countdown = nil
                    endCountdownUsed = false
                }
            case .stillWatching, .advancing:
                break
            }
        }

        guard let countdown else { return }
        let date = Date.now
        let counting = upNext == .ended || (upNext == .offered && engine.isPlaying)
        let running = canAutoAdvance && counting && drawer == nil && !scrubbing && !PlayerAccessibility.voiceOverRunning
        let current = countdown.running == running ? countdown : countdown.setting(running: running, at: date)
        if current != countdown { self.countdown = current }
        if current.running, current.remaining(at: date) <= 0 {
            self.countdown = nil
            requestAutomaticAdvance()
        }
    }

    private func showCard(_ phase: UpNextPhase, countdown seconds: Double?) {
        upNext = phase
        countdown = seconds.map { PlayerCountdown(total: $0, remaining: $0, anchor: .now, running: false) }
        if let nextEpisode, drawer == nil {
            AccessibilityNotification.Announcement("Up next: \(nextEpisode.upNextLine)").post()
        }
    }

    /// Moves on without input: asks "Still watching?" first when the check
    /// is due. Never with autoplay off, an active End-of-video sleep timer, or while VoiceOver runs.
    private func requestAutomaticAdvance() {
        guard nextEpisode != nil, !closed, autoplay, run.sleepTimer != .endOfTitle, !stopAfterCurrentItem, !PlayerAccessibility.voiceOverRunning else { return }
        switch upNext {
        case .advancing, .stillWatching: return
        default: break
        }
        if run.stillWatching.shouldPrompt() {
            // Unlock controls so the "Still watching?" card is visible and actionable.
            if run.controlsLocked { unlockControls() }
            upNext = .stillWatching
            countdown = nil
            AccessibilityNotification.Announcement("Still watching?").post()
            return
        }
        run.stillWatching.recordAutoAdvance()
        advance()
    }

    /// The Next episode button, the card's play button, and Continue.
    func playNext() {
        stopAfterCurrentItem = false
        recordInput()
        advance()
    }

    /// "Watch credits", "Cancel", or Menu on the Siri Remote.
    func dismissUpNext() {
        recordInput()
        bumpAutoHide()
        upNext = .dismissed
        countdown = nil
    }

    /// "Stop" at "Still watching?" closes the player.
    func stopWatching() {
        recordInput()
        onStop?()
    }

    private func advance() {
        guard let next = nextEpisode, !closed, upNext != .advancing else { return }
        upNext = .advancing
        countdown = nil
        var episode = preparedNext ?? PreparedEpisode(item: next)
        if !episode.versionResolved { episode.match = currentVersion }
        onAdvance?(self, episode)
    }

    /// Loads the next episode's session, segments and artwork ahead of the
    /// card, and warms its opening bytes.
    private func preload(_ next: MediaItem) {
        guard let service = appModel.service else { return }
        let match = currentVersion
        let values = preferences
        let artwork = Self.preloadArtwork(for: next, service: service)
        let playback = appModel.playbackPreferences
        preloadTask = Task { [weak self] in
            var episode = PreparedEpisode(item: next, match: match)
            if let match, let versions = try? await service.mediaVersions(for: next) {
                episode.mediaSourceID = PlayerContinuationMath.matchingVersion(current: match, in: versions.map(Self.version))
            }
            episode.versionResolved = true
            if let session = try? await service.playbackSession(for: next, client: .aether, mediaSourceID: episode.mediaSourceID, streamingQuality: values.streamingQuality) {
                episode.session = session
                // the debrid link's first byte takes 2 to 3 s; spend it now
                PlaybackPrefetch.shared.warmNext(session, name: next.name, preferences: playback)
                var plan: [SkipSegment]?
                let stream = SkipSegmentLoader.segments(
                    service: service, item: next, session: session, preferences: values,
                    providers: SkipTimingProviders.lookups(enabled: values.activeOnlineSources)
                )
                for await value in stream { plan = value }
                episode.segments = plan
            }
            for url in artwork {
                _ = await ImagePipeline.shared.image(for: url)
            }
            guard !Task.isCancelled else { return }
            self?.preparedNext = episode
        }
    }

    /// The images the next episode shows first: the loading backdrop and
    /// wordmark, and the card's still.
    private static func preloadArtwork(for item: MediaItem, service: JellyfinService) -> [URL] {
        var urls = stillSources(for: item, service: service).prefix(1).map { $0 }
        if let backdrop = (item.backdrop ?? item.poster).flatMap({ service.imageURL($0, maxWidth: 1920) }) { urls.append(backdrop) }
        if let logo = item.logo.flatMap({ service.imageURL($0, maxWidth: 1200) }) { urls.append(logo) }
        return urls
    }

    /// The episode's own still, then the show's backdrop. Episode items
    /// carry the show's images, so the still is asked for by ID; Jellyfin
    /// serves it without a tag.
    static func stillSources(for item: MediaItem, service: JellyfinService?) -> [URL] {
        guard let service else { return [] }
        var urls: [URL] = []
        if item.kind == .episode, let still = service.imageURL(ImageRef(itemID: item.id, kind: .primary, tag: ""), maxWidth: 480) {
            urls.append(still)
        }
        if let backdrop = (item.backdrop ?? item.poster).flatMap({ service.imageURL($0, maxWidth: 480) }) {
            urls.append(backdrop)
        }
        return urls
    }
}
