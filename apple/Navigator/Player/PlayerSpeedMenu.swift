import NavigatorPlayer
import SwiftUI
import UIKit

/// The playback speed control: a glass circle with a gauge, or the speed
/// when it is not 1×, that opens the system menu. The trigger keeps the SF
/// Symbol `gauge.with.needle`, as the mobile app's native iOS menu does.
///
/// An open SwiftUI `Menu` rebuilds (and on tvOS blinks) when its view body
/// runs again, and the player's body runs with every clock tick. The view is
/// `Equatable` on its inputs, so callers apply `.equatable()` and the body
/// runs only when the speed, the list or the visibility changes.
struct PlayerSpeedMenu: View, Equatable {
    let rate: Double
    let speeds: [Double]
    let visible: Bool
    let size: CGFloat
    let iconSize: CGFloat
    let onSelect: (Double) -> Void

    nonisolated static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.rate == rhs.rate && lhs.speeds == rhs.speeds && lhs.visible == rhs.visible
            && lhs.size == rhs.size && lhs.iconSize == rhs.iconSize
    }

    private var label: String { PlayerTimelineMath.speedLabel(rate) }
    private var normal: Bool { abs(rate - 1) < 0.001 }

    var body: some View {
        #if os(iOS)
        menu
        #else
        uiKitMenu
        #endif
    }

    @ViewBuilder private var glyph: some View {
        Group {
            if normal {
                Image(systemName: "gauge.with.needle")
                    .font(.system(size: iconSize - 1, weight: .medium))
            } else {
                Text(label)
                    .playerFont(.speedBadge)
                    .minimumScaleFactor(0.7)
                    .lineLimit(1)
            }
        }
        .foregroundStyle(.white)
        // Fade the glyph inside the glass: Liquid Glass draws in its own
        // layer and ignores an opacity applied around it.
        .opacity(visible ? 1 : 0)
        .animation(PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
        .frame(width: size, height: size)
    }

    #if os(iOS)
    /// A SwiftUI menu drawn by the chrome button style, so it gets the same
    /// interactive glass as its neighbours: it flexes under the finger and
    /// the menu grows out of it.
    private var menu: some View {
        let selected = speeds.first { abs($0 - rate) < 0.001 } ?? rate
        return Menu {
            Picker(selection: Binding(get: { selected }, set: { speed in
                PlayerHaptics.selection()
                onSelect(speed)
            })) {
                ForEach(speeds, id: \.self) { speed in
                    Text(PlayerTimelineMath.speedLabel(speed)).tag(speed)
                }
            } label: {
                Text("Playback speed")
            }
            .pickerStyle(.inline)
        } label: {
            glyph.contentShape(Circle())
        }
        .menuStyle(.button)
        .menuOrder(.fixed)
        .buttonStyle(PlayerChromeButtonStyle(visible: visible, active: !normal))
        // A 48-point target around the smaller circle.
        .frame(width: max(48, size), height: max(48, size))
        .contentShape(Rectangle())
        .allowsHitTesting(visible)
        .accessibilityLabel("Playback speed")
        .accessibilityValue(label)
        .accessibilityHidden(!visible)
        .accessibilityIdentifier("player-speed")
    }
    #else
    /// tvOS keeps a UIKit menu button, because a SwiftUI `Menu` blinks there.
    private var uiKitMenu: some View {
        ZStack {
            glyph
                .modifier(SpeedGlass(visible: visible, active: !normal))
                .allowsHitTesting(false)

            SpeedMenuButton(rate: rate, speeds: speeds, onSelect: onSelect)
                .frame(width: max(48, size), height: max(48, size))
                .allowsHitTesting(visible)
        }
        .frame(width: max(48, size), height: max(48, size))
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Playback speed")
        .accessibilityValue(label)
        .accessibilityHidden(!visible)
        .accessibilityIdentifier("player-speed")
    }
    #endif
}

#if !os(iOS)
private struct SpeedGlass: ViewModifier {
    let visible: Bool
    let active: Bool

    func body(content: Content) -> some View {
        content.background(Circle().fill(active ? Color.white.opacity(0.24) : PlayerStyle.fallbackFill).opacity(visible ? 1 : 0))
    }
}

/// A clear `UIButton` whose primary action opens the speed menu. The menu
/// is rebuilt only when the speed or the list changes, so an open menu stays put.
private struct SpeedMenuButton: UIViewRepresentable {
    let rate: Double
    let speeds: [Double]
    let onSelect: (Double) -> Void

    final class Coordinator {
        var rate: Double?
        var speeds: [Double] = []
        var onSelect: (Double) -> Void = { _ in }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UIButton {
        let button = UIButton(type: .system)
        button.backgroundColor = .clear
        button.showsMenuAsPrimaryAction = true
        button.preferredMenuElementOrder = .fixed
        button.accessibilityLabel = "Playback speed"
        button.accessibilityIdentifier = "player-speed-button"
        update(button, context: context)
        return button
    }

    func updateUIView(_ button: UIButton, context: Context) {
        update(button, context: context)
    }

    private func update(_ button: UIButton, context: Context) {
        let coordinator = context.coordinator
        coordinator.onSelect = onSelect
        guard coordinator.rate != rate || coordinator.speeds != speeds else { return }
        coordinator.rate = rate
        coordinator.speeds = speeds
        let actions = speeds.map { speed in
            UIAction(
                title: PlayerTimelineMath.speedLabel(speed),
                state: abs(speed - rate) < 0.001 ? .on : .off
            ) { [weak coordinator] _ in
                PlayerHaptics.selection()
                coordinator?.onSelect(speed)
            }
        }
        button.menu = UIMenu(title: "Playback speed", children: actions)
    }
}
#endif
