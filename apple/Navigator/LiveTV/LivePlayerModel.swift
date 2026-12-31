#if os(iOS)
import NavigatorKit
import NavigatorPlayer
import SwiftUI

/// Whether a load has thrown, read while waiting for its first picture.
@MainActor private final class LoadOutcome {
    var began = false
    var failed = false
}

// a model of its own, not a mode of `PlayerModel`: a channel has no resume
// point, length, chapters, segments, next episode or progress reports, and
// those are most of that model.
/// One live TV session: the channel on screen, the engine that plays it,
/// and the way back when the channel breaks.
@MainActor
@Observable
final class LivePlayerModel {
    /// The channel on screen.
    private(set) var channel: LiveChannel
    // parity: search.live-games
    /// What the viewer opened, as it is in the list: a channel, or a game with every channel that has it.
    private(set) var place: LiveChannel
    // parity: browse.live-versions
    /// The server's channels that show this one, best first, and the one that plays. For a game on several channels, one of each.
    private(set) var versions: [LiveChannel] = []
    private(set) var versionID: String
    /// What is on.
    private(set) var program: LiveProgram?
    /// The schedule has said what is on, or that nothing is.
    private(set) var knowsProgram = false
    private(set) var engine: (any PlayerEngine)?
    /// This channel has shown a picture. Stays true while it reconnects.
    private(set) var firstFrame = false
    private(set) var failed = false
    /// The channel takes long to show its first picture, so the viewer hears about it.
    private(set) var slow = false
    /// The video surface has a picture: this channel's, or the last one's while a copy of it is made.
    private(set) var pictureUp = false
    /// The last channel's picture. It stays, dimmed, until the next one shows.
    private(set) var held: PlayerStill?
    private(set) var reconnecting = false
    private(set) var chromeVisible = true
    /// The screen has the shape it keeps. A phone turns when the player opens:
    /// the controls would turn with it, and the engine's set-up would drop its frames.
    var isSettled = false
    private(set) var isClosing = false
    private(set) var seekFeedback: PlayerModel.SeekFeedback?
    private(set) var now = Date.now
    /// The drawer on screen.
    private(set) var drawer: Drawer?

    enum Drawer { case tracks, channels, versions }

    let lineup: LiveLineup

    @ObservationIgnored private let service: JellyfinService?
    @ObservationIgnored let live: LiveTVModel?
    @ObservationIgnored private let settings: AppSettings
    // a new channel and a reconnect both bring new tracks, so the choice is kept as what it was, not as an id.
    @ObservationIgnored private var audioChoice: PlayerTrack?
    @ObservationIgnored private var subtitleChoice: PlayerTrack?
    @ObservationIgnored private var audioSource: [PlayerTrack] = []
    @ObservationIgnored private var schedule: [LiveProgram] = []
    @ObservationIgnored private var playback: LivePlayback?
    @ObservationIgnored private var streamIndex = 0
    /// The versions of this channel that did not play.
    @ObservationIgnored private var broken: Set<String> = []
    /// The versions that a check the viewer asked for has not reached.
    private var unchecked: Set<String> = []
    /// The version the viewer chose from the list, until it shows a picture.
    @ObservationIgnored private var choice: String?
    @ObservationIgnored private var versionsTask: Task<Void, Never>?
    @ObservationIgnored private var openTask: Task<Void, Never>?
    @ObservationIgnored private var waitTask: Task<Void, Never>?
    @ObservationIgnored private var scheduleTask: Task<Void, Never>?
    @ObservationIgnored private var loop: Task<Void, Never>?
    @ObservationIgnored private var feedbackTask: Task<Void, Never>?
    @ObservationIgnored private var lastInteraction = ProcessInfo.processInfo.systemUptime
    @ObservationIgnored private var recovery = LiveRecovery()
    @ObservationIgnored private var seenResets = 0
    @ObservationIgnored private var edge = LiveEdge()
    @ObservationIgnored private var stalledSince: TimeInterval?
    /// When the stream on screen showed its first picture.
    @ObservationIgnored private var shownAt: TimeInterval = 0
    @ObservationIgnored private var closed = false

