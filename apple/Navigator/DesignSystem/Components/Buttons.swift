import NavigatorKit
import SwiftUI

// MARK: View and Play pills

/// The two pill looks.
enum PillKind {
    /// View and Play: interactive Liquid Glass that inverts the theme. Light
    /// glass with dark text in dark mode, dark glass with light text in light
    /// mode. The solid fallback is the same contrasting fill.
    case action
    /// Quieter glass actions next to Play. Regular glass with the theme's
    /// text color; the fallback is the secondary fill.
    case secondary
}

/// The Play and View pill from mobile DESIGN.md (Home): 48 points high,
/// 17-point semibold text, fully rounded, 24 points of side padding. Native
/// glass owns the press feedback; the solid fallback scales to 97% in 110 ms
/// and back in 150 ms. A disabled pill fades its label to 50% and its glass
/// stops reacting.
///
/// Apply it with `.pillButton(_:minWidth:)`, which picks the system focus
/// style on tvOS.
struct PillButtonStyle: ButtonStyle {
    var kind: PillKind = .action
    var minWidth: CGFloat?

    func makeBody(configuration: Configuration) -> some View {
        PillBody(label: configuration.label, isPressed: configuration.isPressed, kind: kind, minWidth: minWidth)
    }
}

private struct PillBody<Label: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.usesLiquidGlass) private var usesLiquidGlass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let label: Label
    let isPressed: Bool
    let kind: PillKind
    let minWidth: CGFloat?

    var body: some View {
        let colors = Palette.Action.colors(for: colorScheme)
        let action = kind == .action
        label
            .navigatorFont(.action)
            .lineLimit(1)
            .foregroundStyle(action ? colors.label : Palette.foreground)
            .tint(action ? colors.label : Palette.foreground)
            .environment(\.pillLabel, action ? colors.label : Palette.foreground)
            .environment(\.pillDetail, action ? colors.detail : nil)
            .opacity(isEnabled ? 1 : 0.5)
            .padding(.horizontal, ControlMetrics.pillPadding)
            .frame(minWidth: minWidth, minHeight: ControlMetrics.minHeight)
            .contentShape(Capsule())
            .glassSurface(
                in: Capsule(),
                tint: action ? colors.fill : nil,
                interactive: isEnabled,
                appearance: action ? colors.glassScheme : nil,
                fallback: .fill(action ? colors.fill : Palette.secondary)
            )
            .scaleEffect(usesLiquidGlass || reduceMotion || !isPressed ? 1 : Motion.cardPressScale)
            .animation(isPressed ? Motion.buttonPressIn : Motion.buttonPressOut, value: isPressed)
    }
}

