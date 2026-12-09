import SwiftUI

/// A round glass control over video, as in the mobile `PlayerChromeButton`.
/// iOS 26 and later use clear interactive Liquid Glass; earlier systems and
/// Reduce Transparency use a static dark fill, because moving video is a new
/// blur target every frame.
struct PlayerChromeButton<Label: View>: View {
    var accessibilityLabel: String
    var identifier: String?
    var size: CGFloat = 36
    var visible = true
    var active = false
    var prominent = false
    var disabled = false
    var pill = false
    let action: () -> Void
    @ViewBuilder let label: () -> Label

    @Environment(PlayerModel.self) private var player: PlayerModel?

    var body: some View {
        let inert = disabled || !visible
        Button {
            if !visible {
                // A Siri Remote press on a faded control brings the chrome back.
                player?.showChrome()
                return
            }
            guard !inert else { return }
            PlayerHaptics.selection()
            action()
        } label: {
            label()
                .opacity(disabled ? 0.45 : 1)
                .opacity(visible ? 1 : 0)
                .animation(PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
                .frame(minWidth: pill ? nil : size, minHeight: pill ? 40 : size)
                .frame(width: pill ? nil : size, height: pill ? nil : size)
                .padding(.horizontal, pill ? 14 : 0)
                .contentShape(Capsule())
        }
        .buttonStyle(PlayerChromeButtonStyle(visible: visible, active: active, prominent: prominent, pill: pill))
        // A 48-point target around the smaller circle.
        .frame(minWidth: max(48, size), minHeight: max(48, size))
        .contentShape(Rectangle())
        #if os(iOS)
        .allowsHitTesting(!inert)
        #endif
        .accessibilityLabel(accessibilityLabel)
        .accessibilityHidden(!visible)
        .accessibilityIdentifier(identifier ?? "")
        .disabled(disabled)
    }
}

struct PlayerChromeButtonStyle: ButtonStyle {
    var visible: Bool
    var active: Bool
    var prominent: Bool
    var pill: Bool

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        let tint: Color? = active ? .white.opacity(0.24) : prominent ? .white.opacity(0.08) : nil
        #if os(tvOS)
        // The Siri Remote moves focus between controls: the focused one
        // brightens and lifts.
        configuration.label
            .modifier(TVChromeFocus(visible: visible, active: active, pressed: configuration.isPressed))
        #else
        if #available(iOS 26, *), !reduceTransparency {
            configuration.label
                .glassEffect(visible ? Self.glass(tint: tint) : .identity, in: Capsule())
                .animation(reduceMotion ? nil : PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
        } else {
            configuration.label
                .background(Capsule().fill(active ? Color.white.opacity(0.24) : PlayerStyle.fallbackFill))
                .opacity(visible ? 1 : 0)
                .scaleEffect(configuration.isPressed && !reduceMotion ? 0.94 : 1)
                .animation(PlayerStyle.ease(configuration.isPressed ? 0.1 : 0.15), value: configuration.isPressed)
                .animation(PlayerStyle.ease(visible ? 0.2 : 0.16), value: visible)
        }
        #endif
    }

    #if os(iOS)
    @available(iOS 26, *)
    private static func glass(tint: Color?) -> Glass {
        var glass = Glass.clear.interactive()
        if let tint { glass = glass.tint(tint) }
        return glass
    }
    #endif
}

/// Groups glass controls so neighbours blend as one material on iOS 26.
struct PlayerGlassGroup<Content: View>: View {
    var spacing: CGFloat = 8
    @ViewBuilder let content: () -> Content

    var body: some View {
        #if os(iOS)
        if #available(iOS 26, *) {
            GlassEffectContainer(spacing: spacing) { content() }
        } else {
            content()
        }
        #else
        content()
        #endif
    }
}

/// A small status capsule, such as "2× speed" or "Buffering…".
struct PlayerStatusPill<Content: View>: View {
    var visible = true
    @ViewBuilder let content: () -> Content

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    var body: some View {
        let inner = HStack(spacing: 6) { content() }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .opacity(visible ? 1 : 0)
            .animation(PlayerStyle.ease(visible ? 0.14 : 0.12), value: visible)
        #if os(iOS)
        if #available(iOS 26, *), !reduceTransparency {
            inner.glassEffect(visible ? .clear : .identity, in: Capsule())
        } else {
            inner.background(Capsule().fill(PlayerStyle.statusFallbackFill).opacity(visible ? 1 : 0))
        }
        #else
        inner.background(Capsule().fill(PlayerStyle.statusFallbackFill).opacity(visible ? 1 : 0))
        #endif
    }
}

/// The text style of status pills: 13-point semibold with tabular figures.
struct PlayerStatusText: View {
    let text: String

    var body: some View {
        Text(text)
            .playerFont(.status)
            .foregroundStyle(.white)
    }
}

#if os(tvOS)
private struct TVChromeFocus: ViewModifier {
    let visible: Bool
    let active: Bool
    let pressed: Bool
    @Environment(\.isFocused) private var focused

    func body(content: Content) -> some View {
        let fill = focused ? Color.white.opacity(0.42) : active ? Color.white.opacity(0.24) : PlayerStyle.fallbackFill
        content
            .background(Capsule().fill(fill).opacity(visible ? 1 : 0))
            .scaleEffect(focused && visible ? (pressed ? 1.04 : 1.12) : 1)
            .shadow(color: .black.opacity(focused && visible ? 0.35 : 0), radius: 12, y: 8)
            .animation(.easeOut(duration: 0.15), value: focused)
            .animation(.easeOut(duration: 0.1), value: pressed)
    }
}
#endif
