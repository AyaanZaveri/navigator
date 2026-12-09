import SwiftUI

/// Sunghyun Sans, the Navigator typeface. The four faces ship in
/// `DesignSystem/Fonts` and are registered with `UIAppFonts` in Info.plist.
enum NavigatorFace: String, Sendable {
    case regular = "SunghyunSans-Regular"
    case medium = "SunghyunSans-Medium"
    case semibold = "SunghyunSans-SemiBold"
    case bold = "SunghyunSans-Bold"
}

/// A named text style. Sizes follow the Tailwind scale the mobile app uses
/// (`text-xs` 12, `text-sm` 14, `text-base` 16, `text-lg` 18, `text-xl` 20,
/// `text-2xl` 24, `text-3xl` 30). Every role scales with Dynamic Type through
/// `Font.custom(_:size:relativeTo:)`. tvOS sizes are larger for the 10-foot
/// distance.
struct TypeRole: Sendable {
    let face: NavigatorFace
    let size: CGFloat
    let textStyle: Font.TextStyle
    /// Letter spacing as a fraction of the size. Tailwind `tracking-tight`
    /// is -0.025.
    var tracking: CGFloat = 0

    #if os(tvOS)
    /// The TV scale. A 17-point iOS body becomes 29 points, as tvOS does.
    static let platformScale: CGFloat = 1.7
    #else
    static let platformScale: CGFloat = 1
    #endif

    var pointSize: CGFloat { (size * Self.platformScale).rounded() }

    var font: Font { .custom(face.rawValue, size: pointSize, relativeTo: textStyle) }

    /// The same role in another face, such as a bold separator in a medium line.
    func face(_ face: NavigatorFace) -> TypeRole {
        TypeRole(face: face, size: size, textStyle: textStyle, tracking: tracking)
    }

    /// The same role at another iOS size, keeping its face and text style.
    func size(_ size: CGFloat) -> TypeRole {
        TypeRole(face: face, size: size, textStyle: textStyle, tracking: tracking)
    }
}

extension TypeRole {
    /// Screen titles: Settings, Search. `text-3xl font-nav-semibold tracking-tight`.
    static let largeTitle = TypeRole(face: .semibold, size: 30, textStyle: .largeTitle, tracking: -0.025)
    /// Section headings on roomy windows (720 points and wider).
    static let title = TypeRole(face: .semibold, size: 24, textStyle: .title2, tracking: -0.025)
    /// Section headings on compact windows.
    static let sectionTitle = TypeRole(face: .semibold, size: 20, textStyle: .title3, tracking: -0.025)
    /// Group headings inside a screen, such as Appearance in Settings.
    static let headline = TypeRole(face: .medium, size: 18, textStyle: .headline)
    /// Running text.
    static let body = TypeRole(face: .regular, size: 16, textStyle: .body)
    /// Emphasized running text and list labels.
    static let bodyMedium = TypeRole(face: .medium, size: 16, textStyle: .body)
    /// View and Play pills.
    static let action = TypeRole(face: .semibold, size: 17, textStyle: .body)
    /// Ordinary buttons. `text-sm font-nav-medium`.
    static let control = TypeRole(face: .medium, size: 14, textStyle: .subheadline)
    /// Poster card titles.
    static let cardTitle = TypeRole(face: .medium, size: 14, textStyle: .subheadline)
    /// Poster card year and type. Use with `Palette.mutedForeground`.
    static let cardSubtitle = TypeRole(face: .regular, size: 12, textStyle: .caption)
    /// Hero facts on compact windows.
    static let metadata = TypeRole(face: .medium, size: 14, textStyle: .subheadline)
    /// Hero facts on wide windows.
    static let metadataWide = TypeRole(face: .medium, size: 15, textStyle: .subheadline)
    /// Continue Watching rows and secondary facts.
    static let footnote = TypeRole(face: .medium, size: 13, textStyle: .footnote)
    /// Muted helper text. `variant="muted"`.
    static let caption = TypeRole(face: .regular, size: 14, textStyle: .subheadline)
    /// Chips and badges. `text-xs font-nav-medium`.
    static let chip = TypeRole(face: .medium, size: 12, textStyle: .caption)
    /// Wordmark fallback when a title has no logo. `text-3xl font-nav-bold tracking-tight`.
    static let wordmarkFallback = TypeRole(face: .bold, size: 30, textStyle: .largeTitle, tracking: -0.025)
}

extension View {
    /// Applies a type role: font plus its letter spacing.
    func textRole(_ role: TypeRole) -> some View {
        font(role.font).tracking(role.tracking * role.pointSize)
    }
}

extension Text {
    /// Applies a type role and keeps the result a `Text`, so it can be
    /// interpolated into another `Text`.
    func textRole(_ role: TypeRole) -> Text {
        font(role.font).tracking(role.tracking * role.pointSize)
    }
}