/// A filled 20-point Lucide play icon, the verb ("Play", "Resume") and an optional quieter
/// detail such as "S1 E3" or a time. Shows a spinner while `isLoading`.
///
/// With `progress`, keep the action prominent and show the time left beside
/// a compact progress track. The verb stays visible when there is room.
/// On narrow buttons, the play icon and time left carry the action, and
/// the shortest layout uses just the verb. Callers keep the full detail
/// and time left for VoiceOver.
///
/// The icon and spinner cross-fade in place: scale 0.25 to 1, opacity and a
/// 4-point blur on a 0.3-second spring with no bounce. Reduce Motion keeps
/// only the fade.
struct PlayActionLabel: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.pillLabel) private var pillLabel
    @Environment(\.pillDetail) private var pillDetail
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var verb = "Play"
    var detail: String?
    var isLoading = false
    /// How far into the title, and the time left, once started.
    var progress: (fraction: Double, left: String)?

    var body: some View {
        HStack(spacing: Spacing.s) {
            ZStack {
                LucideIcon(.play, size: ControlMetrics.iconSize, filled: true)
                    .modifier(IconSwap(shown: !isLoading, reduceMotion: reduceMotion))
                // The native glass button sets the large control size, which
                // would draw the spinner well past the 20-point icon. Small
                // reads too small next to the label.
                ProgressView()
                    .controlSize(.regular)
                    .tint(pillLabel ?? Palette.Action.colors(for: colorScheme).label)
                    .modifier(IconSwap(shown: isLoading, reduceMotion: reduceMotion))
            }
            .frame(width: ControlMetrics.iconSize, height: ControlMetrics.iconSize)
            .animation(.spring(duration: 0.3, bounce: 0), value: isLoading)
            .accessibilityHidden(true)
            if let progress {
                ViewThatFits(in: .horizontal) {
                    resumed(progress, left: progress.left, showsVerb: true)
                    resumed(progress, left: progress.left, showsVerb: false)
                    resumed(progress, left: Self.shortened(progress.left), showsVerb: false)
                    Text(verb)
                }
            } else if let detail {
                Text("\(verb) \(Text(detail).font(TypeRole.actionDetail.font).monospacedDigit().foregroundStyle(pillDetail ?? Palette.Action.colors(for: colorScheme).detail))")
            } else {
                Text(verb)
            }
        }
    }

    private var labelColor: Color { pillLabel ?? Palette.Action.colors(for: colorScheme).label }
    private var detailColor: Color { pillDetail ?? Palette.Action.colors(for: colorScheme).detail }

    private func resumed(_ progress: (fraction: Double, left: String), left: String, showsVerb: Bool) -> some View {
        HStack(spacing: Spacing.s) {
            if showsVerb {
                Text(verb)
                    .fixedSize()
            }
            HStack(spacing: Spacing.xs) {
                Text(left)
                    .font(showsVerb ? TypeRole.actionDetail.font : TypeRole.action.font)
                    .foregroundStyle(showsVerb ? detailColor : labelColor)
                    .monospacedDigit()
                    .fixedSize()
                ProgressTrack(fraction: progress.fraction, color: detailColor)
            }
        }
    }

    /// "37m left" becomes "37m".
    private static func shortened(_ left: String) -> String {
        left.hasSuffix(" left") ? String(left.dropLast(5)) : left
    }
}

/// A compact capsule that shows progress without becoming the action label.
private struct ProgressTrack: View {
    private static let width: CGFloat = 36
    private static let height: CGFloat = 3

    let fraction: Double
    let color: Color

    var body: some View {
        Capsule()
            .fill(color.opacity(0.3))
            .overlay(alignment: .leading) {
                GeometryReader { proxy in
                    Capsule()
                        .fill(color)
                        // Even a moment in shows as a dot, as in the Apple TV app.
                        .frame(width: max(Self.height, proxy.size.width * min(1, max(0, fraction))))
                }
            }
            .frame(width: Self.width, height: Self.height)
            .accessibilityHidden(true)
    }
}

/// One side of the play icon and spinner cross-fade.
private struct IconSwap: ViewModifier {
    let shown: Bool
    let reduceMotion: Bool

    func body(content: Content) -> some View {
        content
            .opacity(shown ? 1 : 0)
            .scaleEffect(shown || reduceMotion ? 1 : 0.25)
            .blur(radius: shown || reduceMotion ? 0 : 4)
    }
}

extension EnvironmentValues {
    /// The label color of the pill around a label, so its spinner matches
    /// the text inside native glass, which forces its own appearance.
    @Entry var pillLabel: Color?

    /// The detail color of the action pill around a label. The pill resolves
    /// it from the page's scheme, because inside the pill the glass forces
    /// its own, inverted appearance.
    @Entry var pillDetail: Color?
}

extension View {
    /// A View or Play pill. tvOS uses the system bordered capsule so the
    /// focus engine supplies the lift and highlight.
    @ViewBuilder
    func pillButton(_ kind: PillKind = .action, minWidth: CGFloat? = nil) -> some View {
        #if os(tvOS)
        if kind == .action {
            buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
        } else {
            buttonStyle(.bordered).buttonBorderShape(.capsule)
        }
        #else
        buttonStyle(PillButtonStyle(kind: kind, minWidth: minWidth))
        #endif
    }

