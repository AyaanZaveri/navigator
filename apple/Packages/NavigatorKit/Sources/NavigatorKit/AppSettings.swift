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

    @ObservationIgnored private let defaults: UserDefaults

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        appearance = defaults.string(forKey: Key.appearance).flatMap(AppearancePreference.init(rawValue:)) ?? .system
        hapticsEnabled = defaults.object(forKey: Key.hapticsEnabled) as? Bool ?? true
        liquidGlassEnabled = defaults.object(forKey: Key.liquidGlassEnabled) as? Bool ?? true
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
