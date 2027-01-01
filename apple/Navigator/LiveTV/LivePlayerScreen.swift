#if os(iOS)
import NavigatorKit
import NavigatorPlayer
import SwiftUI

/// The full-screen live player. It looks and moves as the main player does,
/// with what a channel needs in place of a timeline: the program's own
/// progress, channel up and down, and the way back to live.
struct LivePlayerScreen: View {
    let request: LiveRequest

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    @State private var model: LivePlayerModel?
    @State private var shown = false
    /// The page behind can't be seen, so what it does with the status bar's space can't either.
    @State private var covers = false
    /// Black over the player while the phone turns back.
    @State private var curtain = false
    /// The black is all that is left.
    @State private var isBehindCurtain = false
    @State private var turn = LiveTurn()

    var body: some View {
        ZStack {
            LiveLight.beyond(.black)
            if let model { LivePlayerContent(model: model, onClose: close).opacity(isBehindCurtain ? 0 : 1) }
            LiveLight.beyond(.black).opacity(curtain ? 1 : 0)
        }
        .background { LiveTurnObserver(turn: turn) }
        .ignoresSafeArea()
        .opacity(shown ? 1 : 0)
        .presentationBackground(.clear)
        .statusBarHidden(covers)
        .persistentSystemOverlays(.hidden)
        .onAppear {
            guard model == nil else { return PlayerOrientation.enterPlayer() }
            let model = LivePlayerModel(request: request, service: app.service, live: app.liveTV, settings: settings)
            self.model = model
            model.start()
            withAnimation(.easeOut(duration: 0.2)) { shown = true } completion: {
                covers = true
                // after the fade, or the page would be seen turning.
                Task {
                    await turn.run(PlayerOrientation.enterPlayer)
                    model.isSettled = true
                }
            }
        }
        .onDisappear {
            model?.close()
            PlayerOrientation.leavePlayer()
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("live-player")
    }

    /// The same the other way: the phone turns back out of sight, and then
    /// the page is there as the viewer left it.
    private func close() {
        guard model?.isClosing != true else { return }
        model?.leave()
        withAnimation(.easeOut(duration: LiveTurn.isNeeded ? 0.16 : 0)) { curtain = LiveTurn.isNeeded } completion: {
            // a fade thins every layer by itself, so the picture would show through the black.
            isBehindCurtain = curtain
            Task {
                await turn.run(PlayerOrientation.leavePlayer)
                // the page takes its place again before it shows.
                covers = false
                await PlayerCover.pageSettles()
                withAnimation(.easeOut(duration: 0.2)) { shown = false } completion: {
                    var transaction = Transaction()
                    transaction.disablesAnimations = true
                    withTransaction(transaction) { dismiss() }
                }
            }
        }
    }
}

/// Turns a phone for the player and says when it has turned.
@MainActor
private final class LiveTurn {
    static var isNeeded: Bool { UIDevice.current.userInterfaceIdiom == .phone }

    private var waiting: (id: Int, CheckedContinuation<Void, Never>)?
    private var count = 0

    func run(_ turn: () -> Void) async {
        guard Self.isNeeded else { return turn() }
        count += 1
        let id = count
        await withCheckedContinuation { continuation in
            waiting = (id, continuation)
            // nobody sees the turn, so nobody waits for it: animated, it takes 600 ms.
            UIView.setAnimationsEnabled(false)
            turn()
            Task {
                // a screen that is shared or mirrored can stay as it is.
                try? await Task.sleep(for: .milliseconds(700))
                if waiting?.id == id { finish() }
            }
        }
    }

    func finish() {
        UIView.setAnimationsEnabled(true)
        waiting?.1.resume()
        waiting = nil
    }
}

/// UIKit is the one that knows when a turn ends.
private struct LiveTurnObserver: UIViewControllerRepresentable {
    let turn: LiveTurn

    final class Controller: UIViewController {
        var turn: LiveTurn?

        override func viewWillTransition(to size: CGSize, with coordinator: any UIViewControllerTransitionCoordinator) {
            super.viewWillTransition(to: size, with: coordinator)
            coordinator.animate(alongsideTransition: nil) { [weak self] _ in self?.turn?.finish() }
        }
    }

    func makeUIViewController(context: Context) -> Controller {
        let controller = Controller()
        controller.turn = turn
        controller.view.isUserInteractionEnabled = false
        controller.view.backgroundColor = .clear
        return controller
    }

    func updateUIViewController(_ controller: Controller, context: Context) {}
}

/// The art beside the title also supplies the colors while the stream opens.
private enum LivePlayerTile {
    case game(MatchupTile)
    case channel(LiveLogoDisplay.Frame)
}

private struct LivePlayerContent: View {
    let model: LivePlayerModel
    let onClose: () -> Void

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(HapticsService.self) private var haptics
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.scenePhase) private var scenePhase
    @State private var pip = PlayerPictureInPicture()
    @State private var airPlay = PlayerAirPlayRoutes()
    @State private var adjustments = PlayerAdjustments()
    @State private var logo = LiveLogoDisplay()
    /// From the bottom of the screen to the top of the title row. Subtitles lift just above it.
    @State private var chromeTop: Double?
    nonisolated private static let stageSpace = "live-player-stage"

