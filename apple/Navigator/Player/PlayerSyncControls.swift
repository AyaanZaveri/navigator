import NavigatorPlayer
import SwiftUI

/// The Timing section at the end of the Audio & subtitles drawer: subtitle
/// timing and audio delay, each with minus and plus in 0.1-second steps.
/// Ported from the web player's `subtitle-timing-popover.tsx`, which uses
/// the same range, steps and wording.
struct PlayerTimingSection: View {
    let model: PlayerModel
    let engine: any PlayerEngine

    @Environment(\.playerDrawerSizes) private var sizes

    var body: some View {
        let showsSubtitles = !engine.subtitleTracks.isEmpty
        // only aether can move audio; avplayer has no control for it
        let showsAudio = engine.supportsAudioDelay && !engine.audioTracks.isEmpty
        if showsSubtitles || showsAudio {
            VStack(alignment: .leading, spacing: 4) {
                header(resettable: engine.subtitleDelay != 0 || (showsAudio && engine.audioDelay != 0))
                VStack(spacing: 2) {
                    if showsSubtitles {
                        PlayerSyncRow(
                            kind: .subtitles,
                            seconds: engine.subtitleDelay,
                            unavailableReason: subtitleUnavailableReason
                        ) { model.setSubtitleDelay($0) }
                    }
                    if showsAudio {
                        PlayerSyncRow(kind: .audio, seconds: engine.audioDelay, unavailableReason: nil) { model.setAudioDelay($0) }
                    }
                }
            }
        }
    }

    private var subtitleUnavailableReason: String? {
        if engine.selectedSubtitleTrackID == nil { return "Subtitles are off" }
        if !engine.supportsSubtitleDelay { return "Not available for this track" }
        return nil
    }

    private func header(resettable: Bool) -> some View {
        HStack(alignment: .firstTextBaseline) {
            Text("Timing")
                .playerFont(.drawerSection(sizes.sectionFont))
                .foregroundStyle(.white.opacity(0.58))
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 8)
            Button {
                PlayerHaptics.selection()
                model.setSubtitleDelay(0)
                model.setAudioDelay(0)
            } label: {
                Text("Reset")
                    .playerFont(.drawerSection(sizes.sectionFont))
                    .foregroundStyle(.white.opacity(0.78))
                    // a 44-point target around the small label, without moving the header text
                    .frame(minWidth: 44, minHeight: 32)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(.vertical, -10)
            .opacity(resettable ? 1 : 0)
            .animation(PlayerStyle.ease(resettable ? 0.18 : 0.12), value: resettable)
            .disabled(!resettable)
            .accessibilityHidden(!resettable)
            .accessibilityLabel("Reset timing")
            .accessibilityIdentifier("player-timing-reset")
        }
        .padding(.leading, sizes.rowPadding)
        .padding(.trailing, 2)
    }
}

/// One timing row: the label and what the value means, then minus, the
/// value and plus. A held button repeats, and after 1.5 seconds moves in
/// whole seconds, so a large offset does not take hundreds of presses.
struct PlayerSyncRow: View {
    enum Kind {
        case subtitles, audio

        var label: String { self == .subtitles ? "Subtitles" : "Audio" }
        var identifier: String { self == .subtitles ? "player-subtitle-timing" : "player-audio-timing" }
        var verb: String { self == .subtitles ? "Show subtitles" : "Play audio" }
    }

    let kind: Kind
    let seconds: Double
    /// Why the row is dimmed, or nil when it works.
    let unavailableReason: String?
    let onChange: (Double) -> Void

    @Environment(\.playerDrawerSizes) private var sizes

    private var enabled: Bool { unavailableReason == nil }

    var body: some View {
        HStack(spacing: sizes.rowSpacing) {
            VStack(alignment: .leading, spacing: 2) {
                Text(kind.label)
                    .playerFont(.drawerRow(sizes.rowFont))
                    .foregroundStyle(.white.opacity(0.92))
                Text(unavailableReason ?? meaning)
                    .playerFont(.drawerDetail(sizes.detailFont))
                    .foregroundStyle(.white.opacity(0.58))
                    .lineLimit(1)
                    .contentTransition(.opacity)
                    .animation(PlayerStyle.ease(0.15), value: meaning)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)

            HStack(spacing: 4) {
                PlayerSyncStepButton(direction: -1, kind: kind, seconds: seconds, enabled: enabled, onChange: onChange)
                Text(PlayerSyncMath.label(seconds))
                    .playerFont(.drawerDetail(sizes.detailFont))
                    .foregroundStyle(seconds == 0 ? .white.opacity(0.58) : .white)
                    // wide enough for −30.0 s, so the buttons never move while the value changes
                    .frame(width: sizes.stepValueWidth)
                    .contentTransition(.numericText(value: seconds))
                    .animation(PlayerStyle.ease(0.12), value: seconds)
                    .accessibilityLabel(PlayerSyncMath.spokenValue(seconds, audio: kind == .audio))
                    .accessibilityIdentifier("\(kind.identifier)-value")
                PlayerSyncStepButton(direction: 1, kind: kind, seconds: seconds, enabled: enabled, onChange: onChange)
            }
            .opacity(enabled ? 1 : 0.45)
        }
        .padding(.leading, sizes.rowPadding)
        .padding(.trailing, 2)
        .padding(.vertical, 2)
        .frame(minHeight: sizes.rowHeight)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(kind.identifier)
    }

