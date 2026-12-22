import NavigatorPlayer
import SwiftUI

// parity: player.double-tap-seek
/// Double-tap seek feedback: a glass circle with the transport's own seek
/// glyph on the side that was tapped, level with the transport, and the
/// running total under it.
///
/// The view stays mounted while the player is live, so the glass can
/// materialize and dissolve. Liquid Glass ignores an opacity applied around
/// it, so the circle switches between clear glass and `.identity`, and only
/// the glyph and the total fade. Each tap spins only the circular arrow 360°
/// while the number remains fixed.
struct PlayerSeekFeedback: View {
    let feedback: PlayerModel.SeekFeedback?
    let layout: PlayerLayoutMetrics
    let size: CGSize

    /// The last feedback, kept so the circle can fade out where it was.
    @State private var last: PlayerModel.SeekFeedback?
    /// Incremented on every tap so the keyed bubble spins even on the first tap and side switches.
    @State private var spinCount = 0

    var body: some View {
        let visible = feedback != nil
        ZStack {
            if let current = feedback ?? last {
                SeekFeedbackBubble(
                    current: current,
                    visible: visible,
                    spinCount: spinCount,
                    layout: layout,
                    size: size
                )
                // A tap on the other side starts a new circle there
                // instead of sliding this one across the picture.
                .id(current.forward)
            }
        }
        .frame(width: size.width, height: size.height)
        .allowsHitTesting(false)
        .onChange(of: feedback) { _, new in
            guard let new else { return }
            last = new
            spinCount += 1
        }
    }
}

private struct SeekFeedbackBubble: View {
    let current: PlayerModel.SeekFeedback
    let visible: Bool
    let spinCount: Int
    let layout: PlayerLayoutMetrics
    let size: CGSize

    @State private var arrowRotation = 0.0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    var body: some View {
        let diameter = layout.seekButtonSize
        // Centered in the tapped third of the window, clear of the safe area.
        let edgeCenter = max(layout.horizontalInset + diameter / 2, size.width * 0.16)
        let x = current.forward ? size.width - edgeCenter : edgeCenter

        PlayerSeekIcon(
            isForward: current.forward,
            size: (diameter * 0.5).rounded(),
            arrowRotation: reduceMotion ? 0 : arrowRotation
        )
        .opacity(visible ? 1 : 0)
        .frame(width: diameter, height: diameter)
        .modifier(SeekFeedbackGlass(visible: visible, reduceTransparency: reduceTransparency))
        // The circle sits on the transport's row; the total hangs 10
        // points below it without moving the circle.
        .overlay(alignment: .top) {
            Text("\(current.amount) seconds")
                .playerFont(.status)
                .foregroundStyle(.white)
                .contentTransition(.numericText(value: Double(current.amount)))
                // No surface behind the total: a soft shadow keeps it
                // readable over a bright picture, as on subtitles.
                .shadow(color: .black.opacity(0.6), radius: 3, y: 1)
                .fixedSize()
                .opacity(visible ? 1 : 0)
                .offset(y: diameter + 10)
        }
        .scaleEffect(visible || reduceMotion ? 1 : 0.96)
        .animation(PlayerStyle.ease(visible ? 0.2 : 0.15), value: visible)
        .animation(PlayerStyle.ease(0.2), value: current.amount)
        .position(x: x, y: size.height / 2)
        .onAppear { spin() }
        .onChange(of: spinCount) { _, _ in spin() }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(current.forward ? "Forward \(current.amount) seconds" : "Back \(current.amount) seconds")
        .accessibilityHidden(!visible)
        .accessibilityIdentifier("player-seek-feedback")
    }

    private func spin() {
        guard visible else { return }
        let step: Double = current.forward ? 360 : -360
        withAnimation(reduceMotion ? nil : .spring(duration: 0.42, bounce: 0.08)) {
            arrowRotation += step
        }
    }
}

private struct SeekFeedbackGlass: ViewModifier {
    let visible: Bool
    let reduceTransparency: Bool

    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 26, *), !reduceTransparency {
            content.glassEffect(visible ? .clear : .identity, in: Circle())
        } else {
            content.background(Circle().fill(PlayerStyle.fallbackFill).opacity(visible ? 1 : 0))
        }
        #else
        content.background(Circle().fill(PlayerStyle.fallbackFill).opacity(visible ? 1 : 0))
        #endif
    }
}
