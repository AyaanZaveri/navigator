import NavigatorKit
import SwiftUI

// parity: home.rails
struct HomeView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlaybackController.self) private var playback
    @AppStorage("navigator.jellyfin-sign-in-offered") private var offeredSignIn = false
    @State private var showsSignIn = false
    /// The store on screen. Signing in or out, or a setting that changes the
    /// rows, swaps in a new store with nothing to show yet. Home keeps the
    /// old rows until the new store has content and its first hero backdrop
    /// is ready (or an error), then crossfades, instead of dropping to the
    /// loading skeleton or a blank hero and back.
    @State private var shownStore: HomeStore?
    /// The new store whose first hero backdrop is warmed, or that gave up
    /// waiting for it.
    @State private var readyStore: ObjectIdentifier?
    @State private var warmMetrics: LayoutMetrics?
    /// False until the first rows' hero and Continue Watching art is warm.
    /// Until then the skeleton covers the rows, which lay out and start
    /// loading underneath it.
    @State private var launched = false

    private var displayedStore: HomeStore {
        let next = model.homeStore
        guard let shownStore, shownStore !== next, shownStore.content != nil, next.error == nil,
              next.content == nil || readyStore != ObjectIdentifier(next) else { return next }
        return shownStore
    }

    /// Whether the new store has enough to show. At launch any part of Home
    /// takes over from the skeleton. A store that replaces another waits for
    /// all of it, because the old rows are on screen meanwhile.
    private var hasRows: Bool {
        guard let content = model.homeStore.content else { return false }
        return !launched || content.pending.isEmpty
    }

    /// The skeleton draws a Continue Watching row only where one will land:
    /// the saved rows say so, and before they load a signed-in Home expects one.
    private var expectsResume: Bool {
        guard model.phase != .signedOut else { return false }
        guard let content = displayedStore.content, !content.pending.contains(.continueWatching) else { return true }
        return content.continueWatching.contains { $0.state == .resume }
    }

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(container: proxy)
            let store = displayedStore
            ZStack {
                HomeFeed(store: store, signedIn: model.service != nil && store === model.homeStore, metrics: metrics,
                         topInset: proxy.safeAreaInsets.top, bottomInset: proxy.safeAreaInsets.bottom) {
                    showsSignIn = true
                }
                .id(ObjectIdentifier(store))
                .transition(.opacity)
                if !launched {
                    HomeLaunchSkeleton(metrics: metrics, resume: expectsResume)
                        .transition(.opacity)
                }
            }
            .animation(Motion.easeOut(0.3), value: ObjectIdentifier(store))
            .onChange(of: metrics, initial: true) { warmMetrics = $1 }
            .sheet(isPresented: $showsSignIn, onDismiss: { offeredSignIn = true }) {
                #if os(iOS)
                // Mobile shows a dialog on wide windows and a drawer on phones.
                SignInView(presentation: metrics.isRoomy ? .dialog : .sheet)
                #else
                SignInView()
                #endif
            }
        }
        .background(Palette.background.ignoresSafeArea())
        .task(id: ObjectIdentifier(model.homeStore)) { await model.homeStore.load() }
        .onChange(of: ObjectIdentifier(displayedStore), initial: true) { shownStore = displayedStore }
        .task(id: WarmKey(store: ObjectIdentifier(model.homeStore), hasRows: hasRows)) {
            await warmFirstHero()
        }
        .onChange(of: model.homeStore.error != nil, initial: true) { _, failed in
            // an error message replaces the rows, so there is nothing to warm.
            if failed { finishLaunch() }
        }
        .task(id: model.phase) {
            if model.phase == .signedOut, !offeredSignIn {
                showsSignIn = true
            } else if model.phase == .signedIn {
                showsSignIn = false
            }
        }
        .onChange(of: playback.request) { previous, current in
            // a downloaded title has no report to wait for.
            guard previous?.downloadID != nil, current == nil, model.phase == .signedIn else { return }
            Task { await model.homeStore.refresh() }
        }
        // the server has the player's last progress. at the close itself it still answers with the old position.
        .onChange(of: model.watchProgressRevision) {
            guard playback.request == nil, model.phase == .signedIn else { return }
            Task { await model.homeStore.refresh() }
        }
        #if os(iOS)
        .toolbar(.hidden, for: .navigationBar)
        #endif
    }
}

