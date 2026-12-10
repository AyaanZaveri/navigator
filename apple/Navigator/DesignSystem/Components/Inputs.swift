import SwiftUI

extension View {
    /// The text field surface from `mobile/components/ui/input.tsx`: at least
    /// 48 points high, 12-point corners, the card fill with a hairline input
    /// 1-point input border (React Native's `border`) that turns to the ring
    /// color while focused, 16-point text. Give the field a muted prompt
    /// with `navigatorPrompt(_:)`, as mobile's placeholder color.
    /// tvOS keeps the system field so focus looks native.
    @ViewBuilder
    func navigatorField(focused: Bool) -> some View {
        #if os(tvOS)
        self
        #else
        modifier(NavigatorFieldModifier(focused: focused))
        #endif
    }
}

private struct NavigatorFieldModifier: ViewModifier {
    let focused: Bool

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: Radius.card, style: .continuous)
        content
            .navigatorFont(.body)
            .foregroundStyle(Palette.foreground)
            .tint(Palette.primary)
            .padding(.horizontal, Spacing.m)
            .padding(.vertical, Spacing.s)
            .frame(minHeight: ControlMetrics.minHeight)
            .background(Palette.card, in: shape)
            .overlay {
                shape.strokeBorder(focused ? Palette.ring : Palette.input, lineWidth: focused ? 1.5 : 1)
            }
    }
}

/// A field placeholder in mobile's muted foreground, instead of the fainter
/// system placeholder gray.
func navigatorPrompt(_ text: String) -> Text {
    Text(text).foregroundStyle(Palette.mutedForeground)
}