    /// A stream that shows nothing for this long loses its turn to the next one.
    private static let firstFrameTimeout: TimeInterval = 20
    /// Most channels show in 1 to 4 seconds. After this long, silence looks like a fault.
    private static let slowAfter: Duration = .seconds(5)
    /// A channel that buffers this long is broken, not slow.
    private static let stallTimeout: TimeInterval = 20
    /// A stream that breaks sooner than this gives its turn to the channel's next one.
    private static let steady: TimeInterval = 120
    /// Versions of one channel to try before the viewer hears that it does not open.
    private static let versionTries = 3
    /// Versions to look at without being asked.
    private static let mostChecks = 12

    init(request: LiveRequest, service: JellyfinService?, live: LiveTVModel?, settings: AppSettings) {
        place = request.channel
        channel = request.channel.station
        versionID = request.channel.id
        lineup = LiveLineup(channels: request.lineup, source: live?.source)
        self.service = service
        self.live = live
        self.settings = settings
        // the first frame has the program already, or the name would be the title for a moment.
        program = Self.known(on: channel, in: lineup)
    }

    private static func known(on channel: LiveChannel, in lineup: LiveLineup) -> LiveProgram? {
        lineup.program(on: channel.id, at: .now) ?? channel.current.flatMap { $0.isAiring(at: .now) ? $0 : nil }
    }

    // MARK: State for the views

    var controlsVisible: Bool { isSettled && (!firstFrame || failed || chromeVisible) }
    var isPlaying: Bool { engine?.isPlaying ?? false }
    /// Behind the broadcast, so there is a way back to offer.
    private(set) var isBehind = false
    var canGoBack: Bool {
        guard let engine, let range = engine.liveRange else { return false }
        return engine.position - range.lowerBound > 3
    }
    /// The broadcast time of the picture on screen.
    var playheadTime: Date { now.addingTimeInterval(-(isBehind ? engine?.secondsBehindLive ?? 0 : 0)) }

    /// How far back the viewer can go, or nil when the channel cannot.
    var rewind: LiveRewind? {
        guard let engine else { return nil }
        return LiveRewind(range: engine.liveRange, position: engine.position, secondsBehindLive: engine.secondsBehindLive, isBehind: isBehind, now: now)
    }

    var previousChannel: LiveChannel? { lineup.neighbor(of: place.id, step: -1) }
    var nextChannel: LiveChannel? { lineup.neighbor(of: place.id, step: 1) }

    /// The game, when there is more than one channel to watch it on.
    var game: LiveGame? { place.game.flatMap { $0.isOnSeveral ? $0 : nil } }

    /// "Rockets at Lakers", while the game is on.
    // each channel has another name for it, and the title must not change with the channel.
    var gameTitle: String? {
        guard let game = place.game, program.map(game.isShown) ?? true else { return nil }
        return game.title
    }

    /// The channel of the game that a version is of.
    func channel(of version: LiveChannel) -> LiveChannel {
        game?.channels.first { $0.versions.contains { $0.id == version.id } } ?? channel
    }

    // MARK: Opening

    func start() {
        guard !closed, loop == nil else { return }
        UIApplication.shared.isIdleTimerDisabled = true
        tune(to: place)
        loop = Task { [weak self] in
            while !Task.isCancelled {
                self?.tick()
                try? await Task.sleep(for: .milliseconds(250))
            }
        }
    }

    /// Changes the channel in place.
    func tune(to next: LiveChannel) {
        place = next
        show(next.station)
        firstFrame = false
        setDrawer(nil)
        audioChoice = nil
        recovery = LiveRecovery()
        streamIndex = 0
        broken = []
        unchecked = []
        choice = nil
        if game != nil {
            versionsTask?.cancel()
            versions = next.gameVersions { [live] in live?.chosenVersion(of: $0) }
            versionID = versions[0].id
        } else {
            versions = channel.bestFirst
            versionID = live?.chosenVersion(of: channel) ?? versions[0].id
            findVersions()
        }
        open()
    }

