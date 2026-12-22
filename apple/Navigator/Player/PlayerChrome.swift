import NavigatorKit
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
    /// A setting this control toggles is on, such as subtitles: white glass
    /// with a black glyph, the platform's toggled look. Nothing else tints a
    /// control: a menu shows its value in the label, and an open panel shows
    /// itself. The label draws its glyph in
    /// `PlayerChromeButtonStyle.glyphColor(on:)`.
    var on = false
    var prominent = false
    var disabled = false
    var pill = false
    /// What the press plays. Play, pause, skip and retry commit an action and
    /// ask for an impact; the rest are choices and tick.
    var haptic: HapticFeedback = .selection
    /// How long the control takes to fade in. The skip pill uses 0.24.
    var fadeIn: Double = 0.2
    /// A pill's visible height. Its touch target is 8 points taller.
    var pillHeight: CGFloat = 40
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
            player?.recordInput()
            PlayerHaptics.play(haptic)
            action()
        } label: {
            label()
                .opacity(disabled ? 0.45 : 1)
                .opacity(visible ? 1 : 0)
                .animation(PlayerStyle.ease(visible ? fadeIn : 0.16), value: visible)
                .frame(minWidth: pill ? nil : size, minHeight: pill ? pillHeight : size)
                .frame(width: pill ? nil : size, height: pill ? nil : size)
                .padding(.horizontal, pill ? 14 : 0)
                .contentShape(Capsule())
        }
        .buttonStyle(PlayerChromeButtonStyle(visible: visible, on: on, prominent: prominent, pill: pill, fadeIn: fadeIn))
        // A 48-point target around the smaller circle or pill.
        .frame(minWidth: max(48, size), minHeight: max(48, pill ? pillHeight + 8 : size))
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
    var on = false
    var prominent = false
    var pill = false
    var fadeIn: Double = 0.2

    /// Black on the white glass of a control that is on, white otherwise.
    static func glyphColor(on: Bool) -> Color { on ? .black : .white }

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        let tint: Color? = prominent ? .white.opacity(0.08) : nil
        #if os(tvOS)
        // The Siri Remote moves focus between controls: the focused one
        // brightens and lifts.
        configuration.label
            .modifier(TVChromeFocus(visible: visible, on: on, pressed: configuration.isPressed))
        #else
        if #available(iOS 26, *), !reduceTransparency {
            configuration.label
                .glassEffect(visible ? Self.glass(tint: tint, on: on) : .identity, in: Capsule())
                .animation(reduceMotion ? nil : PlayerStyle.ease(visible ? fadeIn : 0.16), value: visible)
                .animation(PlayerStyle.ease(0.2), value: on)
        } else {
            configuration.label
                .background(Capsule().fill(on ? Color.white : PlayerStyle.fallbackFill))
                .animation(PlayerStyle.ease(0.2), value: on)
                .opacity(visible ? 1 : 0)
                // Pills press to 0.97, the app's button scale; circles to 0.94.
                .scaleEffect(configuration.isPressed && !reduceMotion ? (pill ? 0.97 : 0.94) : 1)
                .animation(PlayerStyle.ease(configuration.isPressed ? 0.1 : 0.15), value: configuration.isPressed)
                .animation(PlayerStyle.ease(visible ? fadeIn : 0.16), value: visible)
        }
        #endif
    }

    #if os(iOS)
    @available(iOS 26, *)
    private static func glass(tint: Color?, on: Bool) -> Glass {
        // Regular glass with an opaque white tint, as iOS draws a prominent
        // glass button, reads as on over any picture.
        if on { return Glass.regular.tint(.white).interactive() }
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

/// Takes glass controls out of the tree once they have faded out, and puts
/// them back hidden for one frame before they fade in.
///
/// Glass that switches to `.identity` should vanish, but on iPadOS the
/// tinted play button often leaves a faint pill in the middle of the
/// picture. A removed view cannot leave one. Controls go back in with
/// identity glass, so they still materialize instead of popping in.
struct PlayerGlassMount<Content: View>: View {
    let visible: Bool
    @ViewBuilder let content: (_ visible: Bool) -> Content

    @State private var mounted: Bool
    @State private var shown: Bool

    /// Longer than the glass takes to dissolve.
    private static var linger: Duration { .milliseconds(500) }

    init(visible: Bool, @ViewBuilder content: @escaping (_ visible: Bool) -> Content) {
        self.visible = visible
        self.content = content
        _mounted = State(initialValue: visible)
        _shown = State(initialValue: visible)
    }

    var body: some View {
        #if os(iOS)
        ZStack {
            if mounted { content(shown) }
        }
        .task(id: visible) {
            if visible {
                mounted = true
                // one frame with identity glass, so the glass animates in.
                try? await Task.sleep(for: .milliseconds(16))
                guard !Task.isCancelled else { return }
                shown = true
            } else {
                shown = false
                // wait for the fade, so the glass dissolves instead of vanishing.
                try? await Task.sleep(for: Self.linger)
                guard !Task.isCancelled else { return }
                mounted = false
            }
        }
        #else
        // a siri remote press on a faded control brings the chrome back, so
        // tvOS keeps hidden controls in the tree. it draws no glass there.
        content(visible)
        #endif
    }
}

/// A small status capsule, such as "2× speed" or "Buffering…".
struct PlayerStatusPill<Content: View>: View {
    var visible = true
    /// For a badge beside text, where the full pill would push the lines apart.
    var compact = false
    @ViewBuilder let content: () -> Content

    /// The air above and below the text of a compact pill.
    nonisolated static var compactPadding: CGFloat { 3 }

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    var body: some View {
        let inner = HStack(spacing: 6) { content() }
            .padding(.horizontal, compact ? 8 : 12)
            .padding(.vertical, compact ? Self.compactPadding : 6)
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
    let on: Bool
    let pressed: Bool
    @Environment(\.isFocused) private var focused

    func body(content: Content) -> some View {
        let fill = on ? Color.white : focused ? Color.white.opacity(0.42) : PlayerStyle.fallbackFill
        content
            .background(Capsule().fill(fill).opacity(visible ? 1 : 0))
            .scaleEffect(focused && visible ? (pressed ? 1.04 : 1.12) : 1)
            .shadow(color: .black.opacity(focused && visible ? 0.35 : 0), radius: 12, y: 8)
            .animation(.easeOut(duration: 0.15), value: focused)
            .animation(.easeOut(duration: 0.1), value: pressed)
    }
}
#endif
