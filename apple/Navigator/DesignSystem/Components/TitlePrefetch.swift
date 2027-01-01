import NavigatorKit
import SwiftUI
import UIKit

/// Gets a title page ready while its card is on screen, so a tap opens it
/// whole: the logo, the backdrop and its blur, the details and, for a Search
/// title, whether the library has it.
///
/// For each title, once per metadata source and appearance:
/// - A catalog title (TMDB, Cinemeta): its details, unless already saved on
///   the device, and whether the signed-in library has it. A title the
///   library has opens straight as the library page (`libraryItem(for:)`).
///   A title it lacks opens with its Request pill in place, because a
///   connected Seerr server was asked about it too.
/// - A library title: the page's first load (details, seasons, episodes)
///   through `TitleModel.warm`, kept in memory as the page's first frame.
///   This works for every metadata source, Jellyfin's included.
/// - The logo the page will draw, decoded, and a lighter copy of its
///   backdrop, which is decoded and blurred when the card is pressed.
/// - In light mode, the plain logo (`PlainLogos`).
/// - For a show in the library, the stills of the episode cards its page
///   opens with. A press makes their glass; the few titles of the Home
///   hero have theirs made at once.
///
/// Lazy grids and rails make only the cards near the screen, so a card that
/// appears is about to be seen. Cards that appear together ask the server
/// for their details in one request (`JellyfinService.prepareTitles`). The
/// rest of each page loads `width` titles at a time, in the order their
/// cards appeared, and the art follows apart from it. A card that leaves the screen before its turn is dropped,
/// so cards scrolled past never hold up the ones in view.
///
/// An open title page goes first: no new title and no new art starts while
/// a page loads (`hold`).
@MainActor
final class TitlePrefetch {
    static let shared = TitlePrefetch()

    struct Request {
        /// The provider title, for a catalog card.
        var catalog: CatalogTitle?
        /// The library item, when the card knows it.
        var item: MediaItem?
        /// What the card hands to the title page.
        var artwork: TitleArtwork?
        let metadata: MetadataClient
        let revision: Int
        let service: JellyfinService?
        let tmdbToken: String?
        let seerr: SeerrAccount?
        /// The Seerr connection's revision, or nil without one.
        let seerrRevision: Int?
        let light: Bool
        let scale: CGFloat
        /// Also loads a provider's Rotten Tomatoes score and full cast. Off
        /// for a grid, where a long scroll would spend MDBList's daily limit.
        var extras = true
        /// Also makes the first episode cards' glass. About 2 MB for each
        /// show, so only for the few titles of the Home hero.
        var glass = false

        var key: String {
            let id = item.map { "item:\($0.id)" } ?? catalog.map { "\($0.kind.rawValue):\($0.id)" } ?? ""
            // a new seerr connection has something to say about titles already seen
            let requests = seerrRevision.map(String.init) ?? "-"
            return "\(revision):\(requests):\(light):\(service.map { "\(ObjectIdentifier($0).hashValue)" } ?? "-"):\(id)"
        }
    }

    /// Titles loading their details at once. Measured on a cold iPad Home of
    /// 47 cards with TMDB: every page was ready after about 5.7 s with 4,
    /// 4 s with 6 or 8, and 3.3 s with 12, which doubled the peak to 80 TMDB
    /// requests a second. TMDB asks for about 40.
    static let width = 8
    /// More than a wide iPad Home shows. At 24 the first rows, the ones most
    /// likely to be tapped, fell out of the queue during launch.
    static let queueLimit = 120
    /// Cards that appear within this time share one details request.
    private static let gather = Duration.milliseconds(40)

    /// Titles loading their art at once. Counted apart from the details, so
    /// slow pictures never keep the next title's details waiting.
    private static let artWidth = 12
    /// Cards asking the server about their own title at once. An open page
    /// never waits for one of these.
    private static let checkWidth = 4

    private var queue: [Request] = []
    private var running: Set<String> = []
    /// How many of the `running` titles still load their details.
    private var loadingDetails = 0
    private var artSlots = artWidth
    private var artWaiters: [CheckedContinuation<Void, Never>] = []
    private var finished: Set<String> = []
    private var gathering = false
    private var holds: Set<UUID> = []
    /// The grid cells asked for last, dropped when the grid moves on.
    private var gridKeys: Set<String> = []
    /// What the library said about a catalog title.
    enum LibraryLookup {
        /// The library has it, and its page is loaded and in memory.
        case found(MediaItem)
        case missing
        /// The library or the page could not be read.
        case failed
    }

