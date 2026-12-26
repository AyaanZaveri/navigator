import NavigatorKit
import SwiftUI

// parity: search.titles
struct SearchView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.displayScale) private var displayScale
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @ScaledMetric(relativeTo: .body) private var textScale = 1.0

    @State private var store = SearchStore()
    @State private var query = ""
    @State private var searchAttempt = 0
    @State private var lastSearch: SearchRequest?
    @State private var discoveryAttempt = 0
    @State private var finishedDiscovery: DiscoveryRequest?
    @State private var discoveryFailed = false
    @State private var scrollPosition = ScrollPosition(edge: .top)
    @FocusState private var editing: Bool
    #if os(iOS)
    @State private var channels: [LiveChannel] = []
    @State private var scrolled = false
    @Environment(\.horizontalSizeClass) private var sizeClass
    #endif

    var body: some View {
        let discovery = DiscoveryRequest(revision: model.metadataSettings.titleRevision, attempt: discoveryAttempt)
        let request = SearchRequest(term: term, discoveryRevision: discovery.revision,
                                    service: model.service.map(ObjectIdentifier.init), attempt: searchAttempt)
        GeometryReader { proxy in
            let layout = SearchLayout(metrics: LayoutMetrics(size: proxy.size), textScale: textScale)
            let shown = phase(for: request)
            #if os(iOS)
            page(layout: layout, phase: shown, discoveryReady: finishedDiscovery?.revision == discovery.revision)
                .onScrollGeometryChange(for: Bool.self) { geometry in
                    geometry.contentOffset.y > -geometry.contentInsets.top + 1
                } action: { _, away in
                    scrolled = away
                }
                .tabRootCollapses(scrolled)
                // the field and the chips stay put, as live tv's groups do, and
                // the results scroll under them.
                .modifier(PinnedOnTop { header(layout: layout, phase: shown) })
            #else
            VStack(spacing: 0) {
                VStack(alignment: .leading, spacing: Spacing.l) {
                    ScreenHeader(title: "Search")
                    toolbar(layout: layout, phase: shown)
                }
                .padding(.top, Spacing.m)
                .padding(.bottom, Spacing.xxl)
                .padding(.horizontal, layout.gutter)
                page(layout: layout, phase: shown, discoveryReady: finishedDiscovery?.revision == discovery.revision)
            }
            #endif
        }
        .foregroundStyle(Palette.foreground)
        .background(Palette.background)
        .task(id: discovery) { await loadDiscovery(discovery) }
        .task(id: request) {
            guard lastSearch != request else { return }
            await store.search(request.term, metadata: model.metadataSettings.client, library: model.service)
            if !Task.isCancelled { lastSearch = request }
        }
        #if os(iOS)
        // its own task: channels must not wait for the catalogs, and a
        // server without live tv is never asked.
        .task(id: ChannelRequest(term: term, available: model.liveTV?.isAvailable == true)) { await searchChannels() }
        #endif
        .onChange(of: term) { scrollPosition.scrollTo(edge: .top) }
        .onChange(of: router.tab) { _, tab in
            if tab != .search { editing = false }
        }
        #if os(iOS)
        .toolbar { if sizeClass != .regular { AccountToolbarItem() } }
        .tabBarRowControls { AccountPill() }
        .tabRootTitle("Search")
        // a phone's keyboard comes up where the tab bar is. ipad's is at the
        // top, over the title, and hiding it would pull the page up.
        .toolbarVisibility(editing && sizeClass != .regular ? .hidden : .automatic, for: .tabBar)
        #endif
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("search")
    }

    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    /// The scrolling part of the page: a heading or the channels, then the grid.
    private func page(layout: SearchLayout, phase: SearchStore.Phase, discoveryReady: Bool) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.m) {
                if term.isEmpty {
                    Text(discoveryTitle)
                        .navigatorFont(.sectionTitle)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("search-discovery-heading")
                }
                #if os(iOS)
                channelResults(layout: layout)
                #endif
                results(layout: layout, phase: phase, discoveryReady: discoveryReady)
                    .task(id: cardTitles.map(\.id)) {
                        // card art for the grid as results arrive, so cards draw composed.
                        let client = model.metadataSettings.client
                        await client.prefetchCardArtwork(cardTitles)
                        guard !Task.isCancelled else { return }
                        // the grid is one long row, so decode the first two screens.
                        await CardArtWarmer.warm(rows: [cardTitles], client: client, cardWidth: layout.cardWidth,
                                                 scale: displayScale, memory: 24, lookedUp: true)
                    }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, layout.gutter)
            #if os(iOS)
            // ipad: with the header's own 8, as far under the field as the grid is under library's chips.
            .padding(.top, sizeClass == .regular ? TabRootBar.controlsGap - Spacing.s : Spacing.l)
            #endif
            .padding(.bottom, Spacing.xxl)
        }
        .scrollPosition($scrollPosition)
        .scrollDismissesKeyboard(.immediately)
        .accessibilityIdentifier("search-results")
    }

    private var discoveryTitle: String {
        store.discovery?.name ?? (model.metadataSettings.preferences.provider == .tmdb ? "Trending movies" : "Popular movies")
    }

    private func phase(for request: SearchRequest) -> SearchStore.Phase {
        if request.term.isEmpty { return .idle }
        if store.results.term != request.term { return .loading }
        if lastSearch != request, store.phase == .idle { return .loading }
        return store.phase
    }

    #if os(iOS)
    // parity: platform.page-headers
    /// What stays over the results: the field and the type chips.
    private func header(layout: SearchLayout, phase: SearchStore.Phase) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if layout.horizontalToolbar {
                HStack(spacing: sizeClass == .regular ? layout.gap : Spacing.xl) {
                    field.frame(width: sizeClass == .regular ? layout.gridFieldWidth : layout.fieldWidth)
                    typeChips(phase)
                }
                .padding(.horizontal, layout.gutter)
                .padding(.top, TabRootBar.contentGap(sizeClass))
            } else {
                field
                    .frame(maxWidth: layout.fieldWidth)
                    .padding(.horizontal, layout.gutter)
                    .padding(.top, TabRootBar.contentGap(sizeClass))
                if showsFilters(phase) {
                    ScrollView(.horizontal) {
                        typeChips(phase).padding(.horizontal, layout.gutter)
                    }
                    .filterChipRow()
                    .padding(.top, Spacing.m)
                }
            }
        }
        .padding(.bottom, Spacing.s)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The type filter in the chips every tab uses. While a search runs,
    /// skeletons hold the row's place, so the grid does not drop when the
    /// chips arrive.
    @ViewBuilder private func typeChips(_ phase: SearchStore.Phase) -> some View {
        if showsFilters(phase) {
            let ready = hasFilters
            HStack(spacing: Spacing.s) {
                ForEach(SearchFilter.allCases, id: \.self) { filter in
                    let (label, spoken) = filterNames(filter)
                    if ready {
                        FilterChip(selected: store.filter == filter, accessibilityLabel: spoken, identifier: "search-filter-\(filter.rawValue)",
                                   compact: true) {
                            // the chip animates itself; the grid swaps at once.
                            withAnimation(nil) { selectFilter(filter) }
                        } label: { ink in
                            FilterChipText(title: label, ink: ink)
                        }
                    } else {
                        FilterChipPlaceholder(title: label)
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Result type")
            .accessibilityIdentifier("search-filters")
        }
    }
    #else
    private func toolbar(layout: SearchLayout, phase: SearchStore.Phase) -> some View {
        HStack(spacing: Spacing.xl) {
            field.frame(width: layout.fieldWidth)
            if showsFilters(phase) {
                HStack(spacing: Spacing.s) {
                    ForEach(SearchFilter.allCases, id: \.self) { filter in
                        let (label, spoken) = filterNames(filter)
                        Button { selectFilter(filter) } label: { Text(label).navigatorFont(.control) }
                            .navigatorButton(store.filter == filter ? .secondary : .outline)
                            .accessibilityLabel(spoken)
                            .accessibilityIdentifier("search-filter-\(filter.rawValue)")
                    }
                }
                .frame(width: layout.filterWidth)
                .accessibilityIdentifier("search-filters")
                // holds the filters' place while a search runs.
                .opacity(hasFilters ? 1 : 0)
                .disabled(!hasFilters)
            }
        }
    }
    #endif

    /// Whether the results on screen can be filtered.
    private var hasFilters: Bool {
        !term.isEmpty && store.results.term == term && [.results, .empty, .filteredEmpty].contains(store.phase)
    }

    private func showsFilters(_ phase: SearchStore.Phase) -> Bool { hasFilters || phase == .loading }

    private var field: some View {
        SearchField(
            title: hasLiveTV ? "Search movies, TV shows and channels" : "Search movies and TV shows",
            prompt: hasLiveTV ? "Search titles and channels" : "Search titles",
            text: Binding(get: { query }, set: { query = String($0.prefix(300)) }),
            identifier: "search", focus: $editing
        )
    }

    /// A type's label, and what VoiceOver reads with its count.
    private func filterNames(_ filter: SearchFilter) -> (label: String, spoken: String) {
        let label: String
        let count: Int
        switch filter {
        case .all: (label, count) = ("All", store.results.all.count)
        case .movie: (label, count) = ("Movies", store.results.movieCount)
        case .series: (label, count) = ("TV shows", store.results.seriesCount)
        }
        return (label, "\(label), \(count) \(count == 1 ? "title" : "titles")")
    }

    private func selectFilter(_ filter: SearchFilter) {
        guard filter != store.filter else { return }
        store.selectFilter(filter)
        scrollPosition.scrollTo(edge: .top)
    }

    /// The titles the grid shows: the results, else the discovery row.
    private var cardTitles: [CatalogTitle] {
        let results = store.results.items(for: store.filter)
        return (results.isEmpty ? store.discovery?.items ?? [] : results).map(\.title)
    }

    @ViewBuilder
    private func results(layout: SearchLayout, phase: SearchStore.Phase, discoveryReady: Bool) -> some View {
        switch phase {
        case .idle:
            if !discoveryReady {
                skeletons(layout: layout, label: "Loading movies", identifier: "search-loading-discovery")
            } else if let discovery = store.discovery, !discovery.items.isEmpty {
                grid(discovery.items, layout: layout)
                if discoveryFailed { discoveryRetry(message: "Could not refresh movies.") }
            } else if discoveryFailed {
                discoveryRetry(message: "Movies are unavailable.")
            } else {
                Text("No movies to show. Search for a title.")
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
            }
        case .results:
            let entries = store.results.items(for: store.filter)
            // While more results arrive, skeleton cards finish the last row
            // and add one more, in the grid itself, so nothing shifts.
            grid(entries, layout: layout,
                 placeholders: store.isSearching ? (layout.columns - entries.count % layout.columns) % layout.columns + layout.columns : 0)
            if store.isSearching {
                Color.clear
                    .frame(height: 0)
                    .accessibilityElement()
                    .accessibilityLabel("Finding more titles")
                    .accessibilityIdentifier("search-loading-more")
            }
        case .loading:
            skeletons(layout: layout, label: "Searching titles", identifier: "search-loading")
        case .failed, .filteredEmpty, .empty:
            // the channels above are an answer; "No titles found" under them reads as a failure.
            if phase != .empty || !showsChannels { emptyState(phase) }
        }
    }

    private var hasLiveTV: Bool {
        #if os(iOS)
        model.liveTV?.isAvailable == true
        #else
        false
        #endif
    }

    private var showsChannels: Bool {
        #if os(iOS)
        !term.isEmpty && !channels.isEmpty && store.filter == .all
        #else
        false
        #endif
    }

    #if os(iOS)
    /// Channels in a rail over the titles: one row, however many match, so
    /// the titles stay on the first screen.
    @ViewBuilder private func channelResults(layout: SearchLayout) -> some View {
        if showsChannels {
            MediaSection(title: "Channels", id: "search-channels", metrics: layout.metrics, items: channels, gutter: layout.gutter) { channel in
                LiveChannelCard(channel: channel, width: LiveChannelCard.width(layout.metrics), lineup: channels, onOpen: { editing = false })
            }
            // the rail runs to the screen edges and brings its own gutter.
            .padding(.horizontal, -layout.gutter)
            .padding(.bottom, Spacing.m)
            if phaseHasTitles {
                Text("Titles")
                    .navigatorFont(.sectionTitle)
                    .accessibilityAddTraits(.isHeader)
            }
        }
    }

    private var phaseHasTitles: Bool { store.results.term != term || store.phase == .results || store.phase == .loading }

    private func searchChannels() async {
        guard !term.isEmpty, hasLiveTV, let live = model.liveTV else { channels = []; return }
        guard (try? await Task.sleep(for: .milliseconds(300))) != nil else { return }
        let found = (try? await live.search(term)) ?? []
        guard !Task.isCancelled else { return }
        channels = found
        // the names show first; what is on fills in under them.
        let current = await live.withCurrentPrograms(found)
        if !Task.isCancelled { channels = current }
    }
    #endif

    private func discoveryRetry(message: String) -> some View {
        VStack(alignment: .leading, spacing: Spacing.m) {
            Text(message)
                .navigatorFont(.caption)
                .foregroundStyle(Palette.mutedForeground)
            Button("Try again") { discoveryAttempt += 1 }
                .navigatorButton(.secondary)
                .accessibilityIdentifier("search-discovery-retry")
        }
    }

    private func grid(_ entries: [CatalogEntry], layout: SearchLayout, placeholders: Int = 0) -> some View {
        LazyVGrid(
            columns: Array(repeating: GridItem(.fixed(layout.cardWidth), spacing: layout.gap, alignment: .topLeading), count: layout.columns),
            alignment: .leading,
            spacing: Spacing.xxl
        ) {
            ForEach(entries) { entry in
                MediaCard(item: entry.title.mediaSummary, width: layout.cardWidth, showType: layout.cardWidth >= 132,
                          titleLines: 2, catalog: entry, onOpen: { editing = false }, artworkTitle: entry.title)
            }
            ForEach(0..<placeholders, id: \.self) { _ in
                PosterCardSkeleton(width: layout.cardWidth)
                    .accessibilityHidden(true)
            }
        }
    }

    /// A full grid of skeleton cards, enough rows to fill the screen, in the
    /// results grid's own columns and spacing, so the cards land in place.
    private func skeletons(layout: SearchLayout, label: String, identifier: String) -> some View {
        grid([], layout: layout, placeholders: layout.columns * layout.skeletonRows)
            .allowsHitTesting(false)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(label)
            .accessibilityIdentifier(identifier)
    }

    private func emptyState(_ phase: SearchStore.Phase) -> some View {
        let title: String
        let hint: String
        switch phase {
        case .failed: (title, hint) = ("Search is unavailable", "Check your connection and try again.")
        case .filteredEmpty: (title, hint) = ("No results for this type", "Choose another result type.")
        default: (title, hint) = ("No titles found", "Try another title or spelling.")
        }
        return VStack(spacing: Spacing.m) {
            LucideIcon(.search, size: 24)
                .foregroundStyle(Palette.mutedForeground)
                .frame(width: 48, height: 48)
                .background(Palette.muted, in: RoundedRectangle(cornerRadius: Radius.largeButton))
            Text(title)
                .navigatorFont(.sectionTitle)
                .accessibilityAddTraits(.isHeader)
            Text(hint)
                .navigatorFont(.caption)
                .foregroundStyle(Palette.mutedForeground)
                .frame(maxWidth: 320)
            FlowLayout(spacing: Spacing.s) {
                if phase == .failed {
                    Button("Try again") { searchAttempt += 1 }
                        .navigatorButton(.outline)
                        .accessibilityIdentifier("search-retry")
                }
                if phase == .filteredEmpty {
                    Button("Show all types") {
                        haptics.play(.selection)
                        selectFilter(.all)
                    }
                        .navigatorButton(.outline)
                        .accessibilityIdentifier("search-show-all")
                }
                Button("Browse titles") {
                    editing = false
                    router.tab = .home
                }
                .navigatorButton(.secondary)
                .accessibilityIdentifier("search-browse")
            }
            .padding(.top, Spacing.xs)
        }
        .multilineTextAlignment(.center)
        .padding(.horizontal, Spacing.s)
        .padding(.vertical, Spacing.xxxl)
        .frame(maxWidth: .infinity, minHeight: 260)
        .accessibilityIdentifier("search-empty-state")
    }

    private func loadDiscovery(_ request: DiscoveryRequest) async {
        guard finishedDiscovery != request else { return }
        do {
            try await store.loadDiscovery(metadata: model.metadataSettings.client)
            try Task.checkCancellation()
            discoveryFailed = false
        } catch {
            guard !Task.isCancelled else { return }
            discoveryFailed = true
        }
        finishedDiscovery = request
    }
}

private struct SearchRequest: Equatable {
    let term: String
    let discoveryRevision: Int
    let service: ObjectIdentifier?
    let attempt: Int
}

private struct ChannelRequest: Equatable {
    let term: String
    let available: Bool
}

private struct DiscoveryRequest: Equatable {
    let revision: Int
    let attempt: Int
}

private struct SearchLayout {
    let metrics: LayoutMetrics
    let textScale: CGFloat

    private var grid: PosterGridLayout { PosterGridLayout(metrics: metrics, textScale: textScale) }
    var gutter: CGFloat { grid.gutter }
    var gap: CGFloat { grid.gap }
    var width: CGFloat { grid.width }
    var columns: Int { grid.columns }
    var cardWidth: CGFloat { grid.cardWidth }

    /// Rows of skeleton cards that fill a screen below the search field.
    var skeletonRows: Int {
        let row = cardWidth * 1.5 + 48 + Spacing.xxl
        return max(3, Int(ceil(metrics.height / row)))
    }

    var horizontalToolbar: Bool { LayoutMetrics.isTV || (width >= 720 && textScale <= 1.3) }
    /// Room for the type filter beside the field.
    var filterWidth: CGFloat { LayoutMetrics.isTV ? 530 : 320 }
    #if os(iOS)
    /// End the field on a poster edge. Keep room for the filters even
    /// before typing, so the field stays still when results arrive.
    var gridFieldWidth: CGFloat {
        let span = min(4, columns / 2)
        return CGFloat(span) * (cardWidth + gap) - gap
    }
    #endif

    var fieldWidth: CGFloat {
        min(560, horizontalToolbar ? width - filterWidth - Spacing.xl : width)
    }
}

extension CatalogTitle {
    var mediaSummary: MediaItem {
        MediaItem(id: id, kind: kind == .movie ? .movie : .series, name: name,
                  overview: overview, year: year, officialRating: certification,
                  communityRating: imdbRating, genres: genres ?? [])
    }
}
