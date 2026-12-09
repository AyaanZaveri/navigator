import AVKit
import NavigatorKit
import SwiftUI

/// Full-screen AVPlayer. The system controller supplies transport controls,
/// and on Apple TV the Siri Remote scrubbing and info panel.
struct PlayerView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    let item: MediaItem

    @State private var player: AVPlayer?
    @State private var error: String?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let player {
                SystemPlayer(player: player)
                    .ignoresSafeArea()
                    .accessibilityIdentifier("player-video")
            } else if let error {
                VStack(spacing: 16) {
                    Text(error).multilineTextAlignment(.center)
                    Button("Close") { dismiss() }.pillButton()
                }
                .padding(32)
            } else {
                ProgressView().controlSize(.large)
            }
        }
        #if os(iOS)
        .overlay(alignment: .topLeading) {
            Button {
                dismiss()
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 17, weight: .semibold))
                    .frame(width: 44, height: 44)
                    .background(.ultraThinMaterial, in: Circle())
            }
            .padding(16)
            .accessibilityLabel("Close")
            .accessibilityIdentifier("player-close")
        }
        .statusBarHidden()
        #endif
        #if os(tvOS)
        .onExitCommand { dismiss() }
        #endif
        .task { await start() }
        .onDisappear { player?.pause() }
        // Keep the children's own identifiers (player-video, player-close).
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("player")
    }

    private func start() async {
        guard let service = model.service else { return }
        do {
            let source = try await service.playbackSource(for: item)
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
            let player = AVPlayer(url: source.url)
            if source.startSeconds > 5 {
                await player.seek(to: CMTime(seconds: source.startSeconds, preferredTimescale: 600))
            }
            player.play()
            self.player = player
        } catch {
            self.error = error.localizedDescription
        }
    }
}

private struct SystemPlayer: UIViewControllerRepresentable {
    let player: AVPlayer

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let controller = AVPlayerViewController()
        controller.player = player
        #if os(iOS)
        controller.allowsPictureInPicturePlayback = true
        #endif
        return controller
    }

    func updateUIViewController(_ controller: AVPlayerViewController, context: Context) {
        if controller.player !== player { controller.player = player }
    }
}