private struct WarmKey: Hashable {
    let store: ObjectIdentifier
    let hasRows: Bool
}

extension HomeView {
    /// Makes the new store's first hero backdrop ready to draw whole, so the
    /// crossfade lands on artwork and not on a blank hero. The first Continue
    /// Watching backdrops and the logos over them warm with it, so they draw
    /// on the first frame instead of a moment after it. A store swap waits at
    /// most 1.5 seconds, while the old rows stay on screen; launch waits at
    /// most 0.8 seconds under the skeleton. Then the new rows show anyway.
    /// A first load shows its parts as they arrive, so it does not wait.
    fileprivate func warmFirstHero() async {
        let next = model.homeStore
        guard hasRows, let content = next.content, readyStore != ObjectIdentifier(next) else { return }
        if content.pending.isEmpty, shownStore !== next || !launched, let metrics = warmMetrics {
            let metadata = model.metadataSettings.client
            // the provider copy in memory, as the hero and cards draw it.
            func merged(_ entry: CatalogEntry) -> CatalogTitle {
                CatalogTitle.merge(entry.title, entry.memoryDetail(metadata: metadata)) ?? entry.title
            }
            let hero = content.featured.first.map(merged)
            let backdrop = hero.flatMap { ArtworkURL.hero($0).first }
            let resumes = content.continueWatching.filter { $0.state == .resume }.prefix(3).map { merged($0.entry) }
            let resumeBackdrops = resumes.compactMap(resumeBackdrop)
            let logos = Array(Set([hero?.logo].compactMap { $0 } + resumes.compactMap {
                $0.logo ?? URL(string: "https://images.metahub.space/logo/medium/\($0.id)/img")
            }))
            let heroSize = CGSize(width: metrics.width, height: metrics.heroHeight)
            let resumeSize = CGSize(width: metrics.continueWidth, height: (metrics.continueWidth * 9 / 16).rounded())
            let wait: Duration = launched ? .seconds(1.5) : .milliseconds(800)
            // unstructured, so a slow download keeps filling the cache after the wait ends.
            let warm = Task {
                await withTaskGroup(of: Void.self) { group in
                    if let backdrop {
                        group.addTask { await ProgressiveArtwork.prewarm(backdrop, quality: .carousel, size: heroSize, urgent: true) }
                    }
                    for url in resumeBackdrops {
                        group.addTask { await ProgressiveArtwork.prewarm(url, quality: .resume, size: resumeSize) }
                    }
                    for logo in logos {
                        let urgent = logo == hero?.logo
                        group.addTask { _ = await ImagePipeline.shared.wordmark(for: logo, urgent: urgent) }
                    }
                }
            }
            await TaskDeadline.wait(for: warm, within: wait)
        }
        guard !Task.isCancelled, model.homeStore === next else { return }
        readyStore = ObjectIdentifier(next)
        finishLaunch()
    }

    /// Dissolves the launch skeleton into the rows under it.
    fileprivate func finishLaunch() {
        guard !launched else { return }
        // opacity only, so it fades under reduce motion too.
        withAnimation(Motion.easeOut(0.3)) { launched = true }
    }
}

/// The first source a Continue Watching card tries, as ContinueCard orders them.
@MainActor private func resumeBackdrop(_ title: CatalogTitle) -> URL? {
    (ArtworkURL.candidates([title.textlessBackdrop], usage: .episode)
        + ArtworkURL.candidates([title.backdrop, title.poster], usage: .episode)).first
}

/// The launch cover: the loading hero and rails, laid out as the feed draws
/// the real ones, over the background.
private struct HomeLaunchSkeleton: View {
    let metrics: LayoutMetrics
    let resume: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HomeLoadingHero(metrics: metrics)
            HomeLoadingRails(metrics: metrics, resume: resume)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(Palette.background)
        #if os(iOS)
        .ignoresSafeArea(edges: [.top, .bottom])
        #endif
        .allowsHitTesting(false)
    }
}

