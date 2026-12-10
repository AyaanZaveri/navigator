import NavigatorKit
import NavigatorPlayer
import SwiftUI

/// The full-screen player. Presented from `RootView` for any
/// `PlaybackRequest`; it fades in and out over the app, as the mobile player
/// does.
struct PlayerScreen: View {
    let request: PlaybackRequest

    @Environment(AppModel.self) private var appModel
    @Environment(\.dismiss) private var dismiss
    @State private var model: PlayerModel?
    @State private var shown = false

    var body: some View {
        ZStack {
            Color.black
            if let model {
                PlayerContent(model: model, onClose: close)
            }
        }
        .ignoresSafeArea()
        .opacity(shown ? 1 : 0)
        .presentationBackground(.clear)
        #if os(iOS)
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        #endif
        .onAppear {
            PlayerOrientation.enterPlayer()
            guard model == nil else { return }
            let model = PlayerModel(request: request, appModel: appModel)
            self.model = model
            // Start the engine once the fade has finished. Its first
            // creation and the video surface do main-thread work that
            // dropped frames from the fade on iPad. The loading screen covers
            // the wait, and the request takes longer than the fade anyway.
            withAnimation(.easeOut(duration: 0.25)) {
                shown = true
            } completion: {
                model.start()
            }
        }
        .onDisappear {
            model?.close()
            PlayerOrientation.leavePlayer()
        }
        // Keep the children's own identifiers (player-video, player-close).
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("player")
    }

    private func close() {
        model?.close()
        withAnimation(.easeIn(duration: 0.2)) {
            shown = false
        } completion: {
            var transaction = Transaction()
            transaction.disablesAnimations = true
            withTransaction(transaction) { dismiss() }
        }
    }
}

private struct PlayerContent: View {
    let model: PlayerModel
    let onClose: () -> Void

