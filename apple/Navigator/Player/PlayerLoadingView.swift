import NavigatorPlayer
import SwiftUI

/// Shown until the first frame: the title's backdrop, its wordmark breathing
/// slowly, and an indeterminate bar. Ported from `PlayerLoadingArtwork` in
/// `mobile/components/playback/player-overlay.tsx`.
struct PlayerLoadingView: View {
    let metadata: PlayerMetadata

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var logo: UIImage?
    @State private var logoFailed = false

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            let slot = PlayerLayoutMetrics.loadingWordmarkSlot(width: size.width, height: size.height)
            let shortSide = min(size.width, size.height)
            ZStack {
                Color.black
                if let artwork = metadata.artwork ?? metadata.fallbackArtwork {
                    ArtworkImage(url: artwork, placeholder: .black)
                        .frame(width: size.width, height: size.height)
                        .clipped()
                        .opacity(0.72)
                }
                Color.black.opacity(0.28)
                VStack(spacing: 24) {
                    wordmark(slot: CGSize(width: slot.width, height: slot.height))
                        .modifier(Breathe(reduceMotion: reduceMotion))
                    LoadingBar(width: min(shortSide * 0.36, 180), reduceMotion: reduceMotion)
                }
            }
            .frame(width: size.width, height: size.height)
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading video")
        .accessibilityAddTraits(.updatesFrequently)
        .accessibilityIdentifier("player-loading")
        .task(id: metadata.logo) {
            guard let url = metadata.logo else { return }
            let loaded = await ImagePipeline.shared.image(for: url)
            logo = loaded
            logoFailed = loaded == nil
        }
    }

    @ViewBuilder private func wordmark(slot: CGSize) -> some View {
        if let logo {
            Image(uiImage: logo)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .frame(maxWidth: slot.width, maxHeight: slot.height)
        } else if metadata.logo == nil || logoFailed {
            Text(metadata.title)
                .playerFont(.loadingTitle)
                .foregroundStyle(.white)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .padding(.horizontal, 24)
        } else {
            Color.clear.frame(width: slot.width * 0.6, height: slot.height)
        }
    }
}

/// A slow breathe that does not follow stream progress: opacity 0.72 to 0.95
/// and scale 0.985 to 1.015 over 2.88 seconds; opacity only with Reduce Motion.
private struct Breathe: ViewModifier {
    let reduceMotion: Bool
    @State private var phase = false

    func body(content: Content) -> some View {
        content
            .opacity(reduceMotion ? (phase ? 0.95 : 0.8) : (phase ? 0.95 : 0.72))
            .scaleEffect(reduceMotion ? 1 : (phase ? 1.015 : 0.985))
            .onAppear {
                withAnimation(.easeInOut(duration: reduceMotion ? 2.4 : 1.44).repeatForever(autoreverses: true)) {
                    phase = true
                }
            }
    }
}

/// A 3-point track with a 40% segment sweeping across it every 1.4 seconds.
private struct LoadingBar: View {
    let width: CGFloat
    let reduceMotion: Bool
    @State private var sweep = false

    var body: some View {
        Capsule()
            .fill(Color.white.opacity(0.18))
            .frame(width: width, height: 3)
            .overlay(alignment: .leading) {
                if reduceMotion {
                    Capsule().fill(Color.white.opacity(0.6)).opacity(sweep ? 0.85 : 0.35)
                } else {
                    Capsule()
                        .fill(Color.white.opacity(0.85))
                        .frame(width: width * 0.4)
                        .offset(x: sweep ? width * 0.4 * 2.5 : -width * 0.4)
                }
            }
            .clipShape(Capsule())
            .onAppear {
                let animation: Animation = reduceMotion
                    ? .easeInOut(duration: 1.2).repeatForever(autoreverses: true)
                    : .easeInOut(duration: 1.4).repeatForever(autoreverses: false)
                withAnimation(animation) { sweep = true }
            }
    }
}