    /// Library items found for catalog titles, per server.
    private var libraryItems: [String: MediaItem] = [:]
    /// The questions to the server about one title that are still open.
    private var checks: [String: Task<LibraryAvailability, Never>] = [:]
    private var checkSlots = checkWidth
    private var checkWaiters: [CheckedContinuation<Void, Never>] = []
    /// Catalog titles the library did not have when their card was on screen.
    private var missing: Set<String> = []
    /// The backdrop each warmed page draws, decoded only when its card is
    /// pressed (`pressBegan`).
    private var backdrops: [String: (url: URL, size: CGSize)] = [:]
    /// The logos still loading for each title.
    private var logos: [String: URL] = [:]
    /// The titles whose card asked for the episode cards' glass.
    private var glass: Set<String> = []

    func request(_ request: Request) {
        if request.glass {
            glass.insert(request.key)
            // a rail card of the same show may have loaded its page already, without the glass.
            // one that is not loaded yet makes its glass at the end of `run`'s details.
            if let item = request.item ?? request.catalog.flatMap({ libraryItem(for: $0, service: request.service) }) {
                Task { await warmGlass(item, request: request) }
            }
        }
        guard add(request) else { return }
        gatherAndPump()
    }

    /// The titles a grid shows now that it has come to rest. Cells from its
    /// last position that have not started are dropped.
    func showGrid(_ requests: [Request]) {
        let keys = Set(requests.map(\.key))
        queue.removeAll { gridKeys.contains($0.key) && !keys.contains($0.key) }
        gridKeys = keys
        let added = requests.filter(add)
        if !added.isEmpty { gatherAndPump() }
    }

    private func add(_ request: Request) -> Bool {
        guard request.item != nil || request.catalog?.id.hasPrefix("tt") == true,
              !finished.contains(request.key), !running.contains(request.key) else { return false }
        queue.removeAll { $0.key == request.key }
        queue.append(request)
        if queue.count > Self.queueLimit { queue.removeFirst(queue.count - Self.queueLimit) }
        return true
    }

    private func gatherAndPump() {
        guard !gathering else { return }
        gathering = true
        Task {
            try? await Task.sleep(for: Self.gather)
            gathering = false
            await prepareItems()
            pump()
        }
    }

    /// One details request for every waiting library title.
    private func prepareItems() async {
        guard let service = queue.last?.service else { return }
        let ids = queue.filter { $0.service === service && !TitleModel.isSaved(id: $0.item?.id ?? "", revision: $0.revision) }
            .compactMap { $0.item?.id }
        await service.prepareTitles(ids)
    }

    /// Keeps new titles waiting while a page loads, so its requests and art
    /// have the connection to themselves. Balance it with `release`.
    func hold() -> UUID {
        let id = UUID()
        holds.insert(id)
        return id
    }

    func release(_ id: UUID) {
        holds.remove(id)
        pump()
        startArt()
    }

    /// Drops a request that has not started.
    func cancel(_ request: Request) {
        queue.removeAll { $0.key == request.key }
    }

    /// A card was pressed: decode its page's backdrop and make the blur
    /// planes while the press and the zoom run. A logo that is still on its
    /// way moves ahead of the other cards' art.
    func pressBegan(_ request: Request) {
        if let backdrop = backdrops[request.key] {
            Task { await ProgressiveArtwork.prewarm(backdrop.url, quality: .full, size: backdrop.size, urgent: true) }
        }
        if let logo = logos[request.key] {
            Task { _ = await ImagePipeline.shared.wordmark(for: logo, urgent: true) }
        }
        if let service = request.service, let item = request.item ?? request.catalog.flatMap({ libraryItem(for: $0, service: service) }) {
            Task { await EpisodeRail.warmOpening(item, service: service, revision: request.revision, scale: request.scale, renders: true) }
        }
    }

    /// The library item found for a catalog title on this server, so its
    /// page opens as the library page instead of turning into it.
    func libraryItem(for title: CatalogTitle, service: JellyfinService?) -> MediaItem? {
        guard let service else { return nil }
        return libraryItems[Self.libraryKey(title, service: service)]
    }