    @State private var pip = PlayerPictureInPicture()
    @State private var sensorHousing: SensorHousingSide?
    /// Distances from the window bottom to the top of the visible title text
    /// and of the utility glass circles. Subtitles lift just above them.
    @State private var identityTop: Double?
    @State private var utilityCircleTop: Double?
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        GeometryReader { proxy in
            let layout = metrics(proxy)
            ZStack {
                stage(layout: layout, size: proxy.size)
            }
            .frame(width: proxy.size.width, height: proxy.size.height)
            .coordinateSpace(.named(Self.stageSpace))
        }
        .ignoresSafeArea()
        // Lets a faded control wake the chrome instead of acting, for the
        // Siri Remote, where a press lands on whichever control holds focus.
        .environment(model)
        #if os(iOS)
        .background {
            if UIDevice.current.userInterfaceIdiom == .phone {
                InterfaceOrientationReader { orientation in
                    switch orientation {
                    case .landscapeRight: sensorHousing = .leading
                    case .landscapeLeft: sensorHousing = .trailing
                    default: sensorHousing = nil
                    }
                }
            }
        }
        #endif
        #if os(tvOS)
        .onPlayPauseCommand { model.togglePlay() }
        .onExitCommand {
            if model.drawer != nil { model.closeDrawer() } else { onClose() }
        }
        .onMoveCommand { _ in model.showChrome() }
        #endif
        .onChange(of: model.engine?.pictureInPictureSourceID) {
            if let engine = model.engine { pip.sync(engine: engine) }
        }
        .onChange(of: model.firstFrame) {
            if let engine = model.engine { pip.sync(engine: engine) }
        }
        .onDisappear { pip.stop() }
    }

    nonisolated private static let stageSpace = "player-stage"

    private func metrics(_ proxy: GeometryProxy) -> PlayerLayoutMetrics {
        let insets = proxy.safeAreaInsets
        #if os(iOS)
        let fontScale = UIFontMetrics.default.scaledValue(for: 1, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(dynamicTypeSize)))
        let iPhone = UIDevice.current.userInterfaceIdiom == .phone
        #else
        let fontScale = 1.0
        let iPhone = false
        #endif
        return PlayerLayoutMetrics(
            width: proxy.size.width,
            height: proxy.size.height,
            insets: PlayerInsets(top: insets.top, leading: insets.leading, bottom: insets.bottom, trailing: insets.trailing),
            fontScale: fontScale,
            iPhone: iPhone,
            sensorHousing: sensorHousing
        )
    }

    @ViewBuilder private func stage(layout: PlayerLayoutMetrics, size: CGSize) -> some View {
        let engine = model.engine
        let live = model.firstFrame && !model.failed

        if let engine {
            PlayerVideoSurface(engine: engine)
                .accessibilityElement()
                .accessibilityLabel("Video")
                .accessibilityIdentifier("player-video")
            if live, !engine.subtitleBitmaps.isEmpty {
                PlayerSubtitleBitmaps(engine: engine)
            }
        } else {
            Color.black
                .accessibilityElement()
                .accessibilityIdentifier("player-video")
        }

        #if os(iOS)
        if live {
            PlayerGesturePlane(
                onTap: { model.surfaceTap() },
                onDoubleTap: { x in model.surfaceDoubleTap(x: x, width: size.width) },
                onHoldBegan: { model.beginSpeedBoost() },
                onHoldEnded: { model.endSpeedBoost() }
            )
            .accessibilityHidden(true)
        }
        #endif

        if live {
            LinearGradient(stops: PlayerStyle.scrimStops, startPoint: .top, endPoint: .bottom)
                .opacity(model.controlsVisible ? 1 : 0)
                .animation(reduceMotion ? nil : PlayerStyle.ease(model.controlsVisible ? 0.2 : 0.16), value: model.controlsVisible)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }

        if live, let text = engine?.subtitleText, !text.isEmpty {
            subtitles(text, layout: layout, size: size)
        }

        if live {
            transport(layout: layout)
        }

        if live, let feedback = model.seekFeedback {
            seekFeedback(feedback, size: size)
        }

        if model.failed {
            errorOverlay(layout: layout)
        }

        PlayerLoadingView(metadata: model.metadata, active: !model.firstFrame && !model.failed)
            .opacity(!model.firstFrame && !model.failed ? 1 : 0)
            // Never takes touches, so a tap during its fade reaches the picture.
            .allowsHitTesting(false)
            .accessibilityHidden(model.firstFrame || model.failed)
            .animation(reduceMotion ? nil : PlayerStyle.ease(model.firstFrame ? 0.18 : 0.24), value: model.firstFrame)

        topBar(layout: layout)

        if live, let engine {
            bottomChrome(engine: engine, layout: layout, size: size)
        }

        if live, let engine, let panel = model.drawer {
            PlayerDrawer(model: model, engine: engine, panel: panel, layout: layout)
                .id(panel)
                .zIndex(40)
        }

        markers
    }

    // MARK: Subtitles

    private func subtitles(_ text: String, layout: PlayerLayoutMetrics, size: CGSize) -> some View {
        let raised = PlayerSubtitleStyle.raisedBottom(
            visibleChromeTops: [identityTop, utilityCircleTop].compactMap { $0 },
            estimate: layout.subtitleRaisedBottom
        )
        let lift = max(0, raised - layout.subtitleBaseBottom)
        return VStack {
            Spacer(minLength: 0)
            PlayerSubtitleText(text: text, fontSize: layout.subtitleFontSize)
                .frame(maxWidth: size.width * PlayerSubtitleStyle.maxWidthFraction)
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, layout.horizontalInset)
        .padding(.bottom, layout.subtitleBaseBottom)
        .offset(y: model.controlsVisible ? -lift : 0)
        .animation(reduceMotion ? nil : PlayerStyle.ease(0.2), value: model.controlsVisible)
        .allowsHitTesting(false)
    }

    // MARK: Center transport

    private func transport(layout: PlayerLayoutMetrics) -> some View {
        let visible = model.centerVisible
        let canSeek = model.engine?.canSeek ?? false
        let seekIcon = (layout.seekButtonSize * 0.5).rounded()
        let playIcon = (layout.playButtonSize * 0.42).rounded()
        let step = Int(PlayerTimelineMath.seekStep)
        return PlayerGlassGroup(spacing: 24) {
            HStack(spacing: layout.transportGap) {
                PlayerChromeButton(accessibilityLabel: "Back \(step) seconds", identifier: "player-back-10", size: layout.seekButtonSize, visible: visible, disabled: !canSeek) {
                    model.seek(by: -PlayerTimelineMath.seekStep)
                } label: {
                    PlayerIconView(icon: .seekBack, size: seekIcon)
                }

                PlayerChromeButton(
                    accessibilityLabel: model.isPlaying ? "Pause" : model.ended ? "Replay" : "Play",
                    identifier: "player-play-pause",
                    size: layout.playButtonSize,
                    visible: visible,
                    prominent: true
                ) {
                    model.togglePlay()
                } label: {
                    if model.isPlaying {
                        PlayerIconView(icon: .pause, size: playIcon)
                    } else if model.ended {
                        PlayerIconView(icon: .replay, size: playIcon - 2)
                    } else {
                        // The triangle's optical center sits right of its box.
                        PlayerIconView(icon: .play, size: playIcon).padding(.leading, 3)
                    }
                }

                PlayerChromeButton(accessibilityLabel: "Forward \(step) seconds", identifier: "player-forward-10", size: layout.seekButtonSize, visible: visible, disabled: !canSeek) {
                    model.seek(by: PlayerTimelineMath.seekStep)
                } label: {
                    PlayerIconView(icon: .seekForward, size: seekIcon)
                }
            }
        }
    }

    private func seekFeedback(_ feedback: PlayerModel.SeekFeedback, size: CGSize) -> some View {
        PlayerStatusPill {
            PlayerIconView(icon: feedback.forward ? .chevronsRight : .chevronsLeft, size: 16)
            PlayerStatusText(text: feedback.forward ? "+\(feedback.amount)s" : "-\(feedback.amount)s")
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: feedback.forward ? .topTrailing : .topLeading)
        .padding(.top, size.height * 0.28)
        .padding(feedback.forward ? .trailing : .leading, size.width * 0.14)
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("player-seek-feedback")
    }

    // MARK: Error

    private func errorOverlay(layout: PlayerLayoutMetrics) -> some View {
        ZStack {
            Color.black.opacity(0.92)
            VStack(spacing: 10) {
                Text("Could not play this stream")
                    .playerFont(.errorTitle)
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("player-error")
                Text("Retry playback or go back to choose another stream.")
                    .playerFont(.errorDetail)
                    .foregroundStyle(.white.opacity(0.68))
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 320)
                    .padding(.bottom, 8)
                PlayerChromeButton(accessibilityLabel: "Retry playback", identifier: "player-retry", prominent: true, pill: true) {
                    model.retry()
                } label: {
                    HStack(spacing: 8) {
                        PlayerIconView(icon: .replay, size: 17)
                        Text("Retry").playerFont(.retry).foregroundStyle(.white)
                    }
                }
            }
            .padding(.horizontal, layout.horizontalInset)
        }
        .onAppear {
            AccessibilityNotification.Announcement("Could not play this stream").post()
        }
    }

    // MARK: Top bar

    private func topBar(layout: PlayerLayoutMetrics) -> some View {
        let live = model.firstFrame && !model.failed
        let buffering = live && (model.engine?.isBuffering ?? false)
        return VStack {
            HStack(spacing: 0) {
                PlayerChromeButton(accessibilityLabel: "Close player", identifier: "player-close", size: layout.chromeButtonSize, visible: model.controlsVisible) {
                    onClose()
                } label: {
                    PlayerIconView(icon: .close, size: layout.chromeIconSize)
                }

                ZStack {
                    if model.speedBoost {
                        PlayerStatusPill {
                            PlayerIconView(icon: .fastForward, size: 15)
                            PlayerStatusText(text: "2× speed")
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("player-speed-boost")
                    } else if buffering {
                        PlayerStatusPill {
                            ProgressView().controlSize(.small).tint(.white)
                            PlayerStatusText(text: "Buffering…")
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("player-buffering")
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 8)
                .allowsHitTesting(false)
                .accessibilityHidden(!model.speedBoost && !buffering)

                #if os(iOS)
                if live, pip.isPossible || pip.isActive {
                    PlayerChromeButton(
                        accessibilityLabel: pip.isActive ? "Exit Picture in Picture" : "Picture in Picture",
                        identifier: "player-pip",
                        size: layout.chromeButtonSize,
                        visible: model.secondaryVisible,
                        active: pip.isActive
                    ) {
                        pip.toggle()
                    } label: {
                        PlayerIconView(icon: .pip, size: layout.chromeIconSize)
                    }
                } else {
                    Color.clear.frame(width: 48, height: 48).accessibilityHidden(true)
                }
                #else
                Color.clear.frame(width: 48, height: 48).accessibilityHidden(true)
                #endif
            }
            .padding(.top, layout.topPadding)
            .padding(.horizontal, layout.horizontalInset - (48 - layout.chromeButtonSize) / 2)
            // Without a container, the spacer and placeholders around Close
            // join its accessibility frame, and VoiceOver and UI tests
            // activate it in the middle of the bar.
            .accessibilityElement(children: .contain)
            Spacer(minLength: 0)
        }
        .accessibilityHidden(model.drawer != nil)
        .zIndex(30)
    }

    // MARK: Bottom chrome

    private func bottomChrome(engine: any PlayerEngine, layout: PlayerLayoutMetrics, size: CGSize) -> some View {
        let secondary = model.secondaryVisible
        let controls = model.controlsVisible
        let slack = (max(48, layout.chromeButtonSize) - layout.chromeButtonSize) / 2
        let columns = PlayerClockFormat.columnWidths(duration: model.duration, fontScale: fontScale)

        return VStack(spacing: 0) {
            Spacer(minLength: 0)
            VStack(spacing: 0) {
                Group {
                    if layout.stackTitleAndTools {
                        VStack(alignment: .leading, spacing: 4) {
                            identity(layout: layout, stacked: true)
                                .onGeometryChange(for: Double?.self, of: { Self.distanceToStageBottom($0) }) { identityTop = $0 }
                            utilities(engine: engine, layout: layout)
                                .onGeometryChange(for: Double?.self, of: { [size = layout.chromeButtonSize] in Self.circleTop($0, circleSize: size) }) { utilityCircleTop = $0 }
                                .padding(.trailing, -slack)
                                .frame(maxWidth: .infinity, alignment: .trailing)
                        }
                    } else {
                        HStack(alignment: .bottom, spacing: 12) {
                            identity(layout: layout, stacked: false)
                                .onGeometryChange(for: Double?.self, of: { Self.distanceToStageBottom($0) }) { identityTop = $0 }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            utilities(engine: engine, layout: layout)
                                .onGeometryChange(for: Double?.self, of: { [size = layout.chromeButtonSize] in Self.circleTop($0, circleSize: size) }) { utilityCircleTop = $0 }
                                .padding(.trailing, -slack)
                                .fixedSize()
                        }
                    }
                }
                .padding(.bottom, -4)

                Group {
                    if layout.inlineSideTimes {
                        HStack(spacing: PlayerTimelineMath.timeGap) {
                            PlayerElapsedTime(model: model, duration: model.duration, width: columns.elapsed)
                            PlayerTimelineView(model: model, engine: engine, visible: controls, windowHeight: size.height)
                            PlayerTrailingTime(model: model, duration: model.duration, width: columns.trailing)
                        }
                        .environment(\.layoutDirection, .leftToRight)
                    } else {
                        VStack(spacing: 0) {
                            PlayerTimelineView(model: model, engine: engine, visible: controls, windowHeight: size.height)
                            HStack {
                                PlayerElapsedTime(model: model, duration: model.duration)
                                Spacer(minLength: 8)
                                PlayerTrailingTime(model: model, duration: model.duration)
                            }
                            .padding(.top, -6)
                        }
                    }
                }
                .opacity(controls ? 1 : 0)
                .animation(reduceMotion ? nil : PlayerStyle.ease(controls ? 0.2 : 0.16), value: controls)
                .allowsHitTesting(controls)
                .accessibilityHidden(!controls)
            }
            .padding(.horizontal, layout.horizontalInset)
            .padding(.bottom, layout.bottomPadding)
        }
        .allowsHitTesting(controls || secondary)
        .accessibilityHidden(model.drawer != nil)
        .zIndex(20)
    }

    /// Distance from this view's top edge to the bottom of the player stage.
    nonisolated private static func distanceToStageBottom(_ proxy: GeometryProxy) -> Double? {
        guard let stage = proxy.bounds(of: .named(Self.stageSpace)), proxy.size.height > 0 else { return nil }
        return stage.maxY
    }

    /// The utility circles are centered in taller touch targets. Measure to
    /// the top of the circle the viewer sees.
    nonisolated private static func circleTop(_ proxy: GeometryProxy, circleSize: Double) -> Double? {
        distanceToStageBottom(proxy).map { $0 - max(0, (proxy.size.height - circleSize) / 2) }
    }

    private var fontScale: Double {
        #if os(iOS)
        UIFontMetrics.default.scaledValue(for: 1, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(dynamicTypeSize)))
        #else
        1
        #endif
    }

    private func identity(layout: PlayerLayoutMetrics, stacked: Bool) -> some View {
        let visible = model.secondaryVisible
        return VStack(alignment: .leading, spacing: 3) {
            if let line = model.metadata.metadataLine {
                Text(line)
                    .playerFont(.metadata)
                    .foregroundStyle(PlayerStyle.metadataColor)
                    .lineLimit(2)
                    .accessibilityIdentifier("player-metadata")
            }
            Text(model.metadata.title)
                .playerFont(.title(layout.titleFontSize))
                .lineSpacing(max(0, layout.titleLineHeight - layout.titleFontSize * 1.2))
                .foregroundStyle(.white)
                .lineLimit(layout.titleMaxLines)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("player-title")
        }
        .padding(.bottom, stacked ? 0 : 6)
        .opacity(visible ? 1 : 0)
        .animation(reduceMotion ? nil : PlayerStyle.ease(visible ? 0.18 : 0.12), value: visible)
        .accessibilityElement(children: .contain)
        .accessibilityHidden(!visible)
    }

    private func utilities(engine: any PlayerEngine, layout: PlayerLayoutMetrics) -> some View {
        let visible = model.secondaryVisible
        let fit = engine.videoFit
        return PlayerGlassGroup(spacing: 6) {
            HStack(spacing: 0) {
                if !model.chapters.isEmpty {
                    PlayerChromeButton(accessibilityLabel: "Chapters", identifier: "player-chapters", size: layout.chromeButtonSize, visible: visible, active: model.drawer == .chapters) {
                        model.toggleDrawer(.chapters)
                    } label: {
                        PlayerIconView(icon: .listVideo, size: layout.chromeIconSize)
                    }
                    .accessibilityValue(model.drawer == .chapters ? "Expanded" : "Collapsed")
                }

                PlayerChromeButton(
                    accessibilityLabel: "Video framing: \(fit.label). Switch to \(fit.next.label)",
                    identifier: "player-fit",
                    size: layout.chromeButtonSize,
                    visible: visible,
                    active: fit != .fit
                ) {
                    model.cycleVideoFit()
                } label: {
                    PlayerIconView(icon: fit.icon, size: layout.chromeIconSize)
                }

                if model.canChangeSpeed {
                    PlayerSpeedMenu(
                        rate: engine.rate,
                        speeds: engine.supportedSpeeds,
                        visible: visible,
                        size: layout.chromeButtonSize,
                        iconSize: layout.chromeIconSize,
                        onOpenChange: { model.setSpeedMenuOpen($0) }
                    ) { rate in
                        model.setSpeed(rate)
                    }
                    .equatable()
                }

                if model.hasTracks {
                    // White while subtitles are on: the glyph is the same in
                    // both states, so a faint tint over a bright picture
                    // could not show it.
                    let subtitlesOn = engine.selectedSubtitleTrackID != nil
                    PlayerChromeButton(
                        accessibilityLabel: "Audio & subtitles",
                        identifier: "player-tracks",
                        size: layout.chromeButtonSize,
                        visible: visible,
                        active: model.drawer == .tracks,
                        on: subtitlesOn
                    ) {
                        model.toggleDrawer(.tracks)
                    } label: {
                        PlayerIconView(icon: .captions, size: layout.chromeIconSize + 1, color: PlayerChromeButtonStyle.glyphColor(on: subtitlesOn))
                    }
                    .accessibilityValue("\(subtitlesOn ? "Subtitles on" : "Subtitles off"), \(model.drawer == .tracks ? "Expanded" : "Collapsed")")
                }
            }
        }
    }

    // MARK: Markers

    /// Invisible state markers for automated playback checks. Each exists
    /// only in its state. Hidden chrome stays in the tree UI tests read, so
    /// `player-chrome-visible` is how a test knows the chrome is up.
    /// VoiceOver skips the markers; UI tests and Maestro still find them.
    @ViewBuilder private var markers: some View {
        if model.firstFrame, !model.failed {
            Color.clear
                .frame(width: 4, height: 4)
                .accessibilityElement()
                .accessibilityLabel("First frame")
                .accessibilityIdentifier("player-first-frame")
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
        if model.firstFrame, !model.failed, model.controlsVisible {
            Color.clear
                .frame(width: 4, height: 4)
                .accessibilityElement()
                .accessibilityLabel("Controls shown")
                .accessibilityIdentifier("player-chrome-visible")
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
        if model.progressed {
            Color.clear
                .frame(width: 4, height: 4)
                .accessibilityElement()
                .accessibilityLabel("Playback progressed")
                .accessibilityIdentifier("player-progressed")
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }
}

private extension PlayerVideoFit {
    var icon: PlayerIcon {
        switch self {
        case .fit: .fitScan
        case .fill: .fitCrop
        case .stretch: .fitStretch
        }
    }
}

#if os(iOS)
/// The video's gesture plane: tap toggles the chrome, a double tap on the
/// left or right third seeks 10 seconds (the middle plays or pauses), and a
/// hold plays at 2× until release. The second tap must land within 220 ms,
/// as in the mobile app. SwiftUI gestures, so the chrome above it takes its
/// own touches first.
private struct PlayerGesturePlane: View {
    let onTap: () -> Void
    let onDoubleTap: (Double) -> Void
    let onHoldBegan: () -> Void
    let onHoldEnded: () -> Void

    @GestureState private var holding = false
    @State private var pendingTap: Task<Void, Never>?
    @State private var lastTap: (time: TimeInterval, x: Double)?
    @State private var holdEndedAt: TimeInterval = 0

    var body: some View {
        Color.clear
            .contentShape(Rectangle())
            .gesture(SpatialTapGesture().onEnded { value in tap(x: value.location.x) })
            .simultaneousGesture(hold)
            .onChange(of: holding) { _, isHolding in
                if isHolding {
                    pendingTap?.cancel()
                    lastTap = nil
                    onHoldBegan()
                } else {
                    holdEndedAt = ProcessInfo.processInfo.systemUptime
                    onHoldEnded()
                }
            }
    }

    private var hold: some Gesture {
        LongPressGesture(minimumDuration: 0.38, maximumDistance: 28)
            .sequenced(before: DragGesture(minimumDistance: 0))
            .updating($holding) { value, state, _ in
                if case .second(true, _) = value { state = true }
            }
    }

    private func tap(x: Double) {
        let now = ProcessInfo.processInfo.systemUptime
        // The release that ends a hold is not a tap.
        guard now - holdEndedAt > 0.15 else { return }
        if let lastTap, now - lastTap.time <= 0.22 {
            self.lastTap = nil
            pendingTap?.cancel()
            onDoubleTap(x)
            return
        }
        lastTap = (now, x)
        pendingTap?.cancel()
        pendingTap = Task {
            try? await Task.sleep(for: .milliseconds(220))
            guard !Task.isCancelled else { return }
            lastTap = nil
            onTap()
        }
    }
}
#endif
