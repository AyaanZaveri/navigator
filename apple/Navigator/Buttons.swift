import SwiftUI

/// The Play and View pill: 48 points high, 17-point semibold text, light fill
/// with dark text in dark mode. tvOS uses the system style so the focus
/// engine supplies the lift and highlight.
struct PillButtonStyle: ButtonStyle {
    var prominent = true

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 17, weight: .semibold))
            .padding(.horizontal, 22)
            .frame(minHeight: 48)
            .frame(minWidth: 128)
            .foregroundStyle(prominent ? Color.black : Color.white)
            .background(prominent ? Color.white : Color.white.opacity(0.18), in: Capsule())
            .scaleEffect(configuration.isPressed ? 0.96 : 1)
            .animation(.spring(duration: 0.25, bounce: 0), value: configuration.isPressed)
            .contentShape(Capsule())
    }
}

/// Subtle press scale for media cards on touch screens.
struct CardPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .animation(.spring(duration: 0.3, bounce: 0), value: configuration.isPressed)
    }
}

extension View {
    @ViewBuilder
    func pillButton(prominent: Bool = true) -> some View {
        #if os(tvOS)
        self.buttonStyle(.bordered)
        #else
        self.buttonStyle(PillButtonStyle(prominent: prominent))
        #endif
    }

    /// tvOS borderless buttons lift the image in their label on focus, the
    /// standard poster behavior with the Siri Remote.
    @ViewBuilder
    func cardButton() -> some View {
        #if os(tvOS)
        self.buttonStyle(.borderless)
        #else
        self.buttonStyle(CardPressStyle())
        #endif
    }
}
