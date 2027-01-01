import NavigatorKit
import SwiftUI

// parity: settings.liquid-glass
@main
struct NavigatorApp: App {
    @UIApplicationDelegateAdaptor(NavigatorAppDelegate.self) private var appDelegate
    @State private var model: AppModel
    @State private var settings: AppSettings
    @State private var haptics: HapticsService
    @State private var playback: PlaybackController
    @State private var router: AppRouter
    @State private var seerr = SeerrAccount()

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
        #if DEBUG
        // The synthetic download-lab app must not read or change the real
        // account's Keychain entry, even on a simulator that shares it.
        let keychain = DownloadLab.isEnabled ? KeychainStore(service: "app.navigator.apple.session.download-fixture") : KeychainStore()
        _model = State(initialValue: AppModel(keychain: keychain, clientInfo: info))
        #else
        _model = State(initialValue: AppModel(clientInfo: info))
        #endif
        _model.wrappedValue.channelSource = settings.channelLogoSource
        _settings = State(initialValue: settings)
        let haptics = HapticsService(settings: settings)
        _haptics = State(initialValue: haptics)
        PlayerHaptics.service = haptics
        _playback = State(initialValue: playback)
        _router = State(initialValue: AppRouter(playback: playback))
        #if os(iOS)
        BarAppearance.apply()
        #endif
        #if DEBUG && os(iOS)
        if DownloadDemo.isEnabled { DownloadManager.shared.showPreview(DownloadDemo.samples) }
        #endif
        #if os(iOS)
        // here and not in a view: iOS can launch the app with no screen when downloads end.
        DownloadActivityController.shared.start(model: _model.wrappedValue)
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
                .environment(seerr)
                #if os(iOS)
                .environment(DownloadManager.shared)
                #endif
                .preferredColorScheme(settings.appearance.colorScheme)
                // titles outside the library come from a connected seerr
                .onChange(of: seerr.session, initial: true) { _, session in model.metadataSettings.useSeerr(session) }
        }
    }
}

#if DEBUG
/// The lab accepts only the synthetic loopback server, using its own
/// Keychain entry. A normal Navigator bundle cannot enable this path.
private enum DownloadLab {
    static var isEnabled: Bool {
        Bundle.main.bundleIdentifier == "app.navigator.apple.downloadlab" &&
            UserDefaults.standard.bool(forKey: "NavigatorDownloadFixture")
    }

    @MainActor
    static func signInIfNeeded(_ model: AppModel) async {
        guard isEnabled, model.service == nil,
              let address = UserDefaults.standard.string(forKey: "NavigatorDownloadFixtureURL"),
              let url = URLComponents(string: address),
              url.scheme == "http", url.host == "127.0.0.1",
              url.port != nil, url.user == nil, url.password == nil,
              url.query == nil, url.fragment == nil else { return }
        try? await model.signIn(address: address, username: "fixture", password: "")
    }
}
#endif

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
    var downloadID: UUID? = nil

    var id: String {
        if let downloadID { return "download/\(downloadID.uuidString)" }
        return "\(item.id)/\(mediaSourceID ?? "")"
    }
}

#if os(iOS)
extension PlaybackRequest {
    /// A saved file with its saved backdrop and logo, as the title page shows them.
    @MainActor
    init(download record: DownloadRecord) {
        let downloads = DownloadManager.shared
        let backdrop = downloads.artworkURL(for: record.id, kind: .backdrop)
            ?? downloads.artworkURL(for: record.id, kind: .still)
            ?? downloads.artworkURL(for: record.id)
        let logo = downloads.artworkURL(for: record.id, kind: .logo)
        self.init(item: record.item, mediaSourceID: record.mediaSourceID,
                  artwork: backdrop.map { PlayerArtwork(backdrop: $0, logo: logo) }, downloadID: record.id)
    }
}

/// What the live player opens: a channel and the list it came from.
struct LiveRequest: Identifiable, Hashable {
    let channel: LiveChannel
    let lineup: [LiveChannel]

    var id: String { channel.id }
}
#endif

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(AppSettings.self) private var settings
    @Environment(PlaybackController.self) private var playback
    @Environment(AppRouter.self) private var router
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.scenePhase) private var scenePhase

    #if os(iOS)
    /// Files that iOS stopped go on, and downloads get the facts and pictures they do not have.
    private func continueDownloads() async {
        await DownloadManager.shared.resumeInterrupted(service: model.service)
        DownloadDetailsLoader.shared.fill(model)
    }
    #endif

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
        #if os(iOS)
        // the launch mark opens into the app once there is content behind it.
        .overlay { SplashReveal(ready: model.phase != .launching) }
        #endif
        .font(TypeRole.body.font)
        .environment(\.usesLiquidGlass, LiquidGlassPolicy.usesNativeGlass(
            systemSupportsGlass: LiquidGlass.isSupported,
            reduceTransparency: reduceTransparency,
            enabledInSettings: settings.liquidGlassEnabled
        ))
        .task {
            model.restore()
            #if DEBUG
            await DownloadLab.signInIfNeeded(model)
            #endif
            #if os(iOS)
            DownloadManager.shared.activate(account: model.service?.downloadAccount)
            DownloadProgressSync.shared.flush(service: model.service, manager: DownloadManager.shared)
            await continueDownloads()
            #endif
        }
        #if os(iOS)
        .onChange(of: model.service?.downloadAccount) { previous, account in
            DownloadManager.shared.activate(account: account)
            DownloadProgressSync.shared.flush(service: model.service, manager: DownloadManager.shared)
            if previous != account, playback.request?.downloadID != nil {
                playback.request = nil
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                model.liveTV?.prepareTennisArtwork()
                DownloadProgressSync.shared.flush(service: model.service, manager: DownloadManager.shared)
                Task { await continueDownloads() }
            }
        }
        // downloads show the metadata source you chose, as every other page does
        .onChange(of: model.metadataSettings.titleRevision) { DownloadDetailsLoader.shared.fill(model) }
        // the first try could not reach the server
        .onChange(of: DownloadManager.shared.networkWait == nil) { _, hasNetwork in
            guard hasNetwork, scenePhase == .active else { return }
            Task { await continueDownloads() }
        }
        #endif
        .onChange(of: settings.channelLogoSource) { _, source in model.channelSource = source }
        .onChange(of: model.phase) { _, phase in
            guard phase == .signedOut else { return }
            #if os(tvOS)
            router.reset()
            #else
            // stays on the current tab and returns to its root, which
            // offers sign-in; the pushed settings page closes with the rest.
            for tab in AppTab.allCases { router.popToRoot(tab) }
            #endif
        }
        #if os(iOS)
        // the downloads live activity opens the list it describes.
        .onOpenURL { url in
            guard url == DownloadActivityAttributes.link else { return }
            router.popToRoot(.downloads)
            router.tab = .downloads
        }
        #endif
        .modifier(PlayerLaunchHook())
        .fullScreenCover(item: $playback.request) { request in
            PlayerScreen(request: request)
        }
        #if os(iOS)
        .fullScreenCover(item: $playback.live) { request in
            LivePlayerScreen(request: request)
        }
        #endif
    }
}