    private var meaning: String {
        let value = PlayerSyncMath.normalize(seconds)
        if value == 0 { return "Original timing" }
        switch kind {
        case .subtitles: return value > 0 ? "Appear later" : "Appear earlier"
        case .audio: return value > 0 ? "Plays later" : "Plays earlier"
        }
    }
}

/// Minus or plus. A tap moves 0.1 seconds on release, like any button. A
/// hold starts repeating after 0.4 seconds; its release then does nothing
/// more. A plain Button keeps the drawer's scroll working under the finger.
private struct PlayerSyncStepButton: View {
    let direction: Int
    let kind: PlayerSyncRow.Kind
    let seconds: Double
    let enabled: Bool
    let onChange: (Double) -> Void

    @State private var repeatTask: Task<Void, Never>?
    @State private var repeated = false
    /// The latest value while repeating; the parent's value lags a frame.
    @State private var running = 0.0
    @Environment(\.playerDrawerSizes) private var sizes

    private var canStep: Bool { enabled && PlayerSyncMath.canStep(seconds, direction: direction) }

    var body: some View {
        Button {
            if repeated {
                repeated = false
                return
            }
            guard canStep else { return }
            PlayerHaptics.selection()
            onChange(PlayerSyncMath.stepped(seconds, direction: direction))
        } label: {
            PlayerIconView(icon: direction < 0 ? .minus : .plus, size: sizes.stepIconSize, color: .white)
                .frame(width: sizes.stepCircleSize, height: sizes.stepCircleSize)
        }
        .buttonStyle(PlayerDrawerCircleStyle(onPressChange: pressChanged))
        // the target is larger than the circle that shows, and never under 44 points
        .frame(width: sizes.stepTargetSize, height: sizes.stepTargetSize)
        .contentShape(Rectangle())
        .disabled(!canStep)
        .accessibilityLabel("\(kind.verb) 0.1 seconds \(direction < 0 ? "earlier" : "later")")
        .accessibilityIdentifier("\(kind.identifier)-\(direction < 0 ? "earlier" : "later")")
        .onDisappear { stopRepeating() }
    }

    private func pressChanged(_ pressed: Bool) {
        guard pressed else {
            stopRepeating()
            return
        }
        guard canStep else { return }
        running = seconds
        repeatTask?.cancel()
        repeatTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(400))
            let started = ContinuousClock.now
            while !Task.isCancelled {
                let large = ContinuousClock.now - started > PlayerSyncMath.fastAfter
                guard PlayerSyncMath.canStep(running, direction: direction) else { break }
                let next = PlayerSyncMath.stepped(running, direction: direction, large: large)
                // ticks only on whole seconds, so a fast repeat does not buzz continuously
                if large || Int(next.rounded(.towardZero)) != Int(running.rounded(.towardZero)) {
                    PlayerHaptics.selection()
                }
                running = next
                repeated = true
                onChange(next)
                try? await Task.sleep(for: .milliseconds(large ? 250 : 80))
            }
        }
    }

    private func stopRepeating() {
        repeatTask?.cancel()
        repeatTask = nil
    }
}

/// A faint circle that brightens and shrinks a little while pressed, the
/// drawer's own press feedback (no glass on glass).
struct PlayerDrawerCircleStyle: ButtonStyle {
    var dimsWhenDisabled = true
    var onPressChange: (Bool) -> Void = { _ in }

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(Circle().fill(Color.white.opacity(configuration.isPressed ? 0.2 : 0.1)))
            .opacity(isEnabled || !dimsWhenDisabled ? 1 : 0.4)
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.94 : 1)
            .animation(PlayerStyle.ease(configuration.isPressed ? 0.1 : 0.15), value: configuration.isPressed)
            .onChange(of: configuration.isPressed) { _, pressed in onPressChange(pressed) }
            #if os(tvOS)
            .modifier(TVFocusLift())
            #endif
    }
}