private struct HomeFeed: View {
    #if os(iOS)
    @Environment(AppRouter.self) private var router
    #endif
    @Environment(AppModel.self) private var model
    @Environment(\.displayScale) private var displayScale
    @Environment(HapticsService.self) private var haptics
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Continue Watching cards hidden while their removal is sent.
    @State private var leaving: Set<ContinueWatchingEntry.ID> = []
    @State private var removalError: String?
    @State private var heroDrawn = false
    /// The pictures at the top have loaded, or had their time.
    @State private var topReady = false
    @State private var topHold: UUID?
    let store: HomeStore
    let signedIn: Bool
    let metrics: LayoutMetrics
    let topInset: CGFloat
    let bottomInset: CGFloat
    let signIn: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                hero
                if store.content != nil || store.error == nil {
                    if signedIn, !resumeEntries.isEmpty {
                        MediaSection(title: "Continue Watching", id: "continue", metrics: metrics, items: resumeEntries,
                                     gutter: metrics.homeRailGutter) { entry in
                            ContinueCard(entry: entry, width: metrics.continueWidth) { remove(entry) }
                                .transition(Motion.exit(reduceMotion: reduceMotion))
                        }
                        .padding(.top, firstRailGap)
                        .padding(.bottom, 16)
                    } else if signedIn, loads(.continueWatching) {
                        HomeLoadingResume(metrics: metrics)
                    }
                    catalogs(store.content?.sections ?? [])
                }
            }
            // a part that lands crossfades with its loading shape.
            .animation(reduceMotion ? nil : Motion.easeOut(0.3), value: store.content?.pending)
            #if os(iOS)
            // over the hero and scrolling away with it, like the hero's own
            // controls; a fixed button would sit on the rails with no header.
            .accountButtonOverlay(topInset: topInset, scrollSpace: .named(HomeScrollSpace.viewport))
            #endif
            .padding(.bottom, endClearance)
        }
        .coordinateSpace(.named(HomeScrollSpace.viewport))
        .scrollBounceBehavior(.always, axes: .vertical)
        .scrollIndicators(.hidden)
        #if os(iOS)
        .ignoresSafeArea(edges: [.top, .bottom])
        #endif
        .accessibilityIdentifier("home")
        .onChange(of: topStep, initial: true) { holdBelow() }
        .task(id: topStep) {
            guard !topReady, topStep == .firstRow else { return }
            await warmFirstRow()
            if !Task.isCancelled { finishTop() }
        }
        .task(id: topStep == .rows) {
            guard !topReady, topStep != .rows, (try? await Task.sleep(for: Self.topWait)) != nil else { return }
            finishTop()
        }
        .onDisappear { finishTop() }
        .alert("Could not update Continue Watching", isPresented: Binding(
            get: { removalError != nil },
            set: { if !$0 { removalError = nil } }
        )) {
            Button("OK") { removalError = nil }
        } message: {
            Text(removalError ?? "")
        }
    }

    /// What the pictures at the top still wait for.
    private enum TopStep {
        case rows, hero, resume, firstRow
    }

    /// How long the top may keep everything out of sight waiting for its pictures.
    private static let topWait: Duration = .seconds(3)

    private var topStep: TopStep {
        guard let content = store.content, !content.featured.isEmpty || !loads(.recent) else { return .rows }
        if !content.featured.isEmpty, !heroDrawn { return .hero }
        return loads(.continueWatching) ? .resume : .firstRow
    }

    /// The hero's picture, then the first row's, load before anything out of
    /// sight: the title pages of every card, the posters further down, the
    /// other slides and the start of the hero's video. Together those are many
    /// times the size of what is on screen, and on a phone's connection the
    /// hero's picture came last. Nothing waits before there are rows, so a
    /// Home that fails to load never holds up another tab.
    private func holdBelow() {
        guard !topReady, topHold == nil, topStep != .rows else { return }
        topHold = TitlePrefetch.shared.hold()
    }

    private func finishTop() {
        if let topHold { TitlePrefetch.shared.release(topHold) }
        topHold = nil
        if topStep != .rows { topReady = true }
    }

    /// Waits for the pictures of the row under the hero: Continue Watching, or
    /// the first rail where nothing is being watched. The cards load the same
    /// addresses, so this joins their downloads.
    private func warmFirstRow() async {
        let metadata = model.metadataSettings.client
        let size = CGSize(width: metrics.continueWidth, height: (metrics.continueWidth * 9 / 16).rounded())
        let backdrops = resumeEntries.prefix(3).compactMap { entry in
            resumeBackdrop(CatalogTitle.merge(entry.entry.title, entry.entry.memoryDetail(metadata: metadata)) ?? entry.entry.title)
        }
        let posters = resumeEntries.isEmpty ? (store.content?.sections.first?.items.prefix(4).compactMap(\.title.poster) ?? []) : []
        await withTaskGroup(of: Void.self) { group in
            for url in backdrops { group.addTask { await ProgressiveArtwork.prewarm(url, quality: .resume, size: size) } }
            for url in posters { group.addTask { _ = await ImagePipeline.shared.image(for: url) } }
        }
    }

    /// True while a first load still waits for this part and nothing has failed: Home draws its loading shape.
    private func loads(_ part: HomePart) -> Bool {
        store.error == nil && store.content?.pending.contains(part) != false
    }

    private var resumeEntries: [ContinueWatchingEntry] {
        store.content?.continueWatching.filter { $0.state == .resume && !leaving.contains($0.id) } ?? []
    }

    // the card leaves as soon as the menu closes, not after the server
    // replies; a failed request brings it back
    private func remove(_ entry: ContinueWatchingEntry) {
        guard !leaving.contains(entry.id) else { return }
        withAnimation(reduceMotion ? Motion.easeOut(0.2) : Motion.removal) {
            _ = leaving.insert(entry.id)
        }
        Task {
            do {
                try await store.removeFromContinueWatching(entry)
            } catch {
                withAnimation(reduceMotion ? Motion.easeOut(0.2) : Motion.removal) {
                    _ = leaving.remove(entry.id)
                }
                haptics.play(.failure)
                removalError = error.localizedDescription
                return
            }
            haptics.play(.remove)
            // the store dropped it already; clear the id so the title can
            // come back the next time it is watched
            leaving.remove(entry.id)
        }
    }

    /// Mobile's content inset: clear of the floating tab bar at the bottom,
    /// or just the home indicator when the tabs sit at the top (roomy iPad).
    private var endClearance: CGFloat { metrics.endClearance(bottomInset: bottomInset) }

    private var firstRailGap: CGFloat { metrics.homeFirstRailGap }
    private var railGap: CGFloat { metrics.isRoomy ? 32 : 20 }

    @ViewBuilder private var hero: some View {
        if let featured = store.content?.featured, !featured.isEmpty {
            HeroCarousel(items: featured, metrics: metrics, signIn: signIn, loadsAhead: topReady) { heroDrawn = true }
        } else if store.error != nil {
            HomeMessage(
                title: signedIn ? "Could not load your library" : "Featured titles are unavailable",
                message: "Check your connection and try again."
            ) {
                Button("Try again") { Task { await store.refresh() } }
                    .navigatorButton(.primary)
                    .accessibilityIdentifier("home-retry")
            }
        } else if loads(.recent) {
            HomeLoadingHero(metrics: metrics)
        } else {
            HomeMessage(
                title: signedIn ? "Nothing in your library yet" : "Browse movies and TV shows",
                message: signedIn ? "Add movies and shows to your Jellyfin server. Navigator shows titles that have an IMDb ID." : nil
            ) {
                #if os(iOS)
                // a server with only channels is not empty.
                if signedIn, model.liveTV?.isAvailable == true {
                    Button("Open Live TV") { router.tab = .liveTV }
                        .navigatorButton(.primary)
                        .accessibilityIdentifier("home-open-live-tv")
                }
                #endif
            }
        }
    }

    private func catalogs(_ sections: [CatalogSection]) -> some View {
        let loading = loads(.recent) || loads(.catalogs)
        return VStack(alignment: .leading, spacing: railGap) {
            ForEach(sections) { section in
                MediaSection(title: section.name, id: railID(section), metrics: metrics,
                             items: section.items, gutter: metrics.homeRailGutter) { entry in
                    // A title the library lacks opens the provider's title page.
                    MediaCard(item: entry.homeItem, width: metrics.posterWidth,
                              catalog: entry.libraryItemID == nil ? entry : nil,
                              catalogPoster: entry.title.poster, preferPressScale: true,
                              zoomSource: "\(section.id)-\(entry.id)",
                              artworkTitle: showsServerArtwork(section) ? nil : entry.title)
                }
                // Mobile rails keep 4 points under the cards for the press lift.
                .padding(.bottom, 4)
            }
            if loading { HomeLoadingPosters(metrics: metrics) }
        }
        .padding(.top, sections.isEmpty && !loading ? 0 : firstRailGap)
        .padding(.bottom, Spacing.s)
        .task(id: "\(sections.map(\.id))-\(sections.map(\.items.count))-\(model.metadataSettings.tmdbRevision)-\(topReady)") {
            guard topReady else { return }
            await warmPosters(sections)
        }
    }

    /// Gets every rail's card art ready (`CardArtWarmer`). A second pass
    /// picks up card art that landed after the rows published.
    private func warmPosters(_ sections: [CatalogSection]) async {
        let rows = sections.filter { !showsServerArtwork($0) }.map { $0.items.map(\.title) }
        await CardArtWarmer.warm(rows: rows, client: model.metadataSettings.client, cardWidth: metrics.posterWidth,
                                 scale: displayScale)
        guard (try? await Task.sleep(for: .seconds(4))) != nil else { return }
        await CardArtWarmer.warm(rows: rows, client: model.metadataSettings.client, cardWidth: metrics.posterWidth,
                                 scale: displayScale)
    }

    /// With Jellyfin as the source, the library rows show the server's own
    /// posters as it draws them.
    private func showsServerArtwork(_ section: CatalogSection) -> Bool {
        section.id.hasPrefix("jellyfin:") && model.metadataSettings.preferences.usesLibraryMetadata
    }

    private func railID(_ section: CatalogSection) -> String {
        switch section.id {
        case "jellyfin:recent-movies": "movies"
        case "jellyfin:recent-shows": "shows"
        default: section.id
        }
    }

}

