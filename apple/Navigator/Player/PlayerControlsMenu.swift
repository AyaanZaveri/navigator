import NavigatorKit
import NavigatorPlayer
import SwiftUI
#if os(iOS)
import UIKit
#endif

// parity: player.sleep-timer
/// Sleep timer presets offered in the player's More menu.
enum PlayerSleepTimerPreset: String, CaseIterable, Identifiable, Equatable {
    case off = "Off"
    case m15 = "15 min"
    case m30 = "30 min"
    case m45 = "45 min"
    case m60 = "60 min"
    case endOfTitle = "End of video"

    var id: String { rawValue }

    var seconds: Int? {
        switch self {
        case .off, .endOfTitle: nil
        case .m15: 15 * 60
        case .m30: 30 * 60
        case .m45: 45 * 60
        case .m60: 60 * 60
        }
    }
}

/// Shared glass surface modifier matching `PlayerChromeButtonStyle` for grouped
/// pills (`[PiP | AirPlay]`, bottom utility pill, volume pill, and stats HUD).
struct PlayerGlassSurface: ViewModifier {
    var visible = true
    var interactive = true
    var panel = false

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 26, *), !reduceTransparency {
            if panel {
                content.glassEffect(
                    visible ? .regular.tint(Color(red: 16 / 255, green: 16 / 255, blue: 20 / 255).opacity(0.45)) : .identity,
                    in: RoundedRectangle(cornerRadius: 16, style: .continuous)
                )
            } else {
                content
                    .glassEffect(visible ? (interactive ? .clear.interactive() : .clear) : .identity, in: Capsule())
                    .animation(reduceMotion ? nil : PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
            }
        } else {
            fallback(content)
        }
        #else
        fallback(content)
        #endif
    }

    @ViewBuilder
    private func fallback(_ content: Content) -> some View {
        if panel {
            content
                .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(PlayerStyle.statusFallbackFill))
                .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(.white.opacity(0.14), lineWidth: 1))
                .opacity(visible ? 1 : 0)
        } else {
            content
                .background(Capsule().fill(PlayerStyle.fallbackFill))
                .opacity(visible ? 1 : 0)
                .animation(reduceMotion ? nil : PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
        }
    }
}

#if os(iOS)
/// Holds a weak reference to an invisible UIKit menu host so a SwiftUI button
/// presents a native dark `UIMenu` popup above the control on tap.
@MainActor
final class PlayerMenuAnchor {
    weak var button: UIButton?

    func present() {
        button?.performPrimaryAction()
    }
}

/// Native iOS `UIMenu` popup button modeled on `PlayerSpeedMenu`:
/// - Renders the icon in SwiftUI for exact optical sizing inside grouped pills
/// - Anchors a dark `UIMenu` above the pill (`offset(y: -22)`)
/// - Guards menu rebuilds by `menuKey` so periodic playback ticks never flicker an open menu
/// - Clears open state on dismantle so auto-hide can never get stuck
struct PlayerNativeMenuTrigger<Key: Equatable, Label: View>: View {
    let menuID: String
    let menuKey: Key
    let accessibilityLabel: String
    var accessibilityValue: String?
    var identifier: String?
    let width: CGFloat
    let height: CGFloat
    let visible: Bool
    let onTap: () -> Void
    let onOpenChange: (String, Bool) -> Void
    let buildMenu: () -> UIMenu
    @ViewBuilder let label: () -> Label

    @State private var anchor = PlayerMenuAnchor()

    private static var menuGap: CGFloat { 22 }

