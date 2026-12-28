import NavigatorKit
import SwiftUI

// parity: title.catalog
/// A Search or catalog title. It need not be in the library, and there
/// need not be a signed-in server.
///
/// A title the signed-in library has gets the library title page, as
/// mobile's Search does. Every other title gets the same page from the
/// public catalog: signed out, Play offers sign in; signed in, it says the
/// library does not have the title.
struct CatalogTitleView: View {
    @Environment(AppModel.self) private var model

    let entry: CatalogEntry
    /// The card's art. The library page that replaces the catalog page keeps
    /// it, so the backdrop and logo do not go blank and load again.
    let artwork: TitleArtwork

    /// The library's answer. Nil while it is looked up.
    @State private var lookup: TitlePrefetch.LibraryLookup?
    @State private var attempt = 0
    /// The logo and backdrop the catalog page shows, often the provider's,
    /// which arrive after the card's art.
    @State private var shown: (logo: URL?, backdrop: URL?) = (nil, nil)

    var body: some View {
        // A title the card knows is in the library, or that prefetching
        // found there, opens as the library page from the first frame.
        // Opening the catalog page first drew another source's text, held
        // Play, and then replaced the whole page.
        if let libraryItem = knownItem ?? foundItem ?? TitlePrefetch.shared.libraryItem(for: entry.title, service: model.service) {
            // The library page is loaded before it takes over, and keeps the
            // art on screen instead of starting over from the server's.
            TitleScreen(item: libraryItem, artwork: handoff)
        } else {
            TitleScreen(catalog: entry, access: access, artwork: artwork, onArtwork: { shown = ($0, $1) }) { attempt += 1 }
                .task(id: "\(model.service.map { ObjectIdentifier($0).hashValue } ?? 0)-\(attempt)") {
                    await resolveLibraryItem()
                }
        }
    }

    private var knownItem: MediaItem? {
        model.service != nil && entry.libraryItemID != nil ? entry.homeItem : nil
    }

    private var handoff: TitleArtwork {
        var handoff = artwork
        handoff.logo = shown.logo ?? handoff.logo
        handoff.backdrop = shown.backdrop ?? handoff.backdrop
        return handoff
    }

    private var foundItem: MediaItem? {
        if case let .found(item)? = lookup { item } else { nil }
    }

    private var access: CatalogAccess {
        guard model.service != nil else { return .signedOut }
        switch lookup {
        case .missing?: return .missing
        case .failed?: return .unknown
        case .found?: return .checking
        // the card already found out, so the page does not start with a play button it then takes away
        case nil: return TitlePrefetch.shared.isMissing(entry.title, service: model.service) ? .missing : .checking
        }
    }

    private func resolveLibraryItem() async {
        lookup = nil
        guard let service = model.service else { return }
        let found = await TitlePrefetch.shared.lookUp(entry.title, service: service, metadata: model.metadataSettings.client)
        if !Task.isCancelled { lookup = found }
    }
}