enum HomeScrollSpace: Hashable {
    case viewport
}

private struct HomeMessage<Action: View>: View {
    let title: String
    let message: String?
    @ViewBuilder let action: Action

    var body: some View {
        VStack(spacing: Spacing.l) {
            Text(title)
                .navigatorFont(.sectionTitle)
                .accessibilityAddTraits(.isHeader)
            if let message {
                Text(message)
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
            }
            action
        }
        .multilineTextAlignment(.center)
        .padding(.horizontal, Spacing.xxxl)
        .padding(.top, 64)
        .frame(maxWidth: .infinity, minHeight: 380)
    }
}

/// The hero's loading stand-in. It repeats `HeroCarousel`'s stack, slots and
/// gaps, so each shape sits where the real control lands.
private struct HomeLoadingHero: View {
    let metrics: LayoutMetrics

    var body: some View {
        VStack(alignment: metrics.isWide ? .leading : .center, spacing: 0) {
            // no logo block: logos vary in shape, so a block where one lands
            // reads as one more blink when it swaps. the fixed-size facts,
            // play button and dot rail keep their silhouettes.
            LoadingLine(role: metrics.isWide ? .metadataWide : .metadata, width: min(metrics.logoSize.width, 190), height: 12)
            if metrics.isWide {
                VStack(alignment: .leading, spacing: 0) {
                    LoadingLine(role: .heroDescription, width: metrics.heroCopyWidth, height: 12)
                    LoadingLine(role: .heroDescription, width: metrics.heroCopyWidth * 0.7, height: 12)
                }
                .padding(.top, Spacing.m)
            }
            HStack(spacing: Spacing.m) {
                Capsule().fill(Palette.skeleton)
                    .frame(width: ControlMetrics.pillMinWidth, height: ControlMetrics.minHeight)
                Circle().fill(Palette.skeleton)
                    .frame(width: ControlMetrics.minHeight, height: ControlMetrics.minHeight)
            }
            .padding(.top, 18)
            // the dots stay centered under leading copy too, as in the hero.
            Capsule().fill(Palette.skeleton)
                .frame(width: PageDots.width(count: HomeLayout.heroLimit), height: PageDots.pillHeight)
                .frame(height: ControlMetrics.railHeight)
                .padding(.top, 12)
                .frame(maxWidth: .infinity)
        }
        .padding(.horizontal, metrics.heroPadding)
        .padding(.bottom, metrics.heroBottomGap)
        .frame(height: metrics.heroHeight, alignment: .bottom)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading featured titles")
        .accessibilityIdentifier("home-loading-hero")
    }
}

