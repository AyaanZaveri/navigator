import NavigatorKit
import SwiftUI
import UIKit

/// Server artwork that fills its frame on a muted surface.
///
/// - `sources` lists the preferred URL first, then fallbacks (a poster, then a
///   backdrop). The first source that loads wins.
/// - Cold images fade in over 300 ms with the shared ease-out curve. Memory
///   and disk hits appear at once. Reduce Motion skips the fade.
/// - When every source fails, it retries twice (after about 2 and 6 seconds,
///   spread by `identity`), as `mobile/lib/artwork-retry.ts` does, then shows
///   a Lucide film icon.
/// - `fallback` finds one more source once every listed one failed, such as
///   Seerr's poster for a title its own catalog has no poster for. Nothing
///   is asked while the listed sources work.
/// - A displayed image stays until its replacement has loaded.
struct ArtworkImage: View {
    let sources: [URL]
    var contentMode: ContentMode = .fill
    var placeholder: Color = Palette.muted
    var reveal = true
    /// Spreads retries so exhausted cards do not all retry at once.
    var identity: String?
    /// Shows a film icon when nothing loads. Off for full-bleed backdrops.
    var symbol = true
    /// For the backdrop of an open page: loads ahead of other artwork, and
    /// draws each source's lighter copy first (`ArtworkURL.preview`) when
    /// the full one is not on this device yet, then the full one over it.
    var previews = false
    /// Loads ahead of other artwork, without the lighter copy.
    var urgent = false

    private var onDisplay: ((URL?) -> Void)?
    private var fallback: (() async -> URL?)?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var image: UIImage?
    @State private var exhausted = false

    init(sources: [URL], contentMode: ContentMode = .fill, placeholder: Color = Palette.muted, reveal: Bool = true, identity: String? = nil, symbol: Bool = true, previews: Bool = false, urgent: Bool = false, onDisplay: ((URL?) -> Void)? = nil, fallback: (() async -> URL?)? = nil) {
        self.sources = sources
        self.contentMode = contentMode
        self.placeholder = placeholder
        self.reveal = reveal
        self.identity = identity
        self.symbol = symbol
        self.previews = previews
        self.urgent = urgent
        self.fallback = fallback
        self.onDisplay = onDisplay
        // Seed from memory so a re-created view draws its artwork on the
        // first frame. Later source changes load in `task(id:)`.
        _image = State(initialValue: sources.lazy.compactMap { url in
            ImagePipeline.shared.cached(url) ?? (previews ? ArtworkURL.preview(url).flatMap { ImagePipeline.shared.cached($0) } : nil)
        }.first)
    }

    init(url: URL?, contentMode: ContentMode = .fill, placeholder: Color = Palette.muted, reveal: Bool = true, identity: String? = nil, symbol: Bool = true) {
        self.init(sources: url.map { [$0] } ?? [], contentMode: contentMode, placeholder: placeholder, reveal: reveal, identity: identity, symbol: symbol)
    }

    var body: some View {
        placeholder
            .overlay {
                if let image {
                    Image(uiImage: image)
                        .resizable()
                        .aspectRatio(contentMode: contentMode)
                        .transition(.opacity)
                } else if symbol, exhausted || (sources.isEmpty && fallback == nil) {
                    LucideIcon(.film, size: 24)
                        .foregroundStyle(Palette.mutedForeground)
                }
            }
            .clipped()
            // `clipped()` clips drawing only. A filled image still hit-tests
            // its whole overflowing frame, so a wide backdrop in a tall slot
            // would steal taps from the views beside it (the next hero slide
            // covered the current slide's buttons on iPhone).
            .contentShape(Rectangle())
            .task(id: sources) { await load() }
    }

    private func load() async {
        exhausted = false
        guard !sources.isEmpty || fallback != nil else { onDisplay?(nil); return }
        // a download's own file draws at once. a server that does not answer holds the
        // sources before it for a minute, and the view stayed empty that long
        if image == nil, let first = sources.first, !first.isFileURL, !ImagePipeline.isOnDisk(first),
           let saved = sources.first(where: \.isFileURL) {
            _ = await draw(saved)
            if Task.isCancelled { return }
        }
        var attempt = 0
        while !Task.isCancelled {
            for url in sources where await show(url) { return }
            guard image == nil, !Task.isCancelled else { return }
            if let url = await fallback?(), await show(url) { return }
            if Task.isCancelled { return }
            exhausted = true
            if attempt == 0 { onDisplay?(nil) }
            guard let delay = ArtworkRetry.delay(attempt: attempt, identity: identity ?? sources.first?.absoluteString ?? "") else { return }
            attempt += 1
            try? await Task.sleep(for: delay)
        }
    }

    /// Loads and draws one source. True ends the search: it drew, or the view moved on.
    private func show(_ url: URL) async -> Bool {
        var drewPreview = false
        if previews, image == nil, let preview = ArtworkURL.preview(url), !ImagePipeline.isOnDisk(url) {
            drewPreview = await draw(preview)
            if Task.isCancelled { return true }
        }
        // the lighter copy stays when the full one does not load.
        return await draw(url) || drewPreview
    }

    private func draw(_ url: URL) async -> Bool {
        guard let loaded = await ImagePipeline.shared.load(url, urgent: previews || urgent) else { return false }
        if Task.isCancelled { return true }
        if loaded.image !== image {
            let animate = reveal && !reduceMotion && !loaded.fromCache && image == nil
            withAnimation(animate ? Motion.reveal : nil) { image = loaded.image }
        }
        onDisplay?(url)
        return true
    }
}

extension AppModel {
    /// A sized server image URL. Requests a width tier for the physical
    /// pixel width, so the same card asks for the same URL every time.
    func artworkURL(_ ref: ImageRef?, points: CGFloat, scale: CGFloat) -> URL? {
        service?.artworkURL(ref, points: points, scale: scale)
    }
}

extension JellyfinService {
    /// A server image sized for a view `points` wide.
    func artworkURL(_ ref: ImageRef?, points: CGFloat, scale: CGFloat) -> URL? {
        ref.flatMap { imageURL($0, maxWidth: ArtworkSize.tier(forPixels: points * scale)) }
    }
}
