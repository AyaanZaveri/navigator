import NavigatorKit
import SwiftUI

// parity: title.cast
/// Loads the pictures of the rails under the fold as soon as the page knows
/// them: the cast photos, the collection and "More like this". The rails are
/// lazy, so without this each picture starts only when its cell scrolls in.
/// It sits on the page, not on the rails, so it also runs while the page
/// still holds the rails back. The page's own backdrop and logo load on a
/// separate connection (`ImagePipeline`, `urgent`), so these never delay
/// them. Leaving the page stops what has not started.
struct TitleRailArt: ViewModifier {
    let model: TitleModel
    let metrics: LayoutMetrics

    @Environment(AppModel.self) private var app
    @Environment(SeerrAccount.self) private var seerr: SeerrAccount?
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.displayScale) private var displayScale
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    /// Cast photos decoded ahead. They are small, about 0.3 MB each.
    private static let decodedPhotos = 24
    /// Pages of the collection's movies to get ready. A few collections have dozens.
    private static let collectionPages = 10

    func body(content: Content) -> some View {
        let photos = photos
        let posters = model.related.compactMap { app.artworkURL($0.poster, points: metrics.posterWidth, scale: displayScale) }
        let parts = model.collection?.parts ?? []
        // the library's own list replaces the catalog's.
        let catalog = model.related.isEmpty ? model.relatedCatalog.map(\.title) : []
        content
            .task(id: photos) { await CardArtWarmer.warm(images: photos, memory: Self.decodedPhotos) }
            .task(id: parts.map(\.id)) {
                await CardArtWarmer.warm(landscape: parts, cardWidth: metrics.continueWidth, scale: displayScale)
            }
            // every page of the collection, not only the cards on screen: people go through the movies in order.
            .task(id: parts.map(\.id)) {
                for part in parts.prefix(Self.collectionPages) {
                    TitlePrefetch.shared.request(.init(entry: CatalogEntry(title: part.title), app: app, seerr: seerr,
                                                       light: colorScheme == .light, scale: displayScale))
                }
            }
            .task(id: posters) { await CardArtWarmer.warm(images: posters) }
            .task(id: catalog.map(\.id)) {
                guard !catalog.isEmpty else { return }
                // the lookups first, so the cards draw composed.
                let client = app.metadataSettings.client
                await client.prefetchCardArtwork(catalog)
                guard !Task.isCancelled else { return }
                await CardArtWarmer.warm(rows: [catalog], client: client, cardWidth: metrics.posterWidth,
                                         scale: displayScale, lookedUp: true)
            }
    }

    private var photos: [URL] {
        let layout = CastRailLayout(fontScale: TypeRole.body.fontScale(at: dynamicTypeSize), roomy: metrics.isRoomy)
        return (model.details?.cast ?? []).compactMap {
            CastCell.imageURL($0, layout: layout, app: app, scale: displayScale)
        }
    }
}