/// The rows under the loading hero: Continue Watching when one will show,
/// then a poster row, at the feed's own gaps.
private struct HomeLoadingRails: View {
    let metrics: LayoutMetrics
    let resume: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if resume { HomeLoadingResume(metrics: metrics) }
            HomeLoadingPosters(metrics: metrics)
                .padding(.top, metrics.homeFirstRailGap)
        }
    }
}

/// The Continue Watching row while it loads.
private struct HomeLoadingResume: View {
    let metrics: LayoutMetrics

    var body: some View {
        HomeLoadingRail(metrics: metrics, cardWidth: metrics.continueWidth) {
            RoundedRectangle(cornerRadius: Radius.card, style: .continuous)
                .fill(Palette.skeleton)
                .frame(width: metrics.continueWidth, height: (metrics.continueWidth * 9 / 16).rounded())
        }
        .padding(.top, metrics.homeFirstRailGap)
        .padding(.bottom, 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading Continue Watching")
        .accessibilityIdentifier("home-loading-continue")
    }
}

/// A poster row while it loads.
private struct HomeLoadingPosters: View {
    let metrics: LayoutMetrics

    var body: some View {
        HomeLoadingRail(metrics: metrics, cardWidth: metrics.posterWidth) {
            PosterCardSkeleton(width: metrics.posterWidth)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading catalogs")
        .accessibilityIdentifier("home-loading-catalogs")
    }
}

/// A loading `MediaSection`: a heading bar and enough cards to run past the edge.
private struct HomeLoadingRail<Card: View>: View {
    let metrics: LayoutMetrics
    let cardWidth: CGFloat
    @ViewBuilder let card: Card

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.m) {
            LoadingLine(role: metrics.sectionTitleRole, width: 144, height: 18)
            HStack(alignment: .top, spacing: metrics.railSpacing) {
                ForEach(0..<Int(ceil(metrics.width / (cardWidth + metrics.railSpacing))), id: \.self) { _ in card }
            }
            .fixedSize(horizontal: true, vertical: false)
        }
        .padding(.leading, metrics.homeRailGutter)
        .frame(width: metrics.width, alignment: .leading)
        .clipped()
    }
}