    var body: some View {
        Button {
            guard visible else { return }
            PlayerHaptics.selection()
            onTap()
            anchor.present()
        } label: {
            label()
                .opacity(visible ? 1 : 0)
                .animation(PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
                .frame(width: width, height: height)
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        // Meet the 44pt minimum touch target height without growing the visual pill.
        .frame(width: width, height: max(44, height))
        .contentShape(Rectangle())
        .overlay(alignment: .top) {
            PlayerUIKitMenuHost(
                menuID: menuID,
                menuKey: menuKey,
                hostIdentifier: identifier.map { "\($0)-button" },
                anchor: anchor,
                onOpenChange: onOpenChange,
                buildMenu: buildMenu
            )
            .frame(height: 2)
            .offset(y: -Self.menuGap)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        }
        .allowsHitTesting(visible)
        .accessibilityLabel(accessibilityLabel)
        .accessibilityValue(accessibilityValue ?? "")
        .accessibilityHint("Opens a menu")
        .accessibilityHidden(!visible)
        .accessibilityIdentifier(identifier ?? "")
    }
}

private struct PlayerUIKitMenuHost<Key: Equatable>: UIViewRepresentable {
    let menuID: String
    let menuKey: Key
    let hostIdentifier: String?
    let anchor: PlayerMenuAnchor
    let onOpenChange: (String, Bool) -> Void
    let buildMenu: () -> UIMenu

    final class Coordinator {
        var lastKey: Key?
        var menuID: String = ""
        var onOpenChange: (String, Bool) -> Void = { _, _ in }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> MenuButton {
        let button = MenuButton(type: .system)
        button.backgroundColor = .clear
        button.showsMenuAsPrimaryAction = true
        button.preferredMenuElementOrder = .fixed
        button.overrideUserInterfaceStyle = .dark
        button.isAccessibilityElement = false
        button.accessibilityIdentifier = hostIdentifier
        anchor.button = button
        update(button, context: context)
        return button
    }

    func updateUIView(_ button: MenuButton, context: Context) {
        anchor.button = button
        update(button, context: context)
    }

    static func dismantleUIView(_ button: MenuButton, coordinator: Coordinator) {
        coordinator.onOpenChange(coordinator.menuID, false)
    }

    private func update(_ button: MenuButton, context: Context) {
        let id = menuID
        context.coordinator.menuID = id
        context.coordinator.onOpenChange = onOpenChange
        button.onOpenChange = { [onOpenChange] open in
            onOpenChange(id, open)
        }
        guard context.coordinator.lastKey != menuKey else { return }
        context.coordinator.lastKey = menuKey
        button.menu = buildMenu()
    }

    final class MenuButton: UIButton {
        var onOpenChange: (Bool) -> Void = { _ in }

        override func contextMenuInteraction(
            _ interaction: UIContextMenuInteraction,
            willDisplayMenuFor configuration: UIContextMenuConfiguration,
            animator: (any UIContextMenuInteractionAnimating)?
        ) {
            super.contextMenuInteraction(interaction, willDisplayMenuFor: configuration, animator: animator)
            onOpenChange(true)
        }

        override func contextMenuInteraction(
            _ interaction: UIContextMenuInteraction,
            willEndFor configuration: UIContextMenuConfiguration,
            animator: (any UIContextMenuInteractionAnimating)?
        ) {
            super.contextMenuInteraction(interaction, willEndFor: configuration, animator: animator)
            onOpenChange(false)
        }
    }
}

/// Knobless Apple TV–style horizontal volume bar in a Liquid Glass capsule
/// matching `chromeButtonSize` height (`40pt` on iPad, `36pt` on iPhone).
struct PlayerVolumeBar: View {
    let adjustments: PlayerAdjustments
    let height: CGFloat
    let iconSize: CGFloat
    let visible: Bool
    let onDragChange: (Bool) -> Void
    let onInteract: () -> Void

    @GestureState private var dragging = false
    @State private var trackWidth: CGFloat = 96
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let clamped = min(1, max(0, adjustments.outputVolume))
        let barHeight: CGFloat = dragging ? 9 : 6

        HStack(spacing: 10) {
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Color.white.opacity(0.26))
                    .overlay(alignment: .leading) {
                        Rectangle()
                            .fill(Color.white)
                            .frame(width: trackWidth)
                            .offset(x: (clamped - 1) * trackWidth)
                    }
                    .clipShape(Capsule())
                    .frame(height: barHeight)
                    .animation(reduceMotion ? nil : PlayerStyle.ease(dragging ? 0.11 : 0.15), value: dragging)
            }
            .frame(width: 96, height: max(44, height))
            .contentShape(Rectangle())
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { trackWidth = $0 }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .updating($dragging) { _, state, _ in
                        if visible { state = true }
                    }
                    .onChanged { value in
                        guard visible, trackWidth > 0 else { return }
                        adjustments.setVolume(min(1, max(0, value.location.x / trackWidth)))
                        onInteract()
                    }
                    .onEnded { _ in
                        onInteract()
                    }
            )

            Button {
                guard visible else { return }
                PlayerHaptics.selection()
                adjustments.toggleMute()
                onInteract()
            } label: {
                Image(systemName: volumeIcon(clamped))
                    .font(.system(size: iconSize - 3, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 24, height: max(44, height))
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(clamped <= 0.01 ? "Unmute" : "Mute")
        }
        .opacity(visible ? 1 : 0)
        .animation(reduceMotion ? nil : PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
        .padding(.leading, 14)
        .padding(.trailing, 10)
        .frame(height: height)
        .modifier(PlayerGlassSurface(visible: visible))
        .frame(minHeight: max(44, height))
        .allowsHitTesting(visible)
        .onChange(of: dragging) { _, isDragging in
            adjustments.isDraggingVolume = isDragging
            onDragChange(isDragging)
            if isDragging { PlayerHaptics.railPress() }
        }
        .onDisappear {
            adjustments.isDraggingVolume = false
            onDragChange(false)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Volume")
        .accessibilityValue("\(Int((clamped * 100).rounded())) percent")
        .accessibilityAdjustableAction { direction in
            let step = direction == .increment ? 0.1 : -0.1
            adjustments.setVolume(clamped + step)
            onInteract()
        }
        .accessibilityHidden(!visible)
        .accessibilityIdentifier("player-volume")
    }

    private func volumeIcon(_ volume: Double) -> String {
        if volume <= 0.01 { return "speaker.slash.fill" }
        if volume < 0.45 { return "speaker.wave.1.fill" }
        return "speaker.wave.2.fill"
    }
}
#endif

// parity: player.screen-lock
/// Full-stage touch interceptor and minimal unlock pill shown while player
/// controls are locked against accidental touches.
struct PlayerLockOverlay: View {
    let hintVisible: Bool
    let buttonHeight: CGFloat
    let bottomPadding: CGFloat
    let onSurfaceTap: () -> Void
    let onUnlock: () -> Void

    var body: some View {
        ZStack(alignment: .bottom) {
            // Cover the entire stage so skip pills, Up Next cards and gestures cannot fire while locked.
            // Keep it accessible when the unlock pill is hidden so VoiceOver / Switch Control can always recover.
            Color.clear
                .contentShape(Rectangle())
                .onTapGesture { onSurfaceTap() }
                .accessibilityElement()
                .accessibilityLabel("Show unlock control")
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { onSurfaceTap() }
                .accessibilityHidden(hintVisible)

            if hintVisible {
                PlayerChromeButton(
                    accessibilityLabel: "Unlock controls",
                    identifier: "player-unlock",
                    visible: true,
                    pill: true,
                    pillHeight: buttonHeight
                ) {
                    onUnlock()
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "lock.fill")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(.white)
                        Text("Controls locked · Tap to unlock")
                            .playerFont(.status)
                            .foregroundStyle(.white)
                    }
                }
                .padding(.bottom, bottomPadding)
                .transition(.opacity)
            }
        }
        .ignoresSafeArea()
    }
}

// parity: player.stats
/// Floating dark Liquid Glass Stats for nerds HUD (toggled from the More menu,
/// with freeze and copy actions and no close X clutter).
struct PlayerStatsOverlay: View {
    let model: PlayerModel
    let engine: any PlayerEngine
    let tablet: Bool

