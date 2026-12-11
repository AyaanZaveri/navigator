import Foundation
import Observation

/// How the app chooses light or dark. Matches the mobile app's
/// `navigator.appearance` preference.
public enum AppearancePreference: String, CaseIterable, Sendable {
    case system
    case light
    case dark

    public var title: String {
        switch self {
        case .system: "System"
        case .light: "Light"
        case .dark: "Dark"
        }
    }
}

/// Person-facing preferences, saved in `UserDefaults`. The app reads one
/// shared instance from the environment and applies it app-wide.
@MainActor
@Observable
public final class AppSettings {
    public enum Key {
        public static let appearance = "navigator.appearance"
        public static let hapticsEnabled = "navigator.haptics.enabled"
        public static let liquidGlassEnabled = "navigator.liquidGlass.enabled"
        public static let askNavigatorEnabled = "navigator.askNavigator.enabled"
        public static let subtitleSize = "navigator.subtitles.size"
        public static let subtitleColor = "navigator.subtitles.color"
        public static let subtitleOutline = "navigator.subtitles.outline"
    }

    /// System, light or dark. The default follows the system.
    public var appearance: AppearancePreference {
        didSet { defaults.set(appearance.rawValue, forKey: Key.appearance) }
    }

    /// When off, the app triggers no haptics at all. On by default.
    public var hapticsEnabled: Bool {
        didSet { defaults.set(hapticsEnabled, forKey: Key.hapticsEnabled) }
    }

    /// When off, glass surfaces use their solid fallback even where the
    /// system offers Liquid Glass. On by default. Reduce Transparency still
    /// wins when this is on; see `LiquidGlassPolicy`.
    public var liquidGlassEnabled: Bool {
        didSet { defaults.set(liquidGlassEnabled, forKey: Key.liquidGlassEnabled) }
    }

    /// When off, the ship leaves the tab bar and Ask Navigator cannot be
    /// opened. On by default.
    public var askNavigatorEnabled: Bool {
        didSet { defaults.set(askNavigatorEnabled, forKey: Key.askNavigatorEnabled) }
    }

    /// Text subtitle size. Standard by default.
    public var subtitleSize: SubtitleSize {
        didSet { defaults.set(subtitleSize.rawValue, forKey: Key.subtitleSize) }
    }

    /// Text subtitle color. White by default.
    public var subtitleColor: SubtitleColor {
        didSet { defaults.set(subtitleColor.rawValue, forKey: Key.subtitleColor) }
    }

    /// The black outline around text subtitles. Thin by default.
    public var subtitleOutline: SubtitleOutline {
        didSet { defaults.set(subtitleOutline.rawValue, forKey: Key.subtitleOutline) }
    }

    /// Whether the subtitle appearance differs from the defaults, for the
    /// Reset button.
    public var subtitleAppearanceIsDefault: Bool {
        subtitleSize == .standard && subtitleColor == .white && subtitleOutline == .thin
    }

    public func resetSubtitleAppearance() {
        subtitleSize = .standard
        subtitleColor = .white
        subtitleOutline = .thin
    }

    @ObservationIgnored private let defaults: UserDefaults

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        appearance = defaults.string(forKey: Key.appearance).flatMap(AppearancePreference.init(rawValue:)) ?? .system
        hapticsEnabled = defaults.object(forKey: Key.hapticsEnabled) as? Bool ?? true
        liquidGlassEnabled = defaults.object(forKey: Key.liquidGlassEnabled) as? Bool ?? true
        askNavigatorEnabled = defaults.object(forKey: Key.askNavigatorEnabled) as? Bool ?? true
        subtitleSize = defaults.string(forKey: Key.subtitleSize).flatMap(SubtitleSize.init(rawValue:)) ?? .standard
        subtitleColor = defaults.string(forKey: Key.subtitleColor).flatMap(SubtitleColor.init(rawValue:)) ?? .white
        subtitleOutline = defaults.string(forKey: Key.subtitleOutline).flatMap(SubtitleOutline.init(rawValue:)) ?? .thin
    }
}

/// Decides between native Liquid Glass and the solid fallback, as the mobile
/// app's `liquid-glass-preference.ts` does.
public enum LiquidGlassPolicy {
    /// Native glass needs a system that draws it, Reduce Transparency off,
    /// and the app setting on.
    public static func usesNativeGlass(systemSupportsGlass: Bool, reduceTransparency: Bool, enabledInSettings: Bool) -> Bool {
        systemSupportsGlass && !reduceTransparency && enabledInSettings
    }
}