    var body: some View {
        GeometryReader { proxy in
            let layout = metrics(proxy)
            ZStack { stage(layout: layout, size: proxy.size) }
                .coordinateSpace(.named(Self.stageSpace))
                .frame(width: proxy.size.width, height: proxy.size.height)
        }
        .ignoresSafeArea()
        .onChange(of: model.engine?.pictureInPictureSourceID) { syncEngine() }
        .onChange(of: model.firstFrame) { syncEngine() }
        .onAppear { adjustments.reapplyChosenBrightness() }
        .onDisappear {
            pip.stop()
            airPlay.stop()
            adjustments.restoreBrightness()
        }
        .onChange(of: scenePhase) { _, phase in
            // brightness is the whole phone's, so it goes back while the app is away.
            if phase == .active { adjustments.reapplyChosenBrightness() } else { adjustments.restoreBrightness() }
        }
    }

    private func syncEngine() {
        guard let engine = model.engine else { return }
        pip.sync(engine: engine)
        airPlay.attach(engine)
    }

    private func metrics(_ proxy: GeometryProxy) -> PlayerLayoutMetrics {
        let insets = proxy.safeAreaInsets
        let traits = UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(dynamicTypeSize))
        return PlayerLayoutMetrics(
            width: proxy.size.width, height: proxy.size.height,
            insets: PlayerInsets(top: insets.top, leading: insets.leading, bottom: insets.bottom, trailing: insets.trailing),
            fontScale: UIFontMetrics.default.scaledValue(for: 1, compatibleWith: traits),
            iPhone: UIDevice.current.userInterfaceIdiom == .phone
        )
    }

    private var titleTile: LivePlayerTile {
        if model.gameTitle != nil, let tile = model.game.flatMap(TennisArtwork.shared.tile) { return .game(tile) }
        return .channel(logo.frame(model.channel, source: settings.channelLogoSource))
    }

    @ViewBuilder private func stage(layout: PlayerLayoutMetrics, size: CGSize) -> some View {
        let live = model.firstFrame && !model.failed
        if let engine = model.engine {
            PlayerVideoSurface(engine: engine)
                .accessibilityElement()
                .accessibilityLabel("Video")
                .accessibilityIdentifier("player-video")
            LiveHeldPicture(still: model.held, fit: engine.videoFit, covers: !model.pictureUp, faded: model.slow, dimmed: !live)
            if live, !engine.subtitleBitmaps.isEmpty { PlayerSubtitleBitmaps(engine: engine) }
        }

        // on through a channel change, for the controls over the held picture.
        LinearGradient(stops: PlayerStyle.scrimStops, startPoint: .top, endPoint: .bottom)
            .opacity(model.controlsVisible ? 1 : 0)
            .animation(reduceMotion ? nil : PlayerStyle.ease(model.controlsVisible ? 0.2 : 0.16), value: model.controlsVisible)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        let tile = titleTile
        LiveLight(tile: tile, flat: !model.isSettled, alone: model.held == nil || model.slow)
            .opacity(model.pictureUp || model.failed ? 0 : 1)
            .animation(PlayerStyle.ease(0.24), value: model.pictureUp)

        if live {
            PlayerGesturePlane(
                onTap: { model.surfaceTap() },
                onDoubleTap: { model.surfaceDoubleTap(x: $0, width: size.width) },
                // no 2x: a channel has nothing ahead to speed into.
                onHoldBegan: {},
                onHoldEnded: {},
                onSwipeBegan: {
                    adjustments.begin($0)
                    haptics.prepare(.endStop)
                },
                onSwipe: { if adjustments.update(fraction: $0) { haptics.play(.endStop) } },
                onSwipeEnded: { adjustments.end() }
            )
            .accessibilityHidden(true)
            PlayerVolumeHost(adjustments: adjustments, engine: model.engine)
                .frame(width: 1, height: 1)
                .allowsHitTesting(false)
                .accessibilityHidden(true)

            if let text = model.engine?.subtitleText, !text.isEmpty { subtitles(text, layout: layout, size: size) }

            PlayerSeekFeedback(feedback: model.seekFeedback, layout: layout, size: size)
        }
        transport(layout: layout, live: live)

        if model.failed { errorOverlay(layout: layout) }

        topBar(layout: layout, live: live)
        // stays through a channel change, so a viewer can keep moving through the list.
        bottomChrome(layout: layout, live: live, size: size, tile: tile)
            // the error speaks for a channel that did not open.
            .accessibilityHidden(model.failed)

        // parity: player.tracks
        if live, model.drawer == .tracks, let engine = model.engine {
            PlayerDrawerShell(title: "Audio & subtitles", identifier: "player-drawer-tracks", layout: layout, onClose: model.closeDrawer) {
                // no timing here: a channel's sound and words come together.
                PlayerTrackSections(engine: engine, noSubtitles: "No subtitles found on this channel yet.",
                                    onSelectAudio: { model.selectAudio($0) }, onSelectSubtitle: { model.selectSubtitle($0) })
            }
            .zIndex(40)
        }
        // also over a channel that loads or did not open.
        if model.drawer == .channels {
            PlayerDrawerShell(title: "Channels", identifier: "player-drawer-channels", layout: layout, onClose: model.closeDrawer) {
                LiveChannelList(model: model)
            }
            .zIndex(40)
        }

        // parity: browse.live-versions
        if model.drawer == .versions {
            // parity: search.live-games
            PlayerDrawerShell(title: model.game.map { "On \($0.channels.count) channels" } ?? "Versions", identifier: "player-drawer-versions",
                              layout: layout, onClose: model.closeDrawer) {
                LiveVersionList(model: model)
            } accessory: {
                let checking = model.live?.isChecking == true, what = model.game == nil ? "versions" : "channels"
                PlayerDrawerButton(label: checking ? "Checking \(what)" : "Check \(what) again", identifier: "live-player-versions-check") {
                    model.checkVersions()
                } glyph: { size in
                    RefreshGlyph(spinning: checking, size: size)
                }
                .disabled(!model.canCheckVersions)
            }
            .zIndex(40)
        }

        if live {
            Color.clear
                .frame(width: 4, height: 4)
                .accessibilityElement()
                .accessibilityIdentifier("player-first-frame")
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }

    // MARK: Subtitles

    /// The viewer's own subtitle appearance, above the controls while they show.
    private func subtitles(_ text: String, layout: PlayerLayoutMetrics, size: CGSize) -> some View {
        let raised = model.controlsVisible
            ? PlayerSubtitleStyle.raisedBottom(visibleChromeTops: [chromeTop].compactMap { $0 }, estimate: layout.subtitleRaisedBottom)
            : layout.subtitleBaseBottom
        let lift = max(0, raised - layout.subtitleBaseBottom)
        return VStack {
            Spacer(minLength: 0)
            PlayerSubtitleText(text: text, fontSize: layout.subtitleFontSize, size: settings.subtitleSize,
                               color: settings.subtitleColor, outline: settings.subtitleOutline, background: settings.subtitleBackground)
                .frame(maxWidth: size.width * PlayerSubtitleStyle.maxWidthFraction)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, layout.horizontalInset)
        .padding(.bottom, layout.subtitleBaseBottom)
        .offset(y: -lift)
        .animation(reduceMotion ? nil : PlayerStyle.ease(0.2), value: lift)
        .allowsHitTesting(false)
    }

    // MARK: Top bar

    private func topBar(layout: PlayerLayoutMetrics, live: Bool) -> some View {
        let visible = model.controlsVisible
        return VStack {
            HStack(spacing: 0) {
                PlayerChromeButton(accessibilityLabel: "Close player", identifier: "player-close", size: layout.chromeButtonSize, visible: visible) {
                    onClose()
                } label: {
                    PlayerIconView(icon: .close, size: layout.chromeIconSize)
                }
                Spacer(minLength: 0)
                PlayerGlassGroup(spacing: 6) {
                    HStack(spacing: 0) {
                        if live, airPlay.available || airPlay.active {
                            PlayerAirPlayButton(routes: airPlay, size: layout.chromeButtonSize, iconSize: layout.chromeIconSize, visible: visible)
                        }
                        if live, pip.isPossible || pip.isActive {
                            PlayerChromeButton(
                                accessibilityLabel: pip.isActive ? "Exit Picture in Picture" : "Picture in Picture",
                                identifier: "player-pip", size: layout.chromeButtonSize, visible: visible, on: pip.isActive
                            ) {
                                pip.toggle()
                            } label: {
                                PlayerIconView(icon: .pip, size: layout.chromeIconSize, color: PlayerChromeButtonStyle.glyphColor(on: pip.isActive))
                            }
                        }
                    }
                }
            }
            .overlay {
                ZStack {
                    if let kind = adjustments.kind {
                        PlayerStatusPill { PlayerAdjustLevel(kind: kind, level: adjustments.level) }
                            .transition(.opacity)
                            .accessibilityHidden(true)
                    } else if live, model.reconnecting || model.engine?.isBuffering == true {
                        PlayerStatusPill {
                            ProgressView().controlSize(.small).tint(.white)
                            PlayerStatusText(text: model.reconnecting ? "Reconnecting…" : "Buffering…")
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("player-buffering")
                    }
                }
                .animation(.easeOut(duration: 0.15), value: adjustments.kind)
                .padding(.horizontal, 104)
                .allowsHitTesting(false)
            }
            .padding(.top, layout.topPadding)
            .padding(.horizontal, layout.horizontalInset - (48 - layout.chromeButtonSize) / 2)
            .accessibilityElement(children: .contain)
            Spacer(minLength: 0)
        }
    }

    // MARK: Transport

    private func transport(layout: PlayerLayoutMetrics, live: Bool) -> some View {
        let visible = live && model.controlsVisible && model.drawer == nil
        let seekIcon = (layout.seekButtonSize * 0.5).rounded()
        let playIcon = (layout.playButtonSize * 0.42).rounded()
        let step = Int(PlayerTimelineMath.seekStep)
        // the old channel stops as its buttons fade, and must not flip the icon on its way out.
        let showsPause = model.isPlaying || !live || model.isClosing
        // unmounted once hidden, as in the main player: its hidden glass leaves a faint pill on ipad.
        return PlayerGlassMount(visible: visible) { shown in
            PlayerGlassGroup(spacing: 24) {
                HStack(spacing: layout.transportGap) {
                    PlayerChromeButton(accessibilityLabel: "Back \(step) seconds", identifier: "player-back-10", size: layout.seekButtonSize,
                                       visible: shown, disabled: !model.canGoBack) {
                        model.seek(by: -PlayerTimelineMath.seekStep)
                    } label: {
                        PlayerIconView(icon: .seekBack, size: seekIcon)
                    }
                    PlayerChromeButton(accessibilityLabel: showsPause ? "Pause" : "Play", identifier: "player-play-pause",
                                       size: layout.playButtonSize, visible: shown, prominent: true, haptic: .impact) {
                        model.togglePlay()
                    } label: {
                        if showsPause {
                            PlayerIconView(icon: .pause, size: playIcon)
                        } else {
                            // the triangle's optical center sits right of its box.
                            PlayerIconView(icon: .play, size: playIcon).padding(.leading, 3)
                        }
                    }
                    PlayerChromeButton(accessibilityLabel: "Forward \(step) seconds", identifier: "player-forward-10", size: layout.seekButtonSize,
                                       visible: shown, disabled: !model.isBehind) {
                        model.seek(by: PlayerTimelineMath.seekStep)
                    } label: {
                        PlayerIconView(icon: .seekForward, size: seekIcon)
                    }
                }
            }
        }
    }

    // MARK: Bottom chrome

    private func bottomChrome(layout: PlayerLayoutMetrics, live: Bool, size: CGSize, tile: LivePlayerTile) -> some View {
        let visible = model.controlsVisible && !model.failed
        let slack = (48 - layout.chromeButtonSize) / 2
        // each part fades alone: glass inside a fading group turns flat.
        let fade = LiveChromeFade(visible: visible, reduceMotion: reduceMotion)
        let text = LiveIdentityMetrics(titleSize: layout.titleFontSize, dynamicTypeSize: dynamicTypeSize)
        return VStack(spacing: 0) {
            Spacer(minLength: 0)
            HStack(alignment: .bottom, spacing: 12) {
                HStack(spacing: Spacing.m) {
                    Group {
                        switch tile {
                        case .game(let matchup):
                            LiveGameArt(tile: matchup, size: text.art, cornerRadius: 10, hasEdge: false)
                        case .channel(let frame):
                            LiveLogoTileView(frame: frame, size: text.tile, cornerRadius: 10, hasEdge: false)
                        }
                    }
                    .modifier(fade)
                    VStack(alignment: .leading, spacing: LiveIdentityMetrics.gap) {
                        // the name over the program, as in the guide. it is there from the
                        // start and keeps its place, so a late program only fades in under it.
                        HStack(spacing: 0) {
                            if namesProgram {
                                Text(model.gameTitle == nil ? model.channel.name : model.channel.feedName)
                                    .playerFont(.channel)
                                    .accessibilityIdentifier("live-player-channel")
                            }
                            LiveStatusText(status: status(live: live), joins: namesProgram, reduceMotion: reduceMotion)
                        }
                        .foregroundStyle(PlayerStyle.metadataColor)
                        .lineLimit(1)
                        .modifier(fade)
                        title(layout: layout)
                            .modifier(fade)
                    }
                    // centered on the letters, from the top of the name's capitals to the last baseline: the line boxes have uneven air.
                    .alignmentGuide(VerticalAlignment.center) { ($0[.firstTextBaseline] - text.capHeight + $0[.lastTextBaseline]) / 2 }
                }
                .padding(.bottom, 6)
                .frame(maxWidth: .infinity, alignment: .leading)

                utilities(layout: layout, visible: visible, live: live)
                    .padding(.trailing, -slack)
                    .fixedSize()
            }
            .onGeometryChange(for: Double.self) { [height = size.height] in
                Double(height - $0.frame(in: .named(Self.stageSpace)).minY)
            } action: { chromeTop = $0 }
            progress(visible: visible, live: live)
                .frame(height: 44)
        }
        .padding(.horizontal, layout.horizontalInset)
        .padding(.bottom, layout.chromeBottomPadding)
        .accessibilityElement(children: .contain)
    }

    /// The title is a program, so the channel's name has the line over it.
    /// Nothing changes places later: a channel that no schedule knows has its name as the title.
    private var namesProgram: Bool { model.program != nil || model.channel.hasSchedule || model.gameTitle != nil }

    private func title(layout: PlayerLayoutMetrics) -> some View {
        let text = model.gameTitle ?? model.program?.name ?? (!namesProgram ? model.channel.name : model.knowsProgram ? "No schedule" : nil)
        // a space holds the line until the schedule answers.
        return Text(text ?? " ")
            .playerFont(.title(layout.titleFontSize))
            .foregroundStyle(.white.opacity(model.program == nil && namesProgram && model.gameTitle == nil ? 0.6 : 1))
            .lineLimit(layout.titleMaxLines)
            .contentTransition(.opacity)
            .animation(PlayerStyle.ease(0.24), value: text)
            // another channel's words change at once, like its name.
            .id(model.place.id)
            .accessibilityAddTraits(.isHeader)
            .accessibilityHidden(text == nil)
            .accessibilityIdentifier("player-title")
    }

    /// What the line of the channel's name says about the picture.
    private func status(live: Bool) -> LiveStatusText.Status? {
        if live { return model.videoFacts.map { .quality($0) } }
        return model.slow ? .connecting : nil
    }

    private func utilities(layout: PlayerLayoutMetrics, visible: Bool, live: Bool) -> some View {
        PlayerGlassGroup(spacing: 6) {
            HStack(spacing: 0) {
                if live, model.isBehind {
                    PlayerChromeButton(accessibilityLabel: "Go live", identifier: "live-player-go-live", size: layout.chromeButtonSize,
                                       visible: visible, pill: true, pillHeight: layout.chromeButtonSize) {
                        model.goLive()
                    } label: {
                        PlayerStatusText(text: "Go live")
                    }
                }
                // first in the row: it can come a moment later, and must not push next channel away from the finger.
                if model.versions.count > 1 {
                    PlayerChromeButton(accessibilityLabel: model.game == nil ? "Versions" : "Channels with this game", identifier: "live-player-versions", size: layout.chromeButtonSize, visible: visible) {
                        model.openDrawer(.versions)
                    } label: {
                        PlayerIconView(icon: .layers, size: layout.chromeIconSize)
                    }
                    .accessibilityValue("\(model.versions.count) \(model.game == nil ? "versions" : "channels"), \(model.drawer == .versions ? "Expanded" : "Collapsed")")
                }
                if model.lineup.channels.count > 1 {
                    PlayerChromeButton(accessibilityLabel: "Previous channel\(model.previousChannel.map { ": \($0.rowName)" } ?? "")",
                                       identifier: "live-player-previous", size: layout.chromeButtonSize, visible: visible,
                                       disabled: model.previousChannel == nil) {
                        if let channel = model.previousChannel { model.tune(to: channel) }
                    } label: {
                        // lucide draws skip-back as the mirror of skip-forward.
                        PlayerIconView(icon: .skipForward, size: layout.chromeIconSize).scaleEffect(x: -1)
                    }
                    PlayerChromeButton(accessibilityLabel: "Next channel\(model.nextChannel.map { ": \($0.rowName)" } ?? "")",
                                       identifier: "live-player-next", size: layout.chromeButtonSize, visible: visible,
                                       disabled: model.nextChannel == nil) {
                        if let channel = model.nextChannel { model.tune(to: channel) }
                    } label: {
                        PlayerIconView(icon: .skipForward, size: layout.chromeIconSize)
                    }
                    // the film player's chapters button: a list of places to jump to.
                    PlayerChromeButton(accessibilityLabel: "Channels", identifier: "live-player-channels", size: layout.chromeButtonSize, visible: visible) {
                        model.openDrawer(.channels)
                    } label: {
                        PlayerIconView(icon: .listVideo, size: layout.chromeIconSize)
                    }
                    .accessibilityValue(model.drawer == .channels ? "Expanded" : "Collapsed")
                }
                // both are here before the picture is, or they would push next channel away from the finger when it comes.
                let fit = model.engine?.videoFit ?? .fit
                PlayerChromeButton(accessibilityLabel: "Video framing: \(fit.label). Switch to \(fit.next.label)",
                                   identifier: "player-fit", size: layout.chromeButtonSize, visible: visible, disabled: !live) {
                    model.cycleVideoFit()
                } label: {
                    PlayerIconView(icon: fit.icon, size: layout.chromeIconSize)
                }
                let on = live && model.engine?.selectedSubtitleTrackID != nil
                PlayerChromeButton(accessibilityLabel: "Audio & subtitles", identifier: "player-tracks", size: layout.chromeButtonSize,
                                   visible: visible, on: on, disabled: !live) {
                    model.openDrawer(.tracks)
                } label: {
                    PlayerIconView(icon: .captions, size: layout.chromeIconSize + 1, color: PlayerChromeButtonStyle.glyphColor(on: on))
                }
                .accessibilityValue("\(on ? "Subtitles on" : "Subtitles off"), \(model.drawer == .tracks ? "Expanded" : "Collapsed")")
            }
        }
    }

    /// How far the program has run, between its start and end times. It is
    /// a gauge and not a slider: a viewer can go back only over what they
    /// have watched, which the program's length does not show.
    ///
    /// While the channel loads, the same bar is the loader.
    private func progress(visible: Bool, live: Bool) -> some View {
        let program = model.program
        // no guide data: the bar shows how far back the viewer can go.
        let rewind = live && program == nil ? model.rewind : nil
        let loading = !live && !model.failed
        return LiveBar(
            start: LiveTime.clock(program?.start ?? rewind?.start ?? model.now),
            end: program.map { LiveTime.clock($0.end) } ?? "Live",
            showsStart: program != nil || rewind != nil,
            showsEnd: program != nil || live,
            progress: program?.progress(at: model.playheadTime) ?? rewind?.progress ?? 1,
            loaded: program?.progress(at: model.now) ?? 1,
            loading: loading,
            reduceMotion: reduceMotion
        )
        .frame(maxHeight: .infinity)
        .opacity(visible ? 1 : 0)
        .animation(reduceMotion ? nil : PlayerStyle.ease(visible ? 0.18 : 0.12), value: visible)
        .allowsHitTesting(false)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(loading ? "Loading \(model.channel.name)" : program == nil ? (model.isBehind ? "Behind live" : "Live") : "Program progress")
        .accessibilityValue(loading ? "" : program.map { "\(Int(($0.progress(at: model.playheadTime) * 100).rounded())) percent, ends at \(LiveTime.clock($0.end))" }
            ?? rewind.map { "You can go back to \(LiveTime.clock($0.start))" } ?? "")
        .accessibilityAddTraits(loading ? .updatesFrequently : [])
        .accessibilityIdentifier(loading ? "player-loading" : "live-player-progress")
        .accessibilityHidden(!visible)
    }

    // MARK: Error

    private func errorOverlay(layout: PlayerLayoutMetrics) -> some View {
        ZStack {
            Color.black.opacity(0.92)
            VStack(spacing: 10) {
                Text("\(model.channel.name) is not available")
                    .playerFont(.errorTitle)
                    .foregroundStyle(.white)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("player-error")
                Text("The channel may be off the air. Try again, or choose another channel.")
                    .playerFont(.errorDetail)
                    .foregroundStyle(.white.opacity(0.68))
                    .frame(maxWidth: 320)
                    .padding(.bottom, 8)
                HStack(spacing: 8) {
                    PlayerChromeButton(accessibilityLabel: "Try again", identifier: "player-retry", prominent: true, pill: true, haptic: .impact) {
                        model.retry()
                    } label: {
                        Text("Try again").playerFont(.retry).foregroundStyle(.white)
                    }
                    if let next = model.nextChannel {
                        PlayerChromeButton(accessibilityLabel: "Next channel: \(next.rowName)", identifier: "live-player-error-next", pill: true) {
                            model.tune(to: next)
                        } label: {
                            Text("Next channel").playerFont(.retry).foregroundStyle(.white)
                        }
                    }
                }
            }
            .multilineTextAlignment(.center)
            .padding(.horizontal, layout.horizontalInset)
        }
        .onAppear {
            PlayerHaptics.play(.failure)
            AccessibilityNotification.Announcement("\(model.channel.name) is not available").post()
        }
    }
}

/// Every version of the channel, each with its picture and its provider. For a
/// game, every channel that has it.
private struct LiveVersionList: View {
    let model: LivePlayerModel

    /// The provider of each version, as far as the server has said.
    @State private var sources: [String: String] = [:]

    var body: some View {
        let shared = Set(Dictionary(grouping: model.game?.channels ?? [], by: \.name).filter { $0.value.count > 1 }.keys)
        // lazy: a final can be on many channels, and each row loads a logo.
        LazyVStack(spacing: 2) {
            ForEach(Array(model.versions.enumerated()), id: \.element.id) { index, version in
                let channel = model.channel(of: version)
                DrawerRow(
                    // the provider's own name for it, so two versions from one provider differ.
                    label: model.game == nil ? version.serverName : shared.contains(channel.name) ? channel.nameWithCountry : channel.feedName,
                    labelLines: 1,
                    detail: detail(version),
                    detailShimmers: model.live?.measuringIDs.contains(version.id) == true,
                    leading: .channel(channel),
                    selected: version.id == model.versionID,
                    identifier: "live-player-version-\(index)",
                    selectedIdentifier: "live-player-version-active"
                ) { model.selectVersion(version) }
            }
        }
        .task(id: model.versions.map(\.id)) {
            guard let live = model.live else { return }
            // a server in trouble gets two more looks while the list is open.
            for wait in [0, 3, 10] {
                guard (try? await Task.sleep(for: .seconds(wait))) != nil else { return }
                let missing = model.versions.filter { sources[$0.id] == nil }
                let complete = await live.loadProviders(for: missing) { id, name in
                    sources[id] = name
                }
                if complete { return }
            }
        }
    }

    /// The picture, then the provider. The space keeps the row's height
    /// while there is nothing to say.
    private func detail(_ version: LiveChannel) -> String {
        let live = model.live
        let state: String? = if live?.measuringIDs.contains(version.id) == true {
            "Checking…"
        } else if live?.didNotOpen(version.id) == true {
            "Didn't open"
        } else {
            live?.picture(of: version.id)?.label ?? version.quality.label
        }
        let facts = [state, sources[version.id]].compactMap { $0 }
        return facts.isEmpty ? " " : facts.joined(separator: " · ")
    }
}

/// The channels of the list the player opened from, each with what is on it
/// now. It opens at the channel on screen.
private struct LiveChannelList: View {
    let model: LivePlayerModel

    @State private var now = Date.now

    var body: some View {
        ScrollViewReader { proxy in
            // lazy: a list can have hundreds of channels, and each row loads a logo.
            LazyVStack(spacing: 2) {
                ForEach(Array(model.lineup.channels.enumerated()), id: \.element.id) { index, channel in
                    let program = model.lineup.program(on: channel.id, at: now)
                    DrawerRow(
                        label: channel.rowName,
                        // one line, so every row is as high as the next and the list opens at the right place.
                        labelLines: 1,
                        detail: channel.gamePlace ?? program?.name,
                        progress: program?.progress(at: now),
                        spokenDetail: program.map { "\(channel.gamePlace ?? $0.name), ends at \(LiveTime.clock($0.end))" },
                        leading: .channel(channel),
                        selected: channel.id == model.place.id,
                        identifier: "live-player-channel-\(index)",
                        selectedIdentifier: "live-player-channel-active"
                    ) { model.selectChannel(channel) }
                }
            }
            .onAppear { proxy.scrollTo(model.place.id, anchor: .center) }
        }
        .task {
            // the programs change while the list is open.
            while !Task.isCancelled {
                now = .now
                await model.lineup.refresh(around: model.place.id, now: now)
                let toMinute = 60 - Date.now.timeIntervalSince1970.truncatingRemainder(dividingBy: 60)
                try? await Task.sleep(for: .seconds(toMinute))
            }
        }
    }
}

private struct LiveChromeFade: ViewModifier {
    let visible: Bool
    let reduceMotion: Bool

    func body(content: Content) -> some View {
        content
            .opacity(visible ? 1 : 0)
            .animation(reduceMotion ? nil : PlayerStyle.ease(visible ? 0.18 : 0.12), value: visible)
            .accessibilityHidden(!visible)
    }
}

/// The size of the logo tile, from the text beside it: as tall as a title of
/// one line and the line over it.
private struct LiveIdentityMetrics {
    static let gap: CGFloat = 3

    let tile: CGSize
    /// The same for a game. Two crests need more width than one logo.
    let art: CGSize
    /// The height of the capitals on the first line.
    let capHeight: CGFloat

    init(titleSize: CGFloat, dynamicTypeSize: DynamicTypeSize) {
        func font(_ style: PlayerFont) -> UIFont {
            let size = style.scaledSize(dynamicTypeSize)
            return UIFont(name: style.face.rawValue, size: size) ?? .systemFont(ofSize: size)
        }
        let title = font(.title(titleSize)), name = font(.channel)
        capHeight = name.capHeight
        // at the largest text sizes the title needs the width more than the logo does.
        let height = min(64, (title.lineHeight + Self.gap + name.lineHeight).rounded())
        tile = CGSize(width: height * 1.5, height: height)
        art = CGSize(width: (height * 16 / 9).rounded(), height: height)
    }
}

/// The end of the line over the title: the picture's size and frame rate,
/// or that a slow channel is still coming. Until there is one, a space holds
/// the line's height, so the tile does not move.
private struct LiveStatusText: View {
    enum Status {
        case quality(PlayerVideoFacts)
        case connecting

        var text: String {
            switch self {
            case .quality(let facts): facts.label
            case .connecting: "Still connecting…"
            }
        }

        var spoken: String {
            switch self {
            case .quality(let facts): "Picture quality: \(facts.label.replacing(" ·", with: ","))"
            case .connecting: "Still connecting"
            }
        }
    }

    let status: Status?
    /// The channel's name comes before it on the line.
    let joins: Bool
    let reduceMotion: Bool

    var body: some View {
        HStack(spacing: 0) {
            if joins, status != nil { Text(" · ").playerFont(.metadata) }
            if case .connecting = status {
                // the glint says that it is still trying. the words alone looked stuck.
                ShimmerText(text: status?.text ?? "", playerFont: .metadata, color: .white.opacity(0.58), highlight: .white)
            } else {
                Text(status?.text ?? " ").playerFont(.metadata)
            }
        }
        // a long channel name gets shorter, this never does.
        .fixedSize()
        .opacity(status == nil ? 0 : 1)
        // leaves at once: the old channel's words would fade out under the new channel's name.
        .animation(reduceMotion || status == nil ? nil : PlayerStyle.ease(0.18), value: status == nil)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(status?.spoken ?? "")
        .accessibilityIdentifier("live-player-quality")
        .accessibilityHidden(status == nil)
    }
}

/// What the video surface shows until the next picture: the last one, so a
/// channel change does not flash black. It melts toward the new channel's
/// name, as artwork does on a title page. Black when there is none, or when
/// the wait gets long enough for an old picture to mislead.
private struct LiveHeldPicture: View {
    let still: PlayerStill?
    let fit: PlayerVideoFit
    /// The surface itself has no picture.
    let covers: Bool
    let faded: Bool
    let dimmed: Bool

    @State private var melted: (id: PlayerStill.ID, planes: [UIImage])?

    /// Softer from the middle down, as the art of a title page is behind its words.
    private static let layers = [BlurLayer(radius: 8, start: 0.34, end: 0.60), BlurLayer(radius: 24, start: 0.50, end: 0.76),
                                 BlurLayer(radius: 48, start: 0.66, end: 0.94)]
    /// The blur is a share of the picture, so one size does for every screen.
    private static let width: CGFloat = 800

    var body: some View {
        ZStack {
            ZStack {
                Color.black
                if let still {
                    ZStack {
                        picture(Image(decorative: still.image, scale: 1), still.aspect)
                        if let melted, melted.id == still.id {
                            ForEach(Array(zip(Self.layers, melted.planes)), id: \.0) { layer, plane in
                                Color.clear
                                    .overlay { picture(Image(uiImage: plane), still.aspect) }
                                    .mask {
                                        LinearGradient(stops: [.init(color: .clear, location: layer.start), .init(color: .black, location: layer.end)],
                                                       startPoint: .top, endPoint: .bottom)
                                    }
                            }
                            .transition(.opacity)
                        }
                    }
                    .opacity(faded ? 0 : 1)
                    .animation(.easeOut(duration: 0.6), value: faded)
                }
            }
            .opacity(covers ? 1 : 0)
            // it takes over from the paused picture between two frames, and gives way to the new one slowly.
            .animation(covers ? nil : PlayerStyle.ease(0.24), value: covers)
            Color.black
                .opacity(dimmed ? 0.4 : 0)
                .animation(PlayerStyle.ease(0.24), value: dimmed)
        }
        .clipped()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .task(id: still?.id) {
            guard let still else { return melted = nil }
            let source = LoadedImage(image: UIImage(cgImage: still.image), fromCache: true)
            var planes: [UIImage] = []
            for layer in Self.layers {
                guard let plane = await ImagePipeline.blur(source, sigma: layer.sigma, displayWidth: Self.width), !Task.isCancelled else { return }
                planes.append(plane)
            }
            withAnimation(PlayerStyle.ease(0.24)) { melted = (still.id, planes) }
        }
    }

    /// Where the video was, so the copy does not shift.
    @ViewBuilder private func picture(_ image: Image, _ aspect: CGFloat) -> some View {
        let image = image.resizable()
        switch fit {
        case .fit: image.aspectRatio(aspect, contentMode: .fit)
        case .fill: Color.clear.overlay { image.aspectRatio(aspect, contentMode: .fill) }
        case .stretch: image
        }
    }
}

// parity: browse.live-tv, search.live-games
/// The tile's colors rise from the bottom. A dim version of the same
/// colors fills in when there is no last picture.
private struct LiveLight: View {
    let tile: LivePlayerTile
    /// Keep only the dim background while the phone turns.
    let flat: Bool
    /// There is no last picture behind it.
    let alone: Bool

    /// A color that covers more than the screen: while a phone turns, a view
    /// has its new shape already, and the page would show beside it.
    static func beyond(_ color: Color) -> some View { color.padding(-1000) }

    private static let locations: [CGFloat] = [0.20, 0.43, 0.57, 0.80]

    private var colors: [Color] {
        switch tile {
        case .game(let matchup): return matchup.playerTints.map { Color($0) }
        case .channel(let frame):
            let color = frame.result?.logo?.dark?.color ?? Color(white: 0.15)
            return Array(repeating: color, count: Self.locations.count)
        }
    }

    private func gradient(_ colors: [Color]) -> LinearGradient {
        let stops = zip(colors, Self.locations).map { Gradient.Stop(color: $0, location: $1) }
        return LinearGradient(stops: stops, startPoint: .topLeading, endPoint: .bottomTrailing)
    }

    var body: some View {
        let colors = colors
        let dim = colors.map { $0.mix(with: .black, by: 0.6, in: .device) }
        ZStack {
            gradient(dim)
                .background { if flat, let edge = dim.first { Self.beyond(edge) } }
                .opacity(flat || alone ? 1 : 0)
            gradient(colors)
                .mask {
                    LinearGradient(stops: [
                        .init(color: .clear, location: 0.36), .init(color: .black.opacity(0.4), location: 0.62),
                        .init(color: .black.opacity(0.8), location: 0.82), .init(color: .black.opacity(0.9), location: 1),
                    ], startPoint: .top, endPoint: .bottom)
                }
                .opacity(flat ? 0 : 1)
        }
        // The first team is on the left in every language, as on the tile.
        .environment(\.layoutDirection, .leftToRight)
        // only a last picture that goes away gives its place slowly. one that comes is there at once.
        .animation(alone ? .easeOut(duration: 0.4) : nil, value: alone)
        .animation(.easeOut(duration: 0.4), value: flat)
        .animation(.easeOut(duration: 0.24), value: colors)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// The film player's bar at rest, without its touch. While a channel loads,
/// a light runs along the empty track, and then the bar fills to the time.
private struct LiveBar: View {
    let start: String
    let end: String
    let showsStart: Bool
    let showsEnd: Bool
    let progress: Double
    /// What the viewer can jump ahead over.
    let loaded: Double
    let loading: Bool
    let reduceMotion: Bool

    var body: some View {
        HStack(spacing: PlayerTimelineMath.timeGap) {
            // both times keep their place while hidden, or the track would change its width.
            Text(start).opacity(showsStart ? 1 : 0).animation(PlayerStyle.ease(0.18), value: showsStart)
            GeometryReader { proxy in
                Capsule()
                    .fill(PlayerStyle.trackColor)
                    .overlay(alignment: .leading) {
                        Rectangle()
                            .fill(PlayerStyle.trackLoadedColor)
                            .frame(width: proxy.size.width * loaded)
                            .opacity(loading ? 0 : 1)
                            .animation(loading ? nil : PlayerStyle.ease(0.18), value: loading)
                    }
                    .overlay(alignment: .leading) {
                        Rectangle()
                            .fill(.white)
                            .frame(width: proxy.size.width * (loading && !reduceMotion ? 0 : progress))
                            .opacity(loading ? 0 : 1)
                            // the old channel's time goes at once, the new one's grows from the start.
                            .animation(loading ? nil : PlayerStyle.ease(reduceMotion ? 0.18 : 0.4), value: loading)
                    }
                    .overlay { LiveBarSweep(active: loading, reduceMotion: reduceMotion) }
                    .clipShape(Capsule())
            }
            .frame(height: PlayerTimelineView.restTrack)
            Text(end).opacity(showsEnd ? 1 : 0).animation(PlayerStyle.ease(0.18), value: showsEnd)
        }
        .playerFont(.time)
        .foregroundStyle(PlayerStyle.timeColor)
        .fixedSize(horizontal: false, vertical: true)
    }
}

/// One light that runs from start to end, as in the film loader, but calmer
/// on this longer track. With Reduce Motion the track pulses instead, and
/// stays dim: a bright full bar means live.
private struct LiveBarSweep: View {
    let active: Bool
    let reduceMotion: Bool

    @State private var shown = false

    private static let period = 1.8
    private static let pulse = 2.4
    private static let head = UnitCurve.bezier(startControlPoint: UnitPoint(x: 0.38, y: 0.1), endControlPoint: UnitPoint(x: 0.38, y: 1))
    private static let tail = UnitCurve.bezier(startControlPoint: UnitPoint(x: 0.62, y: 0), endControlPoint: UnitPoint(x: 0.62, y: 0.9))

    var body: some View {
        TimelineView(.animation(paused: !active)) { context in
            // the wall clock, so quick channel changes do not start it over.
            let time = context.date.timeIntervalSinceReferenceDate
            GeometryReader { proxy in
                if reduceMotion {
                    let wave = (1 - cos(time.truncatingRemainder(dividingBy: Self.pulse) / Self.pulse * 2 * .pi)) / 2
                    Color.white.opacity(0.2 * wave)
                } else {
                    let phase = time.truncatingRemainder(dividingBy: Self.period) / Self.period
                    let front = Self.head.value(at: phase) * proxy.size.width
                    let back = Self.tail.value(at: phase) * proxy.size.width
                    Capsule()
                        .fill(.white.opacity(0.9))
                        .frame(width: max(0, front - back))
                        .offset(x: back)
                }
            }
        }
        .opacity(shown ? 1 : 0)
        .task(id: active) {
            // most channels change faster than this, and need no loader.
            if active { guard (try? await Task.sleep(for: .milliseconds(400))) != nil else { return } }
            withAnimation(.easeOut(duration: active ? 0.3 : 0.16)) { shown = active }
        }
    }
}
#endif