    /// The prototype's name for the pill. `prominent: false` is the
    /// secondary look.
    func pillButton(prominent: Bool) -> some View {
        pillButton(prominent ? .action : .secondary)
    }
}

// MARK: Ordinary buttons

/// Ordinary buttons from `mobile/components/ui/button.tsx`: 12-point corners,
/// 14-point medium text, 48-point minimum height, a 1-point border on
/// outline buttons. A disabled button fades to 50% as one layer, as React
/// Native's view opacity does. Use them for settings
/// choices, sign out, retry and list actions. Use pills for View and Play.
struct NavigatorButtonStyle: ButtonStyle {
    enum Variant {
        /// Foreground fill with background text.
        case primary
        case secondary
        case outline
        case ghost
        case destructive
        /// Text only, in the primary color.
        case link
    }

    enum Size {
        case regular
        case small
        case large
        case icon
        case compact
        case compactIcon
    }

    var variant: Variant = .primary
    var size: Size = .regular

    func makeBody(configuration: Configuration) -> some View {
        NavigatorButtonBody(label: configuration.label, isPressed: configuration.isPressed, variant: variant, size: size)
    }
}

private struct NavigatorButtonBody<Label: View>: View {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let label: Label
    let isPressed: Bool
    let variant: NavigatorButtonStyle.Variant
    let size: NavigatorButtonStyle.Size

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: size == .large ? Radius.largeButton : Radius.card, style: .continuous)
        label
            .navigatorFont(.control)
            .foregroundStyle(foreground)
            .padding(.horizontal, horizontalPadding)
            .padding(.vertical, isIcon ? 0 : Spacing.s)
            .frame(width: iconSide, height: iconSide)
            .frame(minHeight: minHeight)
            .background(background, in: shape)
            .overlay {
                if variant == .outline {
                    shape.strokeBorder(Palette.border, lineWidth: 1)
                }
            }
            .compositingGroup()
            .opacity(isEnabled ? (variant == .primary && isPressed ? 0.85 : 1) : 0.5)
            .contentShape(shape)
            .scaleEffect(reduceMotion || !isPressed ? 1 : Motion.cardPressScale)
            .animation(isPressed ? Motion.buttonPressIn : Motion.buttonPressOut, value: isPressed)
    }

    private var isIcon: Bool { size == .icon || size == .compactIcon }

    private var iconSide: CGFloat? {
        switch size {
        case .icon: ControlMetrics.minHeight
        case .compactIcon: ControlMetrics.compactHeight
        default: nil
        }
    }

    private var minHeight: CGFloat {
        switch size {
        case .compact, .compactIcon: ControlMetrics.compactHeight
        case .large: 50
        default: ControlMetrics.minHeight
        }
    }

    private var horizontalPadding: CGFloat {
        switch size {
        case .regular: Spacing.l
        case .small, .compact: Spacing.m
        case .large: Spacing.xl
        case .icon, .compactIcon: 0
        }
    }

    private var foreground: Color {
        switch variant {
        case .primary: Palette.background
        case .secondary: Palette.secondaryForeground
        case .outline, .ghost: Palette.foreground
        case .destructive: Palette.destructive
        case .link: Palette.primary
        }
    }

    private var background: Color {
        switch variant {
        case .primary: Palette.foreground
        case .secondary: isPressed ? Palette.muted : Palette.secondary
        case .outline: isPressed ? Palette.muted : Palette.card
        case .ghost: isPressed ? Palette.accent : .clear
        case .destructive: Palette.destructive.opacity(isPressed ? 0.3 : 0.2)
        case .link: .clear
        }
    }
}