    private func show(_ next: LiveChannel) {
        channel = next
        // the list can be hours old by now, and an old program must not name the new channel.
        program = Self.known(on: next, in: lineup)
        knowsProgram = false
        schedule = []
        loadSchedule()
    }

    /// Looks for the copies that the list this channel came from does not have.
    private func findVersions() {
        versionsTask?.cancel()
        let channel = channel
        versionsTask = Task { [weak self, live] in
            guard let found = await live?.versions(of: channel), !Task.isCancelled else { return }
            self?.versions = found
            self?.measureVersions()
        }
    }

    /// Changes to another version of the channel, and closes the list.
    func selectVersion(_ version: LiveChannel) {
        closeDrawer()
        guard version.id != versionID else {
            if failed { retry() }
            return
        }
        // a channel for one game says nothing about the channel's versions.
        choice = game == nil ? version.id : nil
        broken = []
        change(to: version.id)
    }

    private func change(to id: String) {
        versionID = id
        if let version = versions.first(where: { $0.id == id }) {
            let next = channel(of: version)
            if next.id != channel.id { show(next) }
        }
        audioChoice = nil
        recovery = LiveRecovery()
        streamIndex = 0
        firstFrame = false
        open()
    }

    func retry() {
        recovery = LiveRecovery()
        streamIndex = 0
        broken = []
        // a channel that played before starts over, with its loading state.
        firstFrame = false
        held = nil
        open()
    }

    private func open() {
        guard !isClosing else { return }
        openTask?.cancel()
        failed = false
        reconnecting = false
        stalledSince = nil
        waitForPicture()
        // the old channel goes quiet at once.
        engine?.pause()
        openTask = Task { [weak self] in await self?.change() }
    }

    /// Keeps the last picture, ends its stream, then opens the channel.
    private func change() async {
        // several quick changes keep the first picture: only a stream that showed one has another.
        if pictureUp, let engine {
            let still = await engine.lastPicture()
            guard !Task.isCancelled, !closed else { return }
            held = still
        }
        pictureUp = false
        // the provider gets its connection back before the next one opens: many plans allow only one.
        engine?.stop()
        release()
        await live?.stopMeasuring()
        guard !Task.isCancelled, !closed else { return }
        await play()
    }

    private func waitForPicture() {
        waitTask?.cancel()
        // a slow channel's picture has faded out, and must not come back for the next one.
        if slow { held = nil }
        slow = false
        waitTask = Task { [weak self] in
            guard (try? await Task.sleep(for: Self.slowAfter)) != nil, let self, !firstFrame, !failed, !closed else { return }
            slow = true
            AccessibilityNotification.Announcement("Still connecting").post()
        }
    }

    private func showPicture() {
        pictureUp = true
        firstFrame = true
        reconnecting = false
        live?.note(opened: true, versionID)
        measureVersions()
        waitTask?.cancel()
        waitTask = Task { [weak self] in
            // after its fade.
            guard (try? await Task.sleep(for: .milliseconds(400))) != nil else { return }
            self?.held = nil
            self?.slow = false
        }
    }

    /// Tries the channel's streams in turn until one shows a picture. Aether
    /// plays every kind; AVPlayer gets the HLS one last, as in the main player.
    private func play() async {
        guard let service else { return fail() }
        if playback == nil {
            guard let found = try? await service.livePlayback(channelID: versionID, client: .aether) else {
                if !Task.isCancelled { await missed() }
                return
            }
            // the viewer moved on while the server opened a tuner; give it back.
            guard !Task.isCancelled, !closed else {
                await service.closeLive(found)
                return
            }
            playback = found
        }
        while !isSettled {
            guard (try? await Task.sleep(for: .milliseconds(16))) != nil, !closed else { return }
        }
        let streams = playback?.streams ?? []
        for index in streamIndex..<max(streamIndex, streams.count) {
            if await show(streams[index], with: aether()) {
                streamIndex = index
                return
            }
            guard !Task.isCancelled, !closed else { return }
        }
        if let hls = streams.first(where: \.isPlaylist), await show(hls, with: AVPlayerEngine()) { return }
        guard !Task.isCancelled, !closed else { return }
        await missed()
    }