    /// The library lacked this title a moment ago, so its page can open that
    /// way instead of drawing Play first. The page still checks again.
    func isMissing(_ title: CatalogTitle, service: JellyfinService?) -> Bool {
        service.map { missing.contains(Self.libraryKey(title, service: $0)) } ?? false
    }

    private static func libraryKey(_ title: CatalogTitle, service: JellyfinService) -> String {
        "\(ObjectIdentifier(service).hashValue):\(title.kind.rawValue):\(title.id)"
    }

    private func pump() {
        // cards still gathering start after their shared request does.
        while holds.isEmpty, !gathering, loadingDetails < Self.width, !queue.isEmpty {
            let next = queue.removeFirst()
            running.insert(next.key)
            loadingDetails += 1
            Task {
                // a title that failed gets another chance when its card appears again.
                let loaded = await run(next) {
                    self.loadingDetails -= 1
                    self.pump()
                }
                if loaded { finished.insert(next.key) }
                running.remove(next.key)
            }
        }
    }

    /// False when the title's details did not load. Calls `detailsEnded`
    /// one time, when only the art is left.
    private func run(_ request: Request, detailsEnded: @escaping () -> Void) async -> Bool {
        var counted = true
        func freeSlot() {
            guard counted else { return }
            counted = false
            detailsEnded()
        }
        // The plain logo needs only the IMDb ID, so it runs alongside.
        let knownTitle = request.catalog.flatMap { PlainLogoTitle(kind: $0.kind, imdbID: $0.id, tmdbID: $0.tmdbID) }
        let plain = Task { await Self.warmPlainLogo(knownTitle, request: request) }

        // A catalog title's provider details and its library item, at once.
        let catalog = request.catalog.flatMap { $0.id.hasPrefix("tt") ? $0 : nil }
        // A known library title's page asks the provider itself.
        let provider = Task { () -> CatalogTitle? in
            guard let catalog, request.item == nil else { return nil }
            return await request.metadata.pageTitle(kind: catalog.kind, imdbID: catalog.id)?.title
        }
        let found = Task { () -> MediaItem? in
            if let item = request.item { return item }
            guard let catalog, let service = request.service else { return nil }
            return await self.findLibraryItem(catalog, service: service) {
                // a slow answer about one title must not keep the next one waiting.
                _ = await provider.value
                freeSlot()
            }
        }

        // A title the library lacks opens as the catalog page: its art.
        let catalogArt = Task {
            guard let title = await provider.value, await found.value == nil else { return }
            await self.warmArt(artwork: request.artwork, details: TitleDetails(catalog: title, item: title.mediaSummary),
                               item: title.mediaSummary, request: request)
        }

        // What Seerr can do about a missing title. Only for a signed-in
        // library: without one the page offers sign in, not a request.
        let requests = Task {
            guard let catalog, request.service != nil, let seerr = request.seerr, seerr.session != nil,
                  await found.value == nil else { return }
            await seerr.warm(catalog, type: catalog.kind == .movie ? .movie : .tv, metadata: request.metadata)
        }

        // A library title: its page's first load, then the art that page draws.
        var loaded = true
        if let item = await found.value, let service = request.service, item.kind == .movie || item.kind == .series {
            // in memory now, so the page's load does not ask for it again.
            _ = await provider.value
            let model = TitleModel(summary: item, imdbID: catalog?.id)
            if !TitleModel.isSaved(id: item.id, revision: request.revision) {
                await model.warm(service: service, metadata: request.metadata, extras: request.extras)
            }
            let details = model.loadedDetails
            loaded = details != nil
            freeSlot()
            // beside the art: behind the backdrop's download it came too late for a quick tap.
            let glass = Task { if self.glass.contains(request.key) { await self.warmGlass(item, request: request) } }
            // a grid's item names no logo or backdrop. the page draws the details' ones.
            await warmArt(artwork: request.artwork, details: details, item: details?.item ?? item, request: request)
            await glass.value
            // A library title learns its IMDb ID from its details.
            if knownTitle == nil, let details {
                await Self.warmPlainLogo(PlainLogoTitle(kind: item.kind == .series ? .series : .movie,
                                                        imdbID: details.imdbID, tmdbID: details.tmdbID), request: request)
            }
        } else {
            _ = await provider.value
            freeSlot()
        }
        await catalogArt.value
        await requests.value
        await plain.value
        return loaded
    }

