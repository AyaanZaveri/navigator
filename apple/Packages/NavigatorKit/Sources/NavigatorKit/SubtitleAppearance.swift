import Foundation

/// How host-drawn text subtitles look. The choices, names and values match
/// the web player's `lib/subtitle-appearance.ts` and
/// `components/subtitle-text.module.css`, so a viewer's habits carry over.
/// Picture subtitles (PGS, DVD) are images and keep their own look.
public enum SubtitleSize: String, CaseIterable, Sendable {
    case small
    case standard
    case large
    case extraLarge = "extra-large"

    public var title: String {
        switch self {
        case .small: "Small"
        case .standard: "Standard"
        case .large: "Large"
        case .extraLarge: "Extra large"
        }
    }

    /// Multiplies the player's width-based size (18 to 30 points).
    public var scale: Double {
        switch self {
        case .small: 0.8
        case .standard: 1
        case .large: 1.2
        case .extraLarge: 1.5
        }
    }
}

public enum SubtitleColor: String, CaseIterable, Sendable {
    case white
    case warmWhite = "warm-white"
    case yellow
    case lightBlue = "light-blue"

    public var title: String {
        switch self {
        case .white: "White"
        case .warmWhite: "Warm white"
        case .yellow: "Yellow"
        case .lightBlue: "Light blue"
        }
    }

    /// sRGB, 0xRRGGBB.
    public var rgb: UInt32 {
        switch self {
        case .white: 0xFFFFFF
        case .warmWhite: 0xFFF4DC
        case .yellow: 0xFFE45C
        case .lightBlue: 0xBDE7FF
        }
    }
}

public enum SubtitleOutline: String, CaseIterable, Sendable {
    case thin
    case strong
    case none

    public var title: String {
        switch self {
        case .thin: "Thin"
        case .strong: "Strong"
        case .none: "None"
        }
    }

    /// The black stroke around each glyph, in points. None also drops the
    /// soft shadow, as on the web.
    public var strokeWidth: Double {
        switch self {
        case .thin: 1.5
        case .strong: 3
        case .none: 0
        }
    }
}