    /// No stream showed a picture. A channel that played before gets the rest of its tries first.
    private func missed() async {
        guard !closed else { return }
        guard reconnecting else { return await giveUp() }
        // the stream that worked last may be the one that broke.
        streamIndex = 0
        reconnect(at: ProcessInfo.processInfo.systemUptime)
    }

    /// This version does not play. The copies share one row, so the next one
    /// gets its turn before the viewer hears that the channel does not open.
    private func giveUp() async {
        broken.insert(versionID)
        live?.note(opened: false, versionID)
        // a channel from a rail has its other versions only after this.
        await versionsTask?.value
        guard !Task.isCancelled, !closed else { return }
        guard broken.count < Self.versionTries, let next = versions.first(where: { !broken.contains($0.id) }) else { return fail() }
        choice = nil
        if drawer == .tracks { setDrawer(nil) }
        change(to: next.id)
    }

    private func aether() -> any PlayerEngine {
        if let engine, engine.client == .aether { return engine }
        return (try? AetherPlayerEngine()) ?? AVPlayerEngine()
    }

    /// Loads a stream and waits for its first picture.
    private func show(_ stream: LiveStream, with engine: any PlayerEngine) async -> Bool {
        if self.engine !== engine {
            self.engine?.stop()
            engine.videoFit = self.engine?.videoFit ?? .fit
            self.engine = engine
        }
        seenResets = engine.liveResets
        // a new load starts at live.
        edge = LiveEdge()
        isBehind = false
        let title = gameTitle ?? program?.name
        let nowPlaying = PlayerNowPlaying(title: title ?? channel.name, subtitle: title == nil ? nil : gameTitle == nil ? channel.name : channel.feedName,
                                          artwork: LiveLogoTiles.shared.artworkURL(channel, service: service))
        let started = ProcessInfo.processInfo.systemUptime
        let outcome = LoadOutcome()
        // an open that never answers must not hold up the next stream.
        let load = Task {
            // the viewer can close the player before this begins.
            guard !isClosing else { throw CancellationError() }
            outcome.began = true
            try await engine.load(PlayerLoadRequest(url: stream.url, headers: stream.headers, nowPlaying: nowPlaying, isLive: true))
        }
        Task { do { try await load.value } catch { outcome.failed = true } }
        while !Task.isCancelled, !closed, self.engine === engine {
            // until the load begins, the engine still reports the last channel's picture.
            // and a picture that still buffers is a frozen one, so the loader stays for it.
            if outcome.began, engine.hasFirstFrame, !engine.isBuffering {
                showPicture()
                shownAt = ProcessInfo.processInfo.systemUptime
                recovery.played(at: shownAt)
                if let choice { live?.choose(choice, of: channel) }
                choice = nil
                bumpAutoHide()
                return true
            }
            if outcome.failed || engine.failed || ProcessInfo.processInfo.systemUptime - started > Self.firstFrameTimeout { break }
            try? await Task.sleep(for: .milliseconds(100))
        }
        load.cancel()
        if self.engine === engine, !Task.isCancelled { engine.stop() }
        return false
    }

    private func fail() {
        // the tracks went with the channel.
        // the lists are the way to another channel or version, so they stay.
        if drawer == .tracks { drawer = nil }
        reconnecting = false
        failed = true
        waitTask?.cancel()
        slow = false
        held = nil
        pictureUp = false
        engine?.stop()
        release()
    }

    /// Gives the server's tuner back.
    private func release() {
        guard let playback, let service else { return }
        self.playback = nil
        Task { await service.closeLive(playback) }
    }

    /// The sound goes at once. The picture stays until the player has faded out.
    func leave() {
        isClosing = true
        // a channel that is on its way, or that the clock finds broken, would start the sound again.
        loop?.cancel()
        openTask?.cancel()
        waitTask?.cancel()
        if pictureUp { engine?.pause() } else { engine?.stop() }
    }

