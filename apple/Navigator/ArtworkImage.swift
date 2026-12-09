import SwiftUI
import UIKit

/// Decoded images kept in memory, so a re-created view (a rail cell after a
/// resize, a page after Back) shows its artwork on the first frame.
@MainActor
final class ImagePipeline {
    static let shared = ImagePipeline()

    private let cache = NSCache<NSURL, UIImage>()
    private var inFlight: [URL: Task<UIImage?, Never>] = [:]

    init() {
        cache.totalCostLimit = 256 << 20
    }

    func cached(_ url: URL) -> UIImage? {
        cache.object(forKey: url as NSURL)
    }

    func image(for url: URL) async -> UIImage? {
        if let image = cached(url) { return image }
        if let task = inFlight[url] { return await task.value }
        let task = Task<UIImage?, Never> {
            guard let (data, response) = try? await URLSession.shared.data(from: url),
                  (response as? HTTPURLResponse)?.statusCode == 200,
                  let image = UIImage(data: data) else { return nil }
            return await image.byPreparingForDisplay() ?? image
        }
        inFlight[url] = task
        let image = await task.value
        inFlight[url] = nil
        if let image {
            let cost = Int(image.size.width * image.size.height * image.scale * image.scale * 4)
            cache.setObject(image, forKey: url as NSURL, cost: cost)
        }
        return image
    }
}

/// Server artwork that fills its frame. Cold images fade in over 300 ms;
/// cached ones appear at once, as the mobile design asks.
struct ArtworkImage: View {
    let url: URL?
    var contentMode: ContentMode = .fill
    var placeholder: Color = Color(white: 0.12)

    @State private var image: UIImage?

    init(url: URL?, contentMode: ContentMode = .fill, placeholder: Color = Color(white: 0.12)) {
        self.url = url
        self.contentMode = contentMode
        self.placeholder = placeholder
        _image = State(initialValue: url.flatMap { ImagePipeline.shared.cached($0) })
    }

    var body: some View {
        placeholder
            .overlay {
                if let image {
                    Image(uiImage: image)
                        .resizable()
                        .aspectRatio(contentMode: contentMode)
                        .transition(.opacity)
                }
            }
            .clipped()
            .task(id: url) {
                guard let url else { image = nil; return }
                if let cached = ImagePipeline.shared.cached(url) {
                    image = cached
                    return
                }
                let loaded = await ImagePipeline.shared.image(for: url)
                withAnimation(.timingCurve(0.23, 1, 0.32, 1, duration: 0.3)) { image = loaded }
            }
    }
}

/// A title wordmark that keeps its slot while it loads and falls back to text
/// only when no logo exists.
struct TitleWordmark: View {
    let url: URL?
    let title: String
    let maxSize: CGSize
    var alignment: Alignment = .center

    @State private var image: UIImage?
    @State private var failed = false

    init(url: URL?, title: String, maxSize: CGSize, alignment: Alignment = .center) {
        self.url = url
        self.title = title
        self.maxSize = maxSize
        self.alignment = alignment
        _image = State(initialValue: url.flatMap { ImagePipeline.shared.cached($0) })
    }

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: .fit)
                    .frame(maxWidth: maxSize.width, maxHeight: maxSize.height, alignment: alignment)
                    .transition(.opacity)
            } else if url == nil || failed {
                Text(title)
                    .font(LayoutMetrics.isTV ? .system(size: 64, weight: .bold) : .system(size: 40, weight: .bold))
                    .multilineTextAlignment(alignment == .leading ? .leading : .center)
                    .lineLimit(3)
                    .minimumScaleFactor(0.6)
                    .frame(maxWidth: maxSize.width, alignment: alignment)
            } else {
                Color.clear.frame(width: maxSize.width * 0.6, height: maxSize.height)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityAddTraits(.isHeader)
        .task(id: url) {
            guard let url, image == nil else { return }
            let loaded = await ImagePipeline.shared.image(for: url)
            withAnimation(.timingCurve(0.23, 1, 0.32, 1, duration: 0.3)) {
                image = loaded
                failed = loaded == nil
            }
        }
    }
}
