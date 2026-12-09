import NavigatorPlayer
import SwiftUI
import UIKit

/// The playback speed control: a glass circle with a gauge, or the speed
/// when it is not 1×, that opens the system menu. The menu is a UIKit
/// button, because an open SwiftUI `Menu` rebuilds (and on tvOS blinks)
/// with every clock tick of the player. The trigger keeps the SF Symbol
/// `gauge.with.needle`, as the mobile app's native iOS menu does.
struct PlayerSpeedMenu: View {
    let rate: Double
    let speeds: [Double]
    let visible: Bool
    let size: CGFloat
    let iconSize: CGFloat
    let onSelect: (Double) -> Void

    var body: some View {
        let label = PlayerTimelineMath.speedLabel(rate)
        let normal = abs(rate - 1) < 0.001
        ZStack {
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
}

private struct SpeedGlass: ViewModifier {
    let visible: Bool
    let active: Bool
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 26, *), !reduceTransparency {
            content.glassEffect(visible ? (active ? Glass.clear.tint(.white.opacity(0.24)) : Glass.clear) : .identity, in: Circle())
        } else {
            content.background(Circle().fill(active ? Color.white.opacity(0.24) : PlayerStyle.fallbackFill).opacity(visible ? 1 : 0))
        }
        #else
        content.background(Circle().fill(active ? Color.white.opacity(0.24) : PlayerStyle.fallbackFill).opacity(visible ? 1 : 0))
        #endif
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