    func close() {
        guard !closed else { return }
        closed = true
        loop?.cancel()
        openTask?.cancel()
        waitTask?.cancel()
        scheduleTask?.cancel()
        versionsTask?.cancel()
        feedbackTask?.cancel()
        engine?.stop()
        release()
        // the versions of the same provider had to wait until now.
        if !failed { measureAfterClose() }
        UIApplication.shared.isIdleTimerDisabled = false
    }

    // MARK: Schedule

    private func loadSchedule() {
        scheduleTask?.cancel()
        let channel = channel
        scheduleTask = Task { [weak self] in
            // a server that opens a channel can be too busy to answer the first time.
            for wait in [Duration.zero, .seconds(5), .seconds(15)] {
                guard (try? await Task.sleep(for: wait)) != nil else { return }
                let now = Date.now
                let found = try? await self?.live?.source.livePrograms(for: [channel], from: now.addingTimeInterval(-1800),
                                                                       to: now.addingTimeInterval(LiveGuideTimeline.chunk))
                guard let self, !Task.isCancelled else { return }
                guard let found else { continue }
                schedule = found
                updateProgram()
                knowsProgram = true
                return
            }
            // no answer is no schedule, and a title that stays empty looks broken.
            self?.knowsProgram = true
        }
    }

    private func updateProgram() {
        // the program of the picture on screen, not of the clock: a viewer
        // ten minutes behind is still watching the last one.
        let playhead = playheadTime
        guard program?.isAiring(at: playhead) != true || program?.channelID != channel.id else { return }
        let next = schedule.first { $0.isAiring(at: playhead) }
        if next != nil || program?.isAiring(at: playhead) != true { program = next }
        // the last one known has ended; ask for more.
        if next == nil, let last = schedule.last, last.end < playhead { loadSchedule(); schedule = [] }
    }

    // MARK: Clock and recovery

    private func tick() {
        now = .now
        updateProgram()
        guard firstFrame, !failed, !reconnecting, let engine else { return }
        let uptime = ProcessInfo.processInfo.systemUptime
        applyTracks(engine)
        if let facts = engine.videoFacts { live?.remember(picture: facts, of: versionID) }

        if engine.isBuffering {
            stalledSince = stalledSince ?? uptime
        } else {
            stalledSince = nil
            edge.update(distance: engine.secondsBehindLive, playing: engine.isPlaying, buffering: false, at: uptime)
            syncEdge()
            if engine.isPlaying { recovery.played(at: uptime) }
        }
        let stalled = stalledSince.map { uptime - $0 > Self.stallTimeout } ?? false
        if engine.failed || engine.ended || engine.liveResets != seenResets || stalled {
            // some providers close a plain stream every 20 seconds and serve the same channel's playlist
            // without a gap. a jump in the stream's clock is no such fault.
            let streams = playback?.streams.count ?? 0
            if engine.liveResets == seenResets, uptime - shownAt < Self.steady, streams > 1 { streamIndex = (streamIndex + 1) % streams }
            reconnect(at: uptime)
            return
        }

        if chromeVisible, drawer == nil, engine.isPlaying, !engine.isBuffering, uptime - lastInteraction >= 5 { setChrome(false) }
    }

    /// The channel broke: opens it again, a little later each time, and
    /// says so when it does not come back.
    private func reconnect(at uptime: TimeInterval) {
        reconnecting = true
        stalledSince = nil
        openTask?.cancel()
        guard let delay = recovery.next(at: uptime) else {
            openTask = Task { [weak self] in await self?.giveUp() }
            return
        }
        openTask = Task { [weak self] in
            guard (try? await Task.sleep(for: .seconds(delay))) != nil else { return }
            // a new look-up: a server can hand out addresses that work once.
            self?.release()
            await self?.play()
        }
    }

    // MARK: Interaction

    func bumpAutoHide() { lastInteraction = ProcessInfo.processInfo.systemUptime }

    private func setChrome(_ visible: Bool) {
        withAnimation(PlayerStyle.ease(visible ? 0.2 : 0.16)) { chromeVisible = visible }
    }

    func surfaceTap() {
        guard firstFrame, !failed else { return }
        setChrome(!chromeVisible)
        bumpAutoHide()
    }

