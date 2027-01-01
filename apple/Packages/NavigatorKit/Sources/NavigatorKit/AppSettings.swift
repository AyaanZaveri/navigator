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
        public static let channelLogoSource = "navigator.liveTV.channelLogos"
        public static let showsLeagueGames = "navigator.search.leagueGames"
        public static let checksLiveVersions = "navigator.liveTV.checkVersions"
        public static let liveSubtitlesEnabled = "navigator.liveTV.subtitles"
        public static let subtitleSize = "navigator.subtitles.size"
        public static let subtitleColor = "navigator.subtitles.color"
        public static let subtitleOutline = "navigator.subtitles.outline"
        public static let subtitleBackground = "navigator.subtitles.background"
        public static let secondarySubtitlePlacement = "navigator.subtitles.secondaryPlacement"
        public static let secondarySubtitleSize = "navigator.subtitles.secondarySize"
        public static let secondarySubtitleOpacity = "navigator.subtitles.secondaryOpacity"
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

    /// Shows Ask Navigator in the tab bar. On by default.
    public var askNavigatorEnabled: Bool {
        didSet { defaults.set(askNavigatorEnabled, forKey: Key.askNavigatorEnabled) }
    }

    // parity: settings.channel-logos
    /// Where channel names, logos and guide data come from. Automatic by default.
    public var channelLogoSource: ChannelLogoSource {
        didSet { defaults.set(channelLogoSource.rawValue, forKey: Key.channelLogoSource) }
    }

    private func searchModeKey(_ session: StoredSession?) -> String {
        guard let session else { return "navigator.search.mode.guest" }
        return "navigator.search.mode.\(session.server.absoluteString)|\(session.userID)"
    }

    public func searchMode(for session: StoredSession?) -> SearchMode {
        guard let data = defaults.data(forKey: searchModeKey(session)),
              let mode = try? JSONDecoder().decode(SearchMode.self, from: data) else { return SearchMode() }
        return mode
    }

    public func setSearchMode(_ mode: SearchMode, for session: StoredSession?) {
        guard let data = try? JSONEncoder().encode(mode) else { return }
        defaults.set(data, forKey: searchModeKey(session))
    }

    // parity: settings.league-games
    /// Whether a search for a sport or league shows its games first. On by default.
    public var showsLeagueGames: Bool {
        didSet { defaults.set(showsLeagueGames, forKey: Key.showsLeagueGames) }
    }

    // parity: settings.version-checks
    /// Whether Live TV opens a channel's other versions by itself to learn their pictures. On by default.
    public var checksLiveVersions: Bool {
        didSet { defaults.set(checksLiveVersions, forKey: Key.checksLiveVersions) }
    }

    /// Subtitles on TV channels. The last choice in the player holds for every channel.
    public var liveSubtitlesEnabled: Bool {
        didSet { defaults.set(liveSubtitlesEnabled, forKey: Key.liveSubtitlesEnabled) }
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

    /// The box behind text subtitles. None by default.
    public var subtitleBackground: SubtitleBackground {
        didSet { defaults.set(subtitleBackground.rawValue, forKey: Key.subtitleBackground) }
    }

    // parity: player.subtitle-secondary
    /// Where the second subtitle track sits. Top of the picture by default.
    public var secondarySubtitlePlacement: SecondarySubtitlePlacement {
        didSet { defaults.set(secondarySubtitlePlacement.rawValue, forKey: Key.secondarySubtitlePlacement) }
    }

    /// The second track's size, from the same choices as the main one. Small
    /// by default, so a translation reads as the lesser line.
    public var secondarySubtitleSize: SubtitleSize {
        didSet { defaults.set(secondarySubtitleSize.rawValue, forKey: Key.secondarySubtitleSize) }
    }

    /// The second track's opacity in percent, 30 to 100 in steps of 10. 80 by
    /// default. Color, weight and outline follow the main subtitles.
    public var secondarySubtitleOpacity: Int {
        didSet {
            // a bad value would persist and dim the text past reading
            let clamped = SecondarySubtitleOpacity.clamp(secondarySubtitleOpacity)
            if clamped != secondarySubtitleOpacity { secondarySubtitleOpacity = clamped }
            defaults.set(clamped, forKey: Key.secondarySubtitleOpacity)
        }
    }

    /// Whether the subtitle appearance differs from the defaults, for the
    /// Reset button. The second-track settings count too.
    public var subtitleAppearanceIsDefault: Bool {
        subtitleSize == .standard && subtitleColor == .white && subtitleOutline == .thin
            && subtitleBackground == .none
            && secondarySubtitlePlacement == .top && secondarySubtitleSize == .small
            && secondarySubtitleOpacity == SecondarySubtitleOpacity.standard
    }

    public func resetSubtitleAppearance() {
        subtitleSize = .standard
        subtitleColor = .white
        subtitleOutline = .thin
        subtitleBackground = .none
        secondarySubtitlePlacement = .top
        secondarySubtitleSize = .small
        secondarySubtitleOpacity = SecondarySubtitleOpacity.standard
    }

    @ObservationIgnored private let defaults: UserDefaults

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        appearance = defaults.string(forKey: Key.appearance).flatMap(AppearancePreference.init(rawValue:)) ?? .system
        hapticsEnabled = defaults.object(forKey: Key.hapticsEnabled) as? Bool ?? true
        liquidGlassEnabled = defaults.object(forKey: Key.liquidGlassEnabled) as? Bool ?? true
        askNavigatorEnabled = defaults.object(forKey: Key.askNavigatorEnabled) as? Bool ?? true
        channelLogoSource = defaults.string(forKey: Key.channelLogoSource).flatMap(ChannelLogoSource.init(rawValue:)) ?? .automatic
        showsLeagueGames = defaults.object(forKey: Key.showsLeagueGames) as? Bool ?? true
        checksLiveVersions = defaults.object(forKey: Key.checksLiveVersions) as? Bool ?? true
        liveSubtitlesEnabled = defaults.object(forKey: Key.liveSubtitlesEnabled) as? Bool ?? false
        subtitleSize = defaults.string(forKey: Key.subtitleSize).flatMap(SubtitleSize.init(rawValue:)) ?? .standard
        subtitleColor = defaults.string(forKey: Key.subtitleColor).flatMap(SubtitleColor.init(rawValue:)) ?? .white
        subtitleOutline = defaults.string(forKey: Key.subtitleOutline).flatMap(SubtitleOutline.init(rawValue:)) ?? .thin
        subtitleBackground = defaults.string(forKey: Key.subtitleBackground).flatMap(SubtitleBackground.init(rawValue:)) ?? .none
        secondarySubtitlePlacement = defaults.string(forKey: Key.secondarySubtitlePlacement).flatMap(SecondarySubtitlePlacement.init(rawValue:)) ?? .top
        secondarySubtitleSize = defaults.string(forKey: Key.secondarySubtitleSize).flatMap(SubtitleSize.init(rawValue:)) ?? .small
        secondarySubtitleOpacity = (defaults.object(forKey: Key.secondarySubtitleOpacity) as? Int).map(SecondarySubtitleOpacity.clamp) ?? SecondarySubtitleOpacity.standard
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
