import NavigatorKit
import SwiftUI
import UIKit

/// A title's logo, fitted to a reserved slot by its visible ink rather than
/// its transparent canvas (`mobile/components/media/title-wordmark.tsx`).
///
/// - The slot keeps its size while the logo loads, so nothing below it moves.
/// - A logo that was not in memory when the view appeared fades in over
///   300 ms, even on a disk hit. Reduce Motion skips the fade.
/// - In light mode, over the white wash, a pale colorless logo (white, gray,
///   cream) draws inverted in near-black ink, and a pale colored logo keeps
///   its hue but is darkened until its highlights stand off the wash. See `Wordmark.treatment(_:light:)`.
/// - The title text shows only when there is no logo or every load failed.
///   With `waitsForLogo`, a missing URL shows nothing until the caller knows
///   no logo is coming, so the text never flashes before a late logo.
/// - VoiceOver reads it as one heading with the title's name.
struct TitleWordmark: View {
    let url: URL?
    let title: String
    /// True while a logo URL may still arrive (the details are loading).
    var waitsForLogo = false
    let slot: CGSize
    /// Where the visible ink sits in the slot. `.bottomLeading` on wide
    /// layouts, `.bottom` when centered.
    var alignment: UnitPoint = .bottom
    /// The widest the whole image may draw, usually the copy column. Thin
    /// edge details past the slot stay on screen.
    var canvasWidth: CGFloat?
    var fallbackRole: TypeRole = .wordmarkFallback
    var fallbackColor: Color = Palette.OnArtwork.title

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var loaded: Loaded?
    @State private var failed = false
    @State private var visible: Bool

    private struct Loaded {
        let image: UIImage
        let analysis: WordmarkAnalysis?
    }

    init(
        url: URL?,
        title: String,
        waitsForLogo: Bool = false,
        slot: CGSize,
        alignment: UnitPoint = .bottom,
        canvasWidth: CGFloat? = nil,
        fallbackRole: TypeRole = .wordmarkFallback,
        fallbackColor: Color = Palette.OnArtwork.title
    ) {
        self.url = url
        self.title = title
        self.waitsForLogo = waitsForLogo
        self.slot = slot
        self.alignment = alignment
        self.canvasWidth = canvasWidth
        self.fallbackRole = fallbackRole
        self.fallbackColor = fallbackColor
        // A logo already decoded in memory draws on the first frame with no
        // fade, as when returning to a title.
        let seeded = url.flatMap { url in
            ImagePipeline.shared.cached(url).map { Loaded(image: $0, analysis: ImagePipeline.shared.cachedWordmark(url)) }
        }
        _loaded = State(initialValue: seeded)
        _visible = State(initialValue: seeded != nil || (url == nil && !waitsForLogo))
    }

    var body: some View {
        Color.clear
            .frame(width: max(0, slot.width), height: max(0, slot.height))
            .overlay(alignment: .topLeading) {
                if let loaded {
                    logo(loaded)
                } else if failed || (url == nil && !waitsForLogo) {
                    fallback
                }
            }
            .opacity(visible ? 1 : 0)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(title)
            .accessibilityAddTraits(.isHeader)
            .task(id: url) { await load() }
            .onChange(of: waitsForLogo) {
                // The details came without a logo: show the title text.
                if !waitsForLogo, url == nil { reveal() }
            }
    }

    private func logo(_ loaded: Loaded) -> some View {
        let size = loaded.image.size
        let aspect = loaded.analysis?.aspect ?? (size.height > 0 ? size.width / size.height : 1)
        let frame = Wordmark.fit(
            slot: slot,
            aspect: aspect,
            bounds: loaded.analysis?.bounds ?? .full,
            alignment: CGPoint(x: alignment.x, y: alignment.y),
            canvasWidth: canvasWidth.map(Double.init)
        )
        return Image(uiImage: loaded.image)
            .resizable()
            .interpolation(.high)
            .modifier(WordmarkTreatment(treatment: Wordmark.treatment(loaded.analysis, light: colorScheme == .light)))
            .frame(width: frame.width, height: frame.height)
            .offset(x: frame.minX, y: frame.minY)
    }

    private var fallback: some View {
        Text(title)
            .navigatorFont(fallbackRole)
            .foregroundStyle(fallbackColor)
            .multilineTextAlignment(alignment.x < 0.25 ? .leading : alignment.x > 0.75 ? .trailing : .center)
            .lineLimit(2)
            .minimumScaleFactor(0.6)
            .frame(width: max(0, slot.width), height: max(0, slot.height), alignment: Alignment(horizontal: alignment.x < 0.25 ? .leading : alignment.x > 0.75 ? .trailing : .center, vertical: alignment.y > 0.75 ? .bottom : alignment.y < 0.25 ? .top : .center))
    }

    private func load() async {
        guard let url else {
            failed = true
            if !waitsForLogo { visible = true }
            return
        }
        // A new URL for the same title (a sharper size, a refreshed logo)
        // keeps the current mark until the replacement is ready.
        var attempt = 0
        while !Task.isCancelled {
            if let image = await ImagePipeline.shared.image(for: url) {
                let analysis = await ImagePipeline.shared.wordmark(for: url)
                guard !Task.isCancelled else { return }
                loaded = Loaded(image: image, analysis: analysis)
                failed = false
                reveal()
                return
            }
            guard loaded == nil else { return }
            failed = true
            reveal()
            guard let delay = ArtworkRetry.delay(attempt: attempt, identity: url.absoluteString) else { return }
            attempt += 1
            try? await Task.sleep(for: delay)
        }
    }

    private func reveal() {
        guard !visible else { return }
        withAnimation(reduceMotion ? nil : Motion.reveal) { visible = true }
    }
}

/// Draws a logo the way `Wordmark.treatment(_:light:)` decides for light mode.
private struct WordmarkTreatment: ViewModifier {
    let treatment: Wordmark.Treatment

    func body(content: Content) -> some View {
        switch treatment {
        case .none:
            content
        case .ink:
            // Gray first so a cream tint does not invert to blue, then invert
            // the lightness: white ink becomes black and keeps its alpha.
            content
                .saturation(0)
                .colorInvert()
        case let .tone(darken, contour):
            // Multiplying by a gray scales the colors and keeps their hue. The
            // gray is sRGB-encoded, so its square-ish power is the luminance
            // factor. Darker colors read duller, so saturation comes back up
            // in step. Then a tight edge for the letter shapes.
            content
                .colorMultiply(Color(white: pow(darken, 1 / 2.2)))
                .saturation(1 + (1 - darken) * 0.5)
                .shadow(color: Palette.wordmarkOutline.opacity(contour), radius: 0.8)
        }
    }
}