    func surfaceDoubleTap(x: Double, width: Double) {
        guard firstFrame, !failed else { return }
        switch PlayerTimelineMath.doubleTapZone(x: x, width: width) {
        case .backward: if seek(by: -PlayerTimelineMath.seekStep) { PlayerHaptics.selection() }
        case .forward: if seek(by: PlayerTimelineMath.seekStep) { PlayerHaptics.selection() }
        default:
            PlayerHaptics.play(.impact)
            togglePlay()
        }
    }

    func togglePlay() {
        guard let engine else { return }
        if engine.isPlaying { engine.pause() } else { engine.play() }
        setChrome(true)
        bumpAutoHide()
    }

    /// Moves inside what the viewer has watched. False when there is no room.
    @discardableResult
    func seek(by delta: Double) -> Bool {
        guard let engine, let range = engine.liveRange, delta < 0 ? canGoBack : isBehind else { return false }
        bumpAutoHide()
        let target = max(range.lowerBound, engine.position + delta)
        if delta > 0, edge.reachesLive(by: delta) {
            goLive()
        } else {
            if delta < 0 { edge.jumpedBack() }
            syncEdge()
            Task { await engine.seek(to: target) }
        }
        flashSeekFeedback(forward: delta > 0)
        return true
    }

    func goLive() {
        guard let engine else { return }
        bumpAutoHide()
        edge.returnedToLive()
        syncEdge()
        Task {
            await engine.seekToLive()
            // back to live from a pause means watching it.
            if !engine.isPlaying { engine.play() }
        }
    }

    private func syncEdge() {
        if isBehind != edge.isBehind { isBehind = edge.isBehind }
    }

    func cycleVideoFit() {
        guard let engine else { return }
        engine.videoFit = engine.videoFit.next
        bumpAutoHide()
    }

    // MARK: Drawers

    func openDrawer(_ panel: Drawer) {
        // a channel that loads has no tracks yet, but the viewer can always choose another channel.
        guard panel != .tracks || (firstFrame && !failed) else { return }
        setDrawer(panel)
        bumpAutoHide()
        if panel == .versions { measureVersions() }
    }

    /// What the picture on screen is. A count of its frames beats what the stream says.
    var videoFacts: PlayerVideoFacts? {
        guard let facts = engine?.videoFacts else { return nil }
        return live?.picture(of: versionID)?.updated(with: facts) ?? facts
    }

    // parity: browse.live-versions
    /// A check needs a channel that plays, or one that gave up.
    var canCheckVersions: Bool { live?.isChecking == false && (firstFrame || failed) }

    /// Looks at every version again because the viewer asked for it.
    func checkVersions() {
        guard canCheckVersions else { return }
        unchecked = Set(versions.map(\.id))
        // the player already says what the one on screen looks like.
        if !failed { unchecked.remove(versionID) }
        look(at: versions, playing: failed ? nil : true, again: unchecked)
    }

    /// Learns what the versions look like while their list is open.
    private func measureVersions() {
        guard drawer == .versions, firstFrame, settings.checksLiveVersions, live?.isChecking == false else { return }
        // a final can be on forty channels, and each look opens a stream.
        look(at: Array(versions.prefix(Self.mostChecks)), playing: true)
    }

    /// Then the versions of the provider that played. The ones the viewer asked for get their look on any network.
    private func measureAfterClose() {
        let network = NetworkConditions.shared
        let all = game == nil && settings.checksLiveVersions && !network.isExpensive && !network.isConstrained
        guard all || !unchecked.isEmpty else { return }
        look(at: all ? versions : versions.filter { unchecked.contains($0.id) }, playing: false, again: unchecked)
    }

