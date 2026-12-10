import NavigatorPlayer
import SwiftUI

/// Shown until the first frame: the title's backdrop, its wordmark breathing
/// slowly under a light sheen, and an indeterminate bar. Ported from
/// `PlayerLoadingArtwork` in `mobile/components/playback/player-overlay.tsx`
/// and the web's `PlayerLoadingWordmark`.
struct PlayerLoadingView: View {
    let metadata: PlayerMetadata
    /// False once the first frame shows. The loops pause, because the view
    /// stays in the tree (at zero opacity) through playback.
    var active = true

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var logo: UIImage?
    @State private var logoFailed = false
    @State private var revealed = false

    init(metadata: PlayerMetadata, active: Bool = true) {
        self.metadata = metadata
        self.active = active
        // A wordmark the title page already drew shows on the first frame.
        let cached = metadata.logo.flatMap { ImagePipeline.shared.cached($0) }
        _logo = State(initialValue: cached)
    }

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
                        // Fades in from 97% once there is something to show.
                        .opacity(revealed ? 1 : 0)
                        .scaleEffect(revealed || reduceMotion ? 1 : 0.97)
                    LoadingBar(width: min(shortSide * 0.36, 180), reduceMotion: reduceMotion, active: active)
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
        .onAppear { if hasWordmark { reveal() } }
        .onChange(of: hasWordmark) { _, ready in if ready { reveal() } }
        .task(id: metadata.logo) {
            guard logo == nil, let url = metadata.logo else { return }
            let loaded = await ImagePipeline.shared.image(for: url)
            logo = loaded
            logoFailed = loaded == nil
        }
    }

    /// The logo has decoded, or the title text stands in for it.
    private var hasWordmark: Bool { logo != nil || metadata.logo == nil || logoFailed }

    private func reveal() {
        guard !revealed else { return }
        withAnimation(.easeOut(duration: 0.24)) { revealed = true }
    }

    @ViewBuilder private func wordmark(slot: CGSize) -> some View {
        if let logo {
            LoadingWordmark(image: logo, active: active, reduceMotion: reduceMotion)
                .frame(maxWidth: slot.width, maxHeight: slot.height)
        } else if metadata.logo == nil || logoFailed {
            Text(metadata.title)
                .playerFont(.loadingTitle)
                .foregroundStyle(.white)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .padding(.horizontal, 24)
                .modifier(Breathe(active: active, reduceMotion: reduceMotion))
        } else {
            Color.clear.frame(width: slot.width * 0.6, height: slot.height)
        }
    }
}

/// The logo breathing, with a highlight that sweeps across it inside its
/// own shape. The sweep is off with Reduce Motion, as on the web.
private struct LoadingWordmark: View {
    let image: UIImage
    let active: Bool
    let reduceMotion: Bool

    var body: some View {
        let logo = Image(uiImage: image).resizable().aspectRatio(contentMode: .fit)
        logo
            .overlay {
                if !reduceMotion {
                    Sheen(active: active).mask(logo)
                }
            }
            .modifier(Breathe(active: active, reduceMotion: reduceMotion))
    }
}

/// One loop of the web's `sweep` keyframes every 2.88 seconds: a 110-degree
/// band of white at 55% crosses the wordmark in the first 65% of the loop,
/// fading in to 0.65 and back out, then rests.
private struct Sheen: View {
    let active: Bool

    static let period = 2.88

    var body: some View {
        TimelineView(.animation(paused: !active)) { context in
            let phase = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: Self.period) / Self.period
            GeometryReader { proxy in
                let travel = min(phase / 0.65, 1)
                LinearGradient(
                    stops: [
                        .init(color: .clear, location: 0.35),
                        .init(color: .white.opacity(0.55), location: 0.5),
                        .init(color: .clear, location: 0.65),
                    ],
                    startPoint: UnitPoint(x: 0, y: 0.32),
                    endPoint: UnitPoint(x: 1, y: 0.68)
                )
                .opacity(Self.opacity(phase))
                .offset(x: (travel * 2 - 1) * proxy.size.width)
            }
        }
        .allowsHitTesting(false)
    }

    /// 0 to 0.65 over the first 15%, back to 0 by 65%, then 0.
    static func opacity(_ phase: Double) -> Double {
        if phase < 0.15 { return 0.65 * phase / 0.15 }
        if phase < 0.65 { return 0.65 * (1 - (phase - 0.15) / 0.5) }
        return 0
    }
}

/// A slow breathe that does not follow stream progress: opacity 0.72 to 0.95
/// and scale 0.985 to 1.015 and back every 2.88 seconds, eased in and out;
/// opacity 0.8 to 0.95 every 4.8 seconds with Reduce Motion. It follows the
/// clock instead of a repeating animation, so the presentation's own
/// transaction cannot stop it, and it pauses with the loading view.
private struct Breathe: ViewModifier {
    let active: Bool
    let reduceMotion: Bool

    func body(content: Content) -> some View {
        let period = reduceMotion ? 4.8 : 2.88
        TimelineView(.animation(paused: !active)) { context in
            let phase = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: period) / period
            // 0 at the start and end of the loop, 1 halfway, eased.
            let wave = (1 - cos(phase * 2 * .pi)) / 2
            content
                .opacity(reduceMotion ? 0.8 + 0.15 * wave : 0.72 + 0.23 * wave)
                .scaleEffect(reduceMotion ? 1 : 0.985 + 0.03 * wave)
        }
    }
}
/// A 3-point track with a 40% segment sweeping across it every 1.4 seconds,
/// or pulsing every 2.4 seconds with Reduce Motion. Clock-driven, like
/// `Breathe`, so it pauses with the loading view.
private struct LoadingBar: View {
    let width: CGFloat
    let reduceMotion: Bool
    var active = true

    var body: some View {
        TimelineView(.animation(paused: !active)) { context in
            let time = context.date.timeIntervalSinceReferenceDate
            Capsule()
                .fill(Color.white.opacity(0.18))
                .frame(width: width, height: 3)
                .overlay(alignment: .leading) {
                    if reduceMotion {
                        let wave = (1 - cos(time.truncatingRemainder(dividingBy: 2.4) / 2.4 * 2 * .pi)) / 2
                        Capsule().fill(Color.white.opacity(0.6)).opacity(0.35 + 0.5 * wave)
                    } else {
                        let progress = UnitCurve.easeInOut.value(at: time.truncatingRemainder(dividingBy: 1.4) / 1.4)
                        let segment = width * 0.4
                        Capsule()
                            .fill(Color.white.opacity(0.85))
                            .frame(width: segment)
                            .offset(x: -segment + progress * (segment * 2.5 + segment))
                    }
                }
                .clipShape(Capsule())
        }
    }
}
