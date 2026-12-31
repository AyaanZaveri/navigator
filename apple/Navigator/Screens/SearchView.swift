import NavigatorKit
import SwiftUI

// parity: search.titles, search.live-tv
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
    @State private var info: LiveProgramInfo?
    /// A search that came for its later programs.
    @State private var laterFirst: String?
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
                // the field and the filter stay put, as live tv's groups do, and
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
        // its own task: live tv must not wait for the catalogs, and a
        // server without it is never asked.
        .task(id: LiveSearchRequest(term: term, available: hasLiveTV)) {
            guard hasLiveTV else { return }
            // before the first letter, so the first letter has an answer.
            await model.liveTV?.prepareSearch(opened: true)
            await model.liveTV?.search(term)
        }
        .sheet(item: $info) { LiveProgramSheet(info: $0) }
        .onChange(of: router.liveSearch, initial: true) { _, term in
            guard let term else { return }
            store.selectFilter(.live)
            query = term
            laterFirst = term
            router.liveSearch = nil
        }
        #endif
        .onChange(of: term) { scrollPosition.scrollTo(edge: .top) }
        .onChange(of: router.tab) { _, tab in
            if tab != .search { editing = false }
        }
        #if os(iOS)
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

    /// The scrolling part of the page: a heading or live TV, then the grid.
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
                if showsLiveOnly { liveResults(layout: layout) } else if livePlace == .first { liveRows(layout: layout) }
                #endif
                if !showsLiveOnly {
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
                    #if os(iOS)
                    if livePlace == .last { liveRows(layout: layout).padding(.top, Spacing.xl) }
                    #endif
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
    /// What stays over the results: the field and the type filter.
    private func header(layout: SearchLayout, phase: SearchStore.Phase) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if layout.horizontalToolbar {
                HStack(spacing: sizeClass == .regular ? layout.gap : Spacing.xl) {
                    field.frame(width: sizeClass == .regular ? layout.gridFieldWidth : layout.fieldWidth)
                    if showsFilters(phase) {
                        // side by side, two capsules of different heights look like a mistake.
                        typeFilter(height: ControlMetrics.fieldHeight)
                            .frame(width: sizeClass == .regular ? layout.gridFilterWidth : layout.filterWidth)
                    }
                }
                .padding(.horizontal, layout.gutter)
                .padding(.top, TabRootBar.contentGap(sizeClass))
            } else {
                field
                    .frame(maxWidth: layout.fieldWidth)
                    .padding(.horizontal, layout.gutter)
                    .padding(.top, TabRootBar.contentGap(sizeClass))
                if showsFilters(phase) {
                    typeFilter()
                        .frame(maxWidth: layout.fieldWidth)
                        .padding(.horizontal, layout.gutter)
                        .padding(.top, Spacing.m)
                }
            }
        }
        .padding(.bottom, Spacing.s)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The type filter. One of a few short choices is always on, so it is a
    /// segmented control and not chips, and it is as wide as the field.
    // it stays while a search runs, so nothing blinks from one letter to the next.
    private func typeFilter(height: CGFloat = ControlMetrics.railHeight) -> some View {
        SegmentedControl(title: "Result type", identifier: "search-filters", segments: filters.map { filter in
            let (label, spoken) = filterNames(filter)
            return .init(value: filter, label: label, spoken: spoken, identifier: "search-filter-\(filter.rawValue)")
        }, selection: store.filter, height: height, select: selectFilter)
    }
    #else
    private func toolbar(layout: SearchLayout, phase: SearchStore.Phase) -> some View {
        HStack(spacing: Spacing.xl) {
            field.frame(width: layout.fieldWidth)
            if showsFilters(phase) {
                HStack(spacing: Spacing.s) {
                    ForEach(filters, id: \.self) { filter in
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

    private var filters: [SearchFilter] { SearchFilter.allCases.filter { $0 != .live || hasLiveTV } }

    /// Whether the results on screen can be filtered.
    private var hasFilters: Bool {
        !term.isEmpty && store.results.term == term && [.results, .empty, .filteredEmpty].contains(store.phase)
    }

    private func showsFilters(_ phase: SearchStore.Phase) -> Bool { hasFilters || phase == .loading }

    private var field: some View {
        SearchField(
            title: hasLiveTV ? "Search movies, TV shows and live TV" : "Search movies and TV shows",
            prompt: hasLiveTV ? "Search titles and live TV" : "Search titles",
            text: Binding(get: { query }, set: { query = String($0.prefix(300)) }),
            identifier: "search", focus: $editing
        )
    }

    /// A type's label, and what VoiceOver reads with its count.
    // the counts are the last search's until this one has an answer.
    private func filterNames(_ filter: SearchFilter) -> (label: String, spoken: String) {
        let (label, counted) = countedNames(filter)
        return (label, hasFilters || (filter == .live && showsLiveOnly) ? counted : label)
    }

    private func countedNames(_ filter: SearchFilter) -> (label: String, spoken: String) {
        let label: String
        let count: Int
        switch filter {
        case .all: (label, count) = ("All", store.results.all.count)
        case .movie: (label, count) = ("Movies", store.results.movieCount)
        case .series: (label, count) = ("TV shows", store.results.seriesCount)
        case .live:
            #if os(iOS)
            let count = live?.results.count ?? 0
            #else
            let count = 0
            #endif
            return ("Live TV", "Live TV, \(count) \(count == 1 ? "result" : "results")")
        }
        return (label, "\(label), \(count) \(count == 1 ? "title" : "titles")")
    }

    private func selectFilter(_ filter: SearchFilter) {
        guard filter != store.filter else { return }
        store.selectFilter(filter)
        #if os(iOS)
        laterFirst = nil
        #endif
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
            // live tv above is an answer; "No titles found" under it reads as a failure.
            if phase != .empty || livePlace == .none { emptyState(phase) }
        }
    }

    private var hasLiveTV: Bool {
        #if os(iOS)
        model.liveTV?.isAvailable == true
        #else
        false
        #endif
    }

    /// Only channels and programs: the Live TV filter is on.
    private var showsLiveOnly: Bool { !term.isEmpty && hasLiveTV && store.filter == .live }

    private enum LivePlace { case none, first, last }

    /// Where live TV's rows are beside the titles.
    private var livePlace: LivePlace {
        #if os(iOS)
        guard !term.isEmpty, store.filter == .all, let live else { return .none }
        if live.isWaiting(for: term) { return .first }
        guard !live.results.isEmpty else { return .none }
        if store.phase == .empty { return .first }
        // a word in a description is a weak answer, so it waits in the filter, unless there are no titles.
        guard live.results.hasNames else { return .none }
        // a team's whole name is no film's, so its next game does not wait for the titles.
        if store.phase == .failed || ((live.results.isOnNow || live.results.hasTeamGame) && !live.isLate) { return .first }
        // nothing is on yet, so a film of that name leads. which it is shows when the titles are here, and they come together.
        guard store.results.term == term, store.phase != .loading else { return .none }
        // rows that came late would push the titles down, so they go under them.
        return live.isLate || store.results.hasNamesake ? .last : .first
        #else
        return .none
        #endif
    }

    #if os(iOS)
    private var live: LiveSearchStore? { hasLiveTV ? model.liveTV?.finder : nil }

    /// The best of live TV beside the titles: a few rows, however many match, so the titles stay on the first screen.
    @ViewBuilder private func liveRows(layout: SearchLayout) -> some View {
        if let live {
            let isWaiting = live.isWaiting(for: term), hits = live.results.best(layout.liveRows), count = live.results.count
            VStack(alignment: .leading, spacing: Spacing.m) {
                HStack(spacing: Spacing.m) {
                    SectionHeader(title: "Live TV", metrics: layout.metrics)
                    Spacer(minLength: 0)
                    if !isWaiting, count > hits.count { showAllLive(count) }
                }
                if isWaiting {
                    liveGrid(SkeletonSlot.some(layout.liveRows), layout: layout) { _ in LiveSearchRowSkeleton() }
                        .allowsHitTesting(false)
                } else {
                    let lineup = lineup(hits), names = live.results.sharedNames
                    liveGrid(hits, layout: layout) { row($0, names: names, lineup: lineup) }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier(isWaiting ? "search-live-loading" : "search-live")
            .padding(.bottom, Spacing.m)
            if phaseHasTitles, livePlace == .first {
                SectionHeader(title: "Titles", metrics: layout.metrics)
            }
        }
    }

    /// Opens the Live TV filter.
    private func showAllLive(_ count: Int) -> some View {
        Button {
            haptics.play(.selection)
            editing = false
            selectFilter(.live)
        } label: {
            HStack(spacing: Spacing.xxs) {
                Text("Show all \(count)").monospacedDigit()
                LucideIcon(.chevronRight, size: 16, strokeWidth: 2)
            }
            .navigatorFont(.control)
            .foregroundStyle(Palette.mutedForeground)
            .fixedSize()
            .frame(minHeight: ControlMetrics.minHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(HeaderActionPressStyle())
        // a full touch target in a header that is only as high as its text.
        .padding(.vertical, -Spacing.m)
        .accessibilityLabel("Show all \(count) live TV results")
        .accessibilityIdentifier("search-live-all")
    }

    private var phaseHasTitles: Bool { store.results.term != term || store.phase == .results || store.phase == .loading }

    /// Everything live TV has for the search, in the parts a viewer thinks in.
    @ViewBuilder private func liveResults(layout: SearchLayout) -> some View {
        if let live {
            if live.isWaiting(for: term) {
                liveGrid(SkeletonSlot.some(12), layout: layout) { _ in LiveSearchRowSkeleton() }
                    .allowsHitTesting(false)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Searching live TV")
                    .accessibilityIdentifier("search-loading-live")
            } else if live.results.isEmpty {
                emptyState(title: "Nothing on live TV", hint: "Try a channel, a show or a team.", showsAll: true)
            } else {
                let names = live.results.sharedNames, startsWithPrograms = live.results.startsWithPrograms
                VStack(alignment: .leading, spacing: Spacing.xxl) {
                    if laterFirst == term { liveSection("Later", live.results.timetable, names: names, layout: layout) }
                    // the part that leads the rows beside the titles leads here too.
                    if startsWithPrograms { liveSection("On now", live.results.airing, names: names, layout: layout) }
                    liveSection("Channels", live.results.channels, names: names, layout: layout)
                    if !startsWithPrograms { liveSection("On now", live.results.airing, names: names, layout: layout) }
                    if laterFirst != term { liveSection("Later", live.results.timetable, names: names, layout: layout) }
                }
                .accessibilityIdentifier("search-live-results")
            }
        }
    }

    @ViewBuilder private func liveSection(_ title: String, _ hits: [LiveSearchHit], names: Set<String>, layout: SearchLayout) -> some View {
        if !hits.isEmpty {
            let lineup = lineup(hits)
            VStack(alignment: .leading, spacing: Spacing.m) {
                SectionHeader(title: title, metrics: layout.metrics)
                liveGrid(hits, layout: layout) { row($0, names: names, lineup: lineup) }
            }
        }
    }

    private func liveGrid<Item: Identifiable>(_ items: [Item], layout: SearchLayout, row: @escaping (Item) -> some View) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: layout.gap, alignment: .leading), count: layout.liveColumns),
                  alignment: .leading, spacing: Spacing.m) {
            ForEach(items) { row($0) }
        }
    }

    private func row(_ hit: LiveSearchHit, names: Set<String>, lineup: [LiveChannel]) -> some View {
        LiveSearchRow(hit: hit, isNameShared: names.contains(hit.channel.name), lineup: lineup, showInfo: { info = $0 }, onOpen: { editing = false })
    }

    /// Each channel once: one can have two programs that fit.
    private func lineup(_ hits: [LiveSearchHit]) -> [LiveChannel] {
        var seen: Set<String> = []
        return hits.map(\.channel).filter { seen.insert($0.id).inserted }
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
        switch phase {
        case .failed: emptyState(title: "Search is unavailable", hint: "Check your connection and try again.", retries: true)
        case .filteredEmpty: emptyState(title: "No results for this type", hint: "Choose another result type.", showsAll: true)
        default:
            hasLiveTV ? emptyState(title: "No results found", hint: "Try another title, channel or spelling.")
                : emptyState(title: "No titles found", hint: "Try another title or spelling.")
        }
    }

    private func emptyState(title: String, hint: String, retries: Bool = false, showsAll: Bool = false) -> some View {
        VStack(spacing: Spacing.m) {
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
                if retries {
                    Button("Try again") { searchAttempt += 1 }
                        .navigatorButton(.outline)
                        .accessibilityIdentifier("search-retry")
                }
                if showsAll {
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

private struct LiveSearchRequest: Equatable {
    let term: String
    let available: Bool
}

private struct DiscoveryRequest: Equatable {
    let revision: Int
    let attempt: Int
}

/// The place of one row that has not arrived.
private struct SkeletonSlot: Identifiable {
    let id: Int
    static func some(_ count: Int) -> [SkeletonSlot] { (0..<count).map(SkeletonSlot.init) }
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

    /// Live TV is one list on a phone, and has two or three columns on a wide screen, wide enough for a time and a channel on one line.
    var liveColumns: Int { grid.columns(minimum: 340, phoneLimit: 1) }
    /// The rows of live TV beside the titles.
    var liveRows: Int { liveColumns == 1 ? 3 : liveColumns * 2 }

    var horizontalToolbar: Bool { LayoutMetrics.isTV || (width >= 720 && textScale <= 1.3) }
    /// Room for the type filter beside the field: four segments, each with 12 beside "TV shows".
    var filterWidth: CGFloat { LayoutMetrics.isTV ? 530 : 360 * max(1, textScale) }
    #if os(iOS)
    /// End the field on a poster edge. Keep room for the filters even
    /// before typing, so the field stays still when results arrive.
    var gridFieldWidth: CGFloat {
        let span = min(4, columns / 2)
        return CGFloat(span) * (cardWidth + gap) - gap
    }

    /// The type filter ends on a poster edge too, over as few columns as its labels need.
    var gridFilterWidth: CGFloat {
        let left = columns - min(4, columns / 2)
        let span = min(left, Int(((filterWidth + gap) / (cardWidth + gap)).rounded(.up)))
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