    @State private var copied = false

    var body: some View {
        let snapshot = model.currentStatsSnapshot(engine: engine)
        VStack(alignment: .leading, spacing: tablet ? 8 : 6) {
            HStack(alignment: .center, spacing: 6) {
                Text("Stats for nerds")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                    .fixedSize()

                Text(snapshot.playMethod.uppercased())
                    .font(.system(size: 9, weight: .bold))
                    .foregroundStyle(Color(red: 0.43, green: 0.91, blue: 0.72))
                    .lineLimit(1)
                    .fixedSize()
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(Color(red: 0.2, green: 0.83, blue: 0.6).opacity(0.2), in: Capsule())

                Spacer(minLength: 4)

                Button {
                    PlayerHaptics.selection()
                    model.toggleStatsFrozen(engine: engine)
                } label: {
                    Image(systemName: model.statsFrozen ? "play.fill" : "pause.fill")
                        .font(.system(size: 10, weight: .bold))
                        .foregroundStyle(.white.opacity(0.85))
                        .frame(width: 24, height: 24)
                        .background(.white.opacity(0.12), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(model.statsFrozen ? "Resume stats updates" : "Freeze stats")

                #if os(iOS)
                Button {
                    PlayerHaptics.selection()
                    UIPasteboard.general.string = snapshot.diagnosticText
                    copied = true
                    Task {
                        try? await Task.sleep(for: .seconds(1.2))
                        copied = false
                    }
                } label: {
                    Image(systemName: copied ? "checkmark" : "doc.on.doc")
                        .font(.system(size: 10, weight: .bold))
                        .foregroundStyle(.white.opacity(0.85))
                        .frame(width: 24, height: 24)
                        .background(.white.opacity(0.12), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Copy diagnostics")
                #endif
            }

            VStack(spacing: 4) {
                row("Engine", snapshot.engineName)
                row("Video", snapshot.videoLine)
                row("Audio", snapshot.audioLine)
                row("Buffer", String(format: "%.1f s", snapshot.bufferAhead))
                if let range = snapshot.videoRange {
                    row("Range", range)
                }
                if let quality = snapshot.qualityLine {
                    row("Quality", quality)
                }
            }

            HStack(alignment: .bottom, spacing: 2) {
                ForEach(Array(snapshot.bufferSamples.enumerated()), id: \.offset) { _, sample in
                    RoundedRectangle(cornerRadius: 1.5)
                        .fill(.white.opacity(0.45))
                        .frame(maxWidth: .infinity)
                        .frame(height: max(2, (tablet ? 16 : 12) * sample))
                }
            }
            .frame(height: tablet ? 16 : 12)
            .padding(.top, 2)
        }
        .padding(tablet ? 12 : 10)
        // Narrower on landscape phones so it stays clear of the center -10s button.
        .frame(width: tablet ? 278 : 210)
        .modifier(PlayerGlassSurface(visible: true, interactive: false, panel: true))
        .accessibilityIdentifier("player-stats")
    }

    private func row(_ key: String, _ value: String) -> some View {
        HStack(spacing: 8) {
            Text(key)
                .font(.caption2)
                .foregroundStyle(.white.opacity(0.55))
            Spacer(minLength: 8)
            Text(value)
                .font(.caption2.monospaced())
                .foregroundStyle(.white.opacity(0.95))
                .lineLimit(1)
        }
    }
}