    private func findLibraryItem(_ catalog: CatalogTitle, service: JellyfinService, asksServer: () async -> Void) async -> MediaItem? {
        if let item = libraryItem(for: catalog, service: service) { return item }
        // the index answers for every card at once. asking about one title at a time took a second each.
        var availability = await service.indexedAvailability(for: catalog)
        if availability == .missing {
            // servers that stream from add-ons list only a part of what they have. a page that trusted the list
            // said "not in your library" until its own check found the title.
            await asksServer()
            guard !NetworkConditions.shared.isConstrained else { return nil }
            await takeCheckSlot()
            availability = await check(catalog, service: service)
            freeCheckSlot()
        }
        remember(availability, for: catalog, service: service)
        guard case let .available(id) = availability, let item = try? await service.loadItem(id: id) else { return nil }
        remember(item, for: catalog, service: service)
        return item
    }

    /// Looks a catalog title up for the page that is open, and loads its
    /// library page. It asks the server about this one title, so it also
    /// finds what the index does not list yet.
    func lookUp(_ title: CatalogTitle, service: JellyfinService, metadata: MetadataClient) async -> LibraryLookup {
        if let item = libraryItem(for: title, service: service) { return .found(item) }
        let availability = await check(title, service: service)
        remember(availability, for: title, service: service)
        guard case let .available(id) = availability else { return availability == .missing ? .missing : .failed }
        guard let item = await TitleModel.prepare(id: id, for: title, service: service, metadata: metadata) else { return .failed }
        remember(item, for: title, service: service)
        return .found(item)
    }

    /// Asks the server about one title. A page that opens while its card asks
    /// shares the answer.
    private func check(_ title: CatalogTitle, service: JellyfinService) async -> LibraryAvailability {
        let key = Self.libraryKey(title, service: service)
        if let asked = checks[key] { return await asked.value }
        let asked = Task { (try? await service.libraryAvailability(for: title)) ?? .unknown }
        checks[key] = asked
        defer { checks[key] = nil }
        return await asked.value
    }

    private func takeCheckSlot() async {
        if checkSlots > 0 {
            checkSlots -= 1
        } else {
            await withCheckedContinuation { checkWaiters.append($0) }
        }
    }

    private func freeCheckSlot() {
        if checkWaiters.isEmpty { checkSlots += 1 } else { checkWaiters.removeFirst().resume() }
    }

    private func remember(_ availability: LibraryAvailability, for title: CatalogTitle, service: JellyfinService) {
        let key = Self.libraryKey(title, service: service)
        if missing.count > 500 { missing.removeAll() }
        if availability == .missing { missing.insert(key) } else { missing.remove(key) }
    }

    private func remember(_ item: MediaItem, for title: CatalogTitle, service: JellyfinService) {
        if libraryItems.count > 200 { libraryItems.removeAll() }
        libraryItems[Self.libraryKey(title, service: service)] = item
    }

    /// Decodes the page's logo, and downloads the backdrop's lighter copy
    /// without decoding it: a screen of full-size backdrops would fill
    /// memory, and at 2 MB each they took the connection from the page
    /// that was opening.
    private func warmArt(artwork: TitleArtwork?, details: TitleDetails?, item: MediaItem, request: Request) async {
        await withCheckedContinuation {
            artWaiters.append($0)
            startArt()
        }
        defer {
            artSlots += 1
            startArt()
        }
        let size = ProgressiveArtwork.lastFullSize ?? Self.estimatedBackdropSize()
        let pixels = max(size.width, size.height * 16 / 9) * request.scale
        let logos = TitleScreen.logoSources(artwork: artwork, details: details, item: item, service: request.service)
        let logoTask = Task {
            // a source without this logo answers now, not while the page opens.
            for logo in logos {
                self.logos[request.key] = logo
                if await ImagePipeline.shared.wordmark(for: logo) != nil { break }
            }
            self.logos[request.key] = nil
        }
        for full in TitleScreen.backdropSources(artwork: artwork, details: details, item: item,
                                                service: request.service, pixels: pixels) {
            let backdrop = ArtworkURL.preview(full) ?? full
            if backdrops.count > 200 { backdrops.removeAll() }
            backdrops[request.key] = (backdrop, size)
            await ImagePipeline.shared.download(backdrop)
            if !ImagePipeline.shared.isMissing(backdrop) { break }
        }
        await logoTask.value
        // not for a grid, where a long scroll would ask the server to resize two pictures for every show in it.
        if request.extras, !glass.contains(request.key), !NetworkConditions.shared.isConstrained, let service = request.service {
            await EpisodeRail.warmOpening(item, service: service, revision: request.revision, scale: request.scale, renders: false)
        }
    }

