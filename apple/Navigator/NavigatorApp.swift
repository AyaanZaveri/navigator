import NavigatorKit
import SwiftUI

@main
struct NavigatorApp: App {
    @UIApplicationDelegateAdaptor(NavigatorAppDelegate.self) private var appDelegate
    @State private var model: AppModel
    @State private var settings: AppSettings
    @State private var haptics: HapticsService
    @State private var playback: PlaybackController
    @State private var router: AppRouter

    init() {
        // Artwork is fetched once per size and reused across launches.
        URLCache.shared = URLCache(memoryCapacity: 64 << 20, diskCapacity: 512 << 20)
        let info = JellyfinService.ClientInfo(
            name: "Navigator",
            version: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.1.0",
            deviceName: UIDevice.current.name
        )
        let settings = AppSettings()
        let playback = PlaybackController()
        _model = State(initialValue: AppModel(clientInfo: info))
        _settings = State(initialValue: settings)
        _haptics = State(initialValue: HapticsService(settings: settings))
        _playback = State(initialValue: playback)
        _router = State(initialValue: AppRouter(playback: playback))
        #if os(iOS)
        BarAppearance.apply()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(model.metadataSettings)
                .environment(model.playbackPreferences)
                .environment(settings)
                .environment(haptics)
                .environment(playback)
                .environment(router)
                .preferredColorScheme(settings.appearance.colorScheme)
        }
    }
}

extension AppearancePreference {
    /// `nil` follows the system.
    var colorScheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }
}

/// What the player opens: an item and, optionally, one of its versions
/// and the catalog artwork to show while it loads.
struct PlaybackRequest: Identifiable, Hashable {
    let item: MediaItem
    let mediaSourceID: String?
    var artwork: PlayerArtwork?

    var id: String { "\(item.id)/\(mediaSourceID ?? "")" }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(AppSettings.self) private var settings
    @Environment(PlaybackController.self) private var playback
    @Environment(AppRouter.self) private var router
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency

    var body: some View {
        @Bindable var playback = playback
        Group {
            switch model.phase {
            case .launching:
                Palette.background.ignoresSafeArea()
            case .signedOut, .signedIn:
                #if os(tvOS)
                if model.phase == .signedOut {
                    SignInView()
                } else {
                    MainTabView()
                }
                #else
                MainTabView()
                #endif
            }
        }
        .background(Palette.background)
        .font(TypeRole.body.font)
        .environment(\.usesLiquidGlass, LiquidGlassPolicy.usesNativeGlass(
            systemSupportsGlass: LiquidGlass.isSupported,
            reduceTransparency: reduceTransparency,
            enabledInSettings: settings.liquidGlassEnabled
        ))
        .task { model.restore() }
        .onChange(of: model.phase) { _, phase in
            guard phase == .signedOut else { return }
            #if os(tvOS)
            router.reset()
            #else
            // Mobile stays on the current tab (Settings, where Sign out is)
            // and shows its sign-in form there.
            for tab in AppTab.allCases { router.popToRoot(tab) }
            #endif
        }
        .modifier(PlayerLaunchHook())
        .fullScreenCover(item: $playback.request) { request in
            PlayerScreen(request: request)
        }
    }
}