extension View {
    /// An ordinary Navigator button. tvOS uses the system bordered style.
    @ViewBuilder
    func navigatorButton(_ variant: NavigatorButtonStyle.Variant = .primary, size: NavigatorButtonStyle.Size = .regular) -> some View {
        #if os(tvOS)
        buttonStyle(.bordered)
        #else
        buttonStyle(NavigatorButtonStyle(variant: variant, size: size))
        #endif
    }
}

// MARK: Glass icon buttons

/// Round glass buttons for secondary actions (Shuffle, Like: 48 points) and
/// compact floating controls (Back: a 40-point surface inside a 48-point
/// touch target). The icon sits inside the glass so native press feedback
/// scales both.
struct GlassIconButtonStyle: ButtonStyle {
    var compact = false

    func makeBody(configuration: Configuration) -> some View {
        GlassIconBody(label: configuration.label, isPressed: configuration.isPressed, compact: compact)
    }
}

private struct GlassIconBody<Label: View>: View {
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.usesLiquidGlass) private var usesLiquidGlass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let label: Label
    let isPressed: Bool
    let compact: Bool

    var body: some View {
        let side = compact ? ControlMetrics.compactHeight : ControlMetrics.minHeight
        label
            .navigatorFont(.action)
            .foregroundStyle(Palette.foreground)
            .opacity(isEnabled ? 1 : 0.5)
            .frame(width: side, height: side)
            .contentShape(Circle())
            .glassSurface(in: Circle(), interactive: isEnabled, fallback: .fill(Palette.secondary))
            .scaleEffect(usesLiquidGlass || reduceMotion || !isPressed ? 1 : Motion.cardPressScale)
            .animation(isPressed ? Motion.buttonPressIn : Motion.buttonPressOut, value: isPressed)
            .frame(width: ControlMetrics.minHeight, height: ControlMetrics.minHeight)
            .contentShape(Rectangle())
    }
}

extension View {
    /// A round glass icon button. tvOS uses the system bordered circle.
    @ViewBuilder
    func glassIconButton(compact: Bool = false) -> some View {
        #if os(tvOS)
        buttonStyle(.bordered).buttonBorderShape(.circle)
        #else
        buttonStyle(GlassIconButtonStyle(compact: compact))
        #endif
    }
}

// MARK: Cards

/// The subtle media card press: 97% on a 120 ms critically damped spring,
/// back on a 300 ms one. Off while the native zoom transition owns the tap
/// and with Reduce Motion, as on mobile.
struct CardPressStyle: ButtonStyle {
    var scale: CGFloat = Motion.cardPressScale
    var enabled = true

    func makeBody(configuration: Configuration) -> some View {
        CardPressBody(label: configuration.label, isPressed: configuration.isPressed, scale: scale, enabled: enabled)
    }
}

private struct CardPressBody<Label: View>: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.cardPressBegan) private var pressBegan
    let label: Label
    let isPressed: Bool
    let scale: CGFloat
    let enabled: Bool

    var body: some View {
        label
            .scaleEffect(enabled && !reduceMotion && isPressed ? scale : 1)
            .animation(isPressed ? Motion.pressIn : Motion.pressOut, value: isPressed)
            .onChange(of: isPressed) { if isPressed { pressBegan?() } }
    }
}

extension EnvironmentValues {
    /// Runs when a card button is pressed down, before the tap ends, so the
    /// page it opens can start loading (`TitlePrefetch`).
    @Entry var cardPressBegan: (@MainActor () -> Void)?
}

extension View {
    /// Media card buttons. tvOS borderless buttons lift the image in their
    /// label on focus, the standard poster behavior with the Siri Remote.
    @ViewBuilder
    func cardButton(pressScale: Bool = true, scale: CGFloat = Motion.cardPressScale) -> some View {
        #if os(tvOS)
        buttonStyle(.borderless)
        #else
        buttonStyle(CardPressStyle(scale: scale, enabled: pressScale))
        #endif
    }
}
