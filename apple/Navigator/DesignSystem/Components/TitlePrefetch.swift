import NavigatorKit
import SwiftUI

/// Gets a title page's logo ready while its card is on screen, so the page
/// opens with the logo in place instead of drawing it late.
///
/// For each title, once:
/// - its details from the metadata source (TMDB, Cinemeta or the server's),
///   unless they are already saved on the device, which bring the logo;
/// - that logo's image, downloaded and measured;
/// - in light mode, its plain logo (`PlainLogos`).
///
/// Lazy grids and rails make only the cards near the screen, so a card that
/// appears is about to be seen. Requests run `width` at a time, newest first,
/// so the cards in view win over cards scrolled past. A card that leaves the
/// screen before its turn is dropped, and so are the oldest requests past
/// `queueLimit`. That keeps TMDB well under its limits (about 40 requests a
/// second and 20 at once): each title costs 1 or 2 requests, one time.
@MainActor
final class TitlePrefetch {
    static let shared = TitlePrefetch()

    struct Request {
        let title: CatalogTitle
        let metadata: MetadataClient
        let revision: Int
        let tmdbToken: String?
        let light: Bool

        var key: String { "\(revision):\(light):\(title.kind.rawValue):\(title.id)" }
    }

    static let width = 4
    static let queueLimit = 24

    private var queue: [Request] = []
    private var running = 0
    private var finished: Set<String> = []

    func request(_ request: Request) {
        guard request.title.id.hasPrefix("tt"), !finished.contains(request.key) else { return }
        queue.removeAll { $0.key == request.key }
        queue.append(request)
        if queue.count > Self.queueLimit { queue.removeFirst(queue.count - Self.queueLimit) }
        pump()
    }

    /// Drops a request that has not started.
    func cancel(_ request: Request) {
        queue.removeAll { $0.key == request.key }
    }

    private func pump() {
        while running < Self.width, let next = queue.popLast() {
            guard finished.insert(next.key).inserted else { continue }
            running += 1
            Task {
                await Self.run(next)
                running -= 1
                pump()
            }
        }
    }

    private static func run(_ request: Request) async {
        let kind = request.title.kind
        let imdbID = request.title.id
        // In light mode the plain logo needs only the IMDb ID, so it runs
        // alongside the details.
        let plain = Task {
            guard request.light, let title = PlainLogoTitle(kind: kind, imdbID: imdbID, tmdbID: request.title.tmdbID),
                  let url = await PlainLogos.shared.url(for: title, token: request.tmdbToken) else { return }
            _ = await ImagePipeline.shared.wordmark(for: url)
        }
        var title = await request.metadata.cachedTitle(kind: kind, imdbID: imdbID)
        if title?.logo == nil {
            title = try? await request.metadata.title(kind: kind, imdbID: imdbID)
        }
        if let logo = title?.logo {
            _ = await ImagePipeline.shared.wordmark(for: logo)
        }
        await plain.value
    }
}

extension View {
    /// Warms `title`'s page while this view is on screen. See `TitlePrefetch`.
    func prefetchesTitle(_ title: CatalogTitle?) -> some View {
        modifier(TitlePrefetchModifier(title: title))
    }
}

private struct TitlePrefetchModifier: ViewModifier {
    let title: CatalogTitle?

    @Environment(MetadataSettings.self) private var metadataSettings: MetadataSettings?
    @Environment(\.colorScheme) private var colorScheme

    func body(content: Content) -> some View {
        content
            .onAppear { if let request { TitlePrefetch.shared.request(request) } }
            .onDisappear { if let request { TitlePrefetch.shared.cancel(request) } }
    }

    private var request: TitlePrefetch.Request? {
        guard let title, let metadataSettings else { return nil }
        return TitlePrefetch.Request(title: title, metadata: metadataSettings.client,
                                     revision: metadataSettings.titleRevision,
                                     tmdbToken: metadataSettings.preferences.tmdbToken,
                                     light: colorScheme == .light)
    }
}