    /// Makes the glass of the episode cards a show's page opens with. Does
    /// nothing before the page's first load is in memory.
    private func warmGlass(_ item: MediaItem, request: Request) async {
        guard !NetworkConditions.shared.isConstrained, let service = request.service else { return }
        await EpisodeRail.warmOpening(item, service: service, revision: request.revision, scale: request.scale, renders: true)
    }

    private func startArt() {
        while holds.isEmpty, artSlots > 0, !artWaiters.isEmpty {
            artSlots -= 1
            artWaiters.removeFirst().resume()
        }
    }

    private static func warmPlainLogo(_ title: PlainLogoTitle?, request: Request) async {
        guard request.light, let title, let url = await PlainLogos.shared.url(for: title, token: request.tmdbToken) else { return }
        _ = await ImagePipeline.shared.wordmark(for: url)
    }

    /// The title page header size before any title page has been drawn.
    private static func estimatedBackdropSize() -> CGSize {
        let window = UIApplication.shared.connectedScenes
            .compactMap { ($0 as? UIWindowScene)?.keyWindow?.bounds.size }
            .first ?? CGSize(width: 402, height: 874)
        let roomy = window.width >= 700
        let height = TitleLayout.artworkHeight(width: window.width, height: window.height, roomy: roomy)
            + TitleLayout.artworkOverlap(roomy: roomy, height: window.height) - 4
        return CGSize(width: window.width, height: height)
    }
}

extension View {
    /// Gets a title page ready while this card is on screen. See
    /// `TitlePrefetch`. Pass the catalog title, the library item, or both.
    func prefetchesTitle(_ catalog: CatalogTitle?, item: MediaItem? = nil, artwork: TitleArtwork? = nil, glass: Bool = false) -> some View {
        modifier(TitlePrefetchModifier(catalog: catalog, item: item, artwork: artwork, glass: glass))
    }
}

private struct TitlePrefetchModifier: ViewModifier {
    let catalog: CatalogTitle?
    let item: MediaItem?
    let artwork: TitleArtwork?
    let glass: Bool

    @Environment(AppModel.self) private var app
    @Environment(SeerrAccount.self) private var seerr: SeerrAccount?
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.displayScale) private var displayScale

    func body(content: Content) -> some View {
        content
            .onAppear { if let request { TitlePrefetch.shared.request(request) } }
            .onDisappear { if let request { TitlePrefetch.shared.cancel(request) } }
            .environment(\.cardPressBegan) { if let request { TitlePrefetch.shared.pressBegan(request) } }
    }

    private var request: TitlePrefetch.Request? {
        guard catalog != nil || item != nil else { return nil }
        var request = TitlePrefetch.Request(catalog: catalog, item: item, artwork: artwork, app: app, seerr: seerr,
                                            light: colorScheme == .light, scale: displayScale)
        request.glass = glass
        return request
    }
}

extension TitlePrefetch.Request {
    @MainActor
    init(catalog: CatalogTitle?, item: MediaItem?, artwork: TitleArtwork?, app: AppModel, seerr: SeerrAccount?,
         light: Bool, scale: CGFloat, extras: Bool = true) {
        let settings = app.metadataSettings
        self.init(catalog: catalog, item: item, artwork: artwork, metadata: settings.client, revision: settings.titleRevision,
                  service: app.service, tmdbToken: settings.preferences.tmdbToken,
                  seerr: seerr, seerrRevision: seerr?.session == nil ? nil : seerr?.revision,
                  light: light, scale: scale, extras: extras)
    }

    /// A catalog card's request: straight to its library page when the card
    /// knows the library has it.
    @MainActor
    init(entry: CatalogEntry, app: AppModel, seerr: SeerrAccount?, light: Bool, scale: CGFloat, extras: Bool = true) {
        self.init(catalog: entry.title, item: entry.libraryItemID == nil ? nil : entry.homeItem, artwork: .catalog(entry.title),
                  app: app, seerr: seerr, light: light, scale: scale, extras: extras)
    }
}
