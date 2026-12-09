import NavigatorKit
import SwiftUI

@main
struct NavigatorApp: App {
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
    var request: MediaItem?

    func play(_ item: MediaItem) {
        request = item
    }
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
        .fullScreenCover(item: $playback.request) { item in
            PlayerView(item: item)
        }
    }
}