/// A bar centered on one line of `role`, as tall as that line at every text
/// size, so the text that replaces it does not move what is below.
private struct LoadingLine: View {
    let role: TypeRole
    let width: CGFloat
    let height: CGFloat

    var body: some View {
        Text(verbatim: " ")
            .navigatorFont(role)
            .hidden()
            .frame(width: width)
            .overlay { Capsule().fill(Palette.skeleton).frame(height: height) }
    }
}

extension CatalogEntry {
    /// The title's public metadata, as mobile's title query reads it: the
    /// cached copy at once, then a fresh one. Home copy (genres, logo) comes
    /// from this, not from the library summary.
    /// `metadata` is the selected provider's client, so the copy matches the
    /// title page.
    @MainActor
    func loadHomeDetail(metadata: MetadataClient, _ update: (CatalogTitle) -> Void) async {
        // With Jellyfin as the source, a library title already carries the
        // server's copy and artwork. A provider copy would replace them.
        if metadata.usesLibraryMetadata, libraryItemID != nil { return }
        if let cached = await metadata.cachedTitle(kind: title.kind, imdbID: title.id), !Task.isCancelled {
            update(cached)
        }
        if let fresh = try? await metadata.title(kind: title.kind, imdbID: title.id), !Task.isCancelled {
            update(fresh)
        }
    }

    /// The provider copy already in memory, so a hero slide or card made
    /// again draws it on its first frame. Nil where `loadHomeDetail` keeps
    /// the server's copy.
    @MainActor
    func memoryDetail(metadata: MetadataClient) -> CatalogTitle? {
        if metadata.usesLibraryMetadata, libraryItemID != nil { return nil }
        return metadata.memoryTitle(kind: title.kind, imdbID: title.id)
    }

    /// The router still accepts the library summary used by the title and player screens.
    var homeItem: MediaItem {
        MediaItem(id: libraryItemID ?? title.id, kind: title.kind == .movie ? .movie : .series,
                  name: title.name, overview: title.overview, year: title.year, officialRating: title.certification,
                  communityRating: title.imdbRating, genres: title.genres ?? [])
    }
}