    /// `playing` is nil when the channel did not open, so no provider is busy.
    private func look(at chosen: [LiveChannel], playing: Bool?, again: Set<String> = []) {
        guard let live, let service else { return }
        let own = versions.first { $0.id == versionID }
        guard playing == nil || own != nil else { return }
        live.measurePictures(of: chosen, besides: playing == nil ? nil : own, playing: playing ?? true, again: again) { [weak self] version in
            let playback = try await service.livePlayback(channelID: version.id, client: .aether)
            // the server's own copy has another picture. a playlist takes two requests more than a plain stream.
            let streams = playback.streams.filter { !$0.isConverted }
            let found: Result<PlayerVideoFacts?, any Error>
            do {
                guard let stream = streams.first(where: { !$0.isPlaylist }) ?? streams.first else { throw URLError(.resourceUnavailable) }
                found = .success(try await StreamMeter.measure(stream))
            } catch {
                found = .failure(error)
            }
            // in a task of its own: the tuner goes back even when nobody waits for the answer.
            await Task { await service.closeLive(playback) }.value
            if !Task.isCancelled { await self?.checked(version.id) }
            return try found.get()
        }
    }

    private func checked(_ versionID: String) { unchecked.remove(versionID) }

    func closeDrawer() {
        setDrawer(nil)
        bumpAutoHide()
    }

    private func setDrawer(_ panel: Drawer?) {
        guard drawer != panel else { return }
        withAnimation(PlayerStyle.ease(panel == nil ? 0.18 : 0.24)) { drawer = panel }
    }

    /// Changes to a channel from the list, and closes the list, as a chapter does.
    func selectChannel(_ next: LiveChannel) {
        guard next.id == place.id else { return tune(to: next) }
        closeDrawer()
        // the channel on screen needs no new start, unless it broke.
        if failed { retry() }
    }

    // MARK: Tracks

    func selectAudio(_ id: Int) {
        guard let engine, let track = engine.audioTracks.first(where: { $0.id == id }) else { return }
        audioChoice = track
        engine.selectAudioTrack(id)
    }

    /// Nil turns subtitles off. The choice holds for the channels after this one.
    func selectSubtitle(_ id: Int?) {
        guard let engine else { return }
        if let id {
            guard let track = engine.subtitleTracks.first(where: { $0.id == id }) else { return }
            subtitleChoice = track
        }
        settings.liveSubtitlesEnabled = id != nil
        engine.selectSubtitleTrack(id)
    }

    /// Gives new tracks the viewer's choices. Captions appear some seconds into a channel.
    private func applyTracks(_ engine: any PlayerEngine) {
        if settings.liveSubtitlesEnabled {
            if engine.selectedSubtitleTrackID == nil, !engine.subtitleTracks.isEmpty {
                let sorted = PlayerTrackLanguage.sorted(Array(engine.subtitleTracks.enumerated())) { $0.element.display(index: $0.offset) }
                if let track = Self.track(like: subtitleChoice, in: engine.subtitleTracks) ?? sorted.first?.element { engine.selectSubtitleTrack(track.id) }
            }
        } else if engine.selectedSubtitleTrackID != nil {
            // an engine can turn on a stream's default track by itself.
            engine.selectSubtitleTrack(nil)
        }
        if engine.audioTracks != audioSource {
            audioSource = engine.audioTracks
            if let track = Self.track(like: audioChoice, in: audioSource), track.id != engine.selectedAudioTrackID { engine.selectAudioTrack(track.id) }
        }
    }

    private static func track(like choice: PlayerTrack?, in tracks: [PlayerTrack]) -> PlayerTrack? {
        guard let choice else { return nil }
        return tracks.first { $0.id == choice.id && $0.name == choice.name && $0.language == choice.language }
            ?? tracks.first { $0.name == choice.name && $0.language == choice.language }
            ?? tracks.first { $0.language != nil && $0.language == choice.language }
    }

    private func flashSeekFeedback(forward: Bool) {
        let step = Int(PlayerTimelineMath.seekStep)
        seekFeedback = PlayerModel.SeekFeedback(forward: forward, amount: seekFeedback.map { $0.forward == forward ? $0.amount + step : step } ?? step)
        feedbackTask?.cancel()
        feedbackTask = Task { [weak self] in
            guard (try? await Task.sleep(for: .milliseconds(750))) != nil else { return }
            self?.seekFeedback = nil
        }
    }
}
#endif
