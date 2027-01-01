import NavigatorKit
import SwiftUI
import Vision

// parity: title.page
/// Cinemeta, Seerr, Jellyfin and older downloads can supply a background
/// with no language information. Check it before drawing even a cached copy.
struct CheckedBackdrop: View {
    let sources: [URL]
    let identity: String
    let parallax: ArtworkParallax?

    @Environment(\.colorScheme) private var colorScheme
    @State private var clean: URL?
    @State private var tint: UIImage?

    /// Cache only the decision. A preview is the same picture at a smaller size.
    private static let decisions: NSCache<NSURL, NSNumber> = {
        let cache = NSCache<NSURL, NSNumber>()
        cache.countLimit = 256
        return cache
    }()

    init(sources: [URL], identity: String, parallax: ArtworkParallax?) {
        self.sources = sources
        self.identity = identity
        self.parallax = parallax
        if let first = sources.first,
           Self.decisions.object(forKey: (ArtworkURL.preview(first) ?? first) as NSURL)?.boolValue == false {
            _clean = State(initialValue: first)
        }
    }

    var body: some View {
        Group {
            if let clean {
                ProgressiveArtwork(url: clean, identity: identity, parallax: parallax)
            } else {
                Palette.background
                    .overlay {
                        if let tint { Image(uiImage: tint).resizable().scaledToFill() }
                    }
                    .clipped()
                    .overlay { ArtworkScrim(light: colorScheme == .light) }
            }
        }
        .task { await select() }
    }

    private func select() async {
        let pipeline = ImagePipeline.shared
        var attempt = 0
        while !Task.isCancelled {
            var fallback: URL?
            for source in sources {
                let preview = ArtworkURL.preview(source)
                var sample = source
                if let preview, pipeline.cached(source) == nil, !ImagePipeline.isOnDisk(source),
                   await pipeline.load(preview, urgent: true) != nil { sample = preview }
                guard !Task.isCancelled else { return }
                guard let loaded = await pipeline.load(sample, urgent: true) else { continue }
                let key = (preview ?? source) as NSURL
                var hasText = Self.decisions.object(forKey: key)?.boolValue
                if hasText == nil, let result = await Self.detectText(loaded) {
                    Self.decisions.setObject(NSNumber(value: result), forKey: key)
                    hasText = result
                }
                guard !Task.isCancelled else { return }
                if hasText == false {
                    clean = source
                    return
                }
                if fallback == nil { fallback = sample }
            }
            if let fallback {
                // Keep the colors, never the lettering, if every image has text
                // or Vision could not check it.
                tint = await pipeline.blurred(fallback, sigma: 48, displayWidth: 800)
                return
            }
            guard !sources.isEmpty, let delay = ArtworkRetry.delay(attempt: attempt, identity: identity) else { return }
            attempt += 1
            try? await Task.sleep(for: delay)
        }
    }

    @concurrent
    nonisolated private static func detectText(_ loaded: LoadedImage) async -> Bool? {
        guard let image = loaded.image.cgImage else { return nil }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .fast
        request.usesLanguageCorrection = false
        do {
            try VNImageRequestHandler(cgImage: image).perform([request])
        } catch { return nil }
        return request.results?.contains { line in
            ArtworkURL.hasProminentText(width: line.boundingBox.width, height: line.boundingBox.height,
                                       text: line.topCandidates(1).first?.string ?? "")
        }
    }
}
