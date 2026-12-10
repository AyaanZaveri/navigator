import NavigatorPlayer
import SwiftUI

/// Shown until the first frame: the title's backdrop, its wordmark held
/// still, and one indeterminate bar under it.
///
/// One thing moves. The wordmark used to breathe and carry a sheen while
/// the bar swept on its own clock, three loops that drifted in and out of
/// step. Now the bar alone says "working", so the wait reads calm and the
/// logo reads as the title, not as a loader.
struct PlayerLoadingView: View {
    let metadata: PlayerMetadata
    /// False once the first frame shows. The loop pauses after the view
    /// has faded out, because the view stays in the tree (at zero opacity)
    /// through playback.
    var active = true

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var logo: UIImage?
    @State private var logoFailed = false
    @State private var revealed = false
    @State private var showsBar = false
    /// Trails `active`, so the bar keeps its stride while the view fades
    /// instead of freezing mid-sweep as the picture appears.
    @State private var running: Bool

    init(metadata: PlayerMetadata, active: Bool = true) {
        self.metadata = metadata
        self.active = active
        _running = State(initialValue: active)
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
                VStack(spacing: 28) {
                    wordmark(slot: CGSize(width: slot.width, height: slot.height))
                        // Fades in from 97% once there is something to show.
                        .opacity(revealed ? 1 : 0)
                        .scaleEffect(revealed || reduceMotion ? 1 : 0.97)
                    LoadingBar(width: min(max(shortSide * 0.3, 112), 160), reduceMotion: reduceMotion, active: running)
                        .opacity(showsBar ? 1 : 0)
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
        // A load that ends quickly never flashes the bar.
        .task {
            try? await Task.sleep(for: .milliseconds(400))
            withAnimation(.easeOut(duration: 0.3)) { showsBar = true }
        }
        .task(id: active) {
            guard !active else {
                running = true
                return
            }
            // Longer than the player's fade out.
            guard (try? await Task.sleep(for: .milliseconds(500))) != nil else { return }
            running = false
        }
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

/// A 3-point track with one segment that travels left to right every 1.3
/// seconds and never stops. Its front leads on an ease-out and its back
/// follows on an ease-in, so the segment stretches across the middle and
/// shrinks into each end: a steady flow with no dwell at the edges, which
/// would read as a stall. With Reduce Motion the track's fill pulses
/// instead. Clock-driven, so it pauses with the loading view.
private struct LoadingBar: View {
    let width: CGFloat
    let reduceMotion: Bool
    var active = true

    static let period = 1.3
    /// The front pulls away early and eases into the far end.
    static let head = UnitCurve.bezier(startControlPoint: UnitPoint(x: 0.25, y: 0.1), endControlPoint: UnitPoint(x: 0.25, y: 1))
    /// The back holds, then catches up. The pair mirror each other, so the
    /// segment peaks at 60% of the track halfway through and a sliver shows
    /// near each end instead of an empty track.
    static let tail = UnitCurve.bezier(startControlPoint: UnitPoint(x: 0.75, y: 0), endControlPoint: UnitPoint(x: 0.75, y: 0.9))

    var body: some View {
        TimelineView(.animation(paused: !active)) { context in
            let time = context.date.timeIntervalSinceReferenceDate
            Capsule()
                .fill(Color.white.opacity(0.2))
                .frame(width: width, height: 3)
                .overlay(alignment: .leading) {
                    if reduceMotion {
                        let wave = (1 - cos(time.truncatingRemainder(dividingBy: 2.4) / 2.4 * 2 * .pi)) / 2
                        Capsule().fill(Color.white.opacity(0.6)).opacity(0.35 + 0.5 * wave)
                    } else {
                        let phase = time.truncatingRemainder(dividingBy: Self.period) / Self.period
                        let front = Self.head.value(at: phase) * width
                        let back = Self.tail.value(at: phase) * width
                        Capsule()
                            .fill(Color.white.opacity(0.9))
                            .frame(width: max(0, front - back))
                            .offset(x: back)
                    }
                }
                .clipShape(Capsule())
        }
    }
}
