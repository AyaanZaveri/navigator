import NavigatorKit
import SwiftUI

@main
struct NavigatorApp: App {
    @UIApplicationDelegateAdaptor(NavigatorAppDelegate.self) private var appDelegate
    @State private var model: AppModel
    @State private var playback = PlaybackController()

    init() {
        // Artwork is fetched once per size and reused across launches.
        URLCache.shared = URLCache(memoryCapacity: 64 << 20, diskCapacity: 512 << 20)
        let info = JellyfinService.ClientInfo(
            name: "Navigator",
            version: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.1.0",
            deviceName: UIDevice.current.name
        )
        _model = State(initialValue: AppModel(clientInfo: info))
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(playback)
                .preferredColorScheme(.dark)
        }
    }
}

/// Owns the full-screen player so any screen can start playback.
@MainActor
@Observable
final class PlaybackController {
    var request: PlaybackRequest?

    /// Plays an item. `mediaSourceID` picks one of its versions from
    /// `JellyfinService.mediaVersions(for:)`; nil plays the server's default.
    /// The player fades in over the app, as on mobile, instead of sliding up.
    func play(_ item: MediaItem, mediaSourceID: String? = nil) {
        var transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) { request = PlaybackRequest(item: item, mediaSourceID: mediaSourceID) }
    }
}

/// What the player opens: an item and, optionally, one of its versions.
struct PlaybackRequest: Identifiable, Hashable {
    let item: MediaItem
    let mediaSourceID: String?

    var id: String { "\(item.id)/\(mediaSourceID ?? "")" }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlaybackController.self) private var playback

    var body: some View {
        @Bindable var playback = playback
        Group {
            switch model.phase {
            case .launching:
                Color.black
            case .signedOut:
                SignInView()
            case .signedIn:
                NavigationStack {
                    HomeView()
                        .navigationDestination(for: MediaItem.self) { item in
                            TitleView(item: item)
                        }
                }
            }
        }
        .background(Color.black)
        .task { model.restore() }
        .modifier(PlayerLaunchHook())
        .fullScreenCover(item: $playback.request) { request in
            PlayerScreen(request: request)
        }
    }
}
