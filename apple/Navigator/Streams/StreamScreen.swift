import NavigatorKit
import SwiftUI

/// What the stream page shows: the item that plays, its versions and the
/// identity at the top of the page.
struct StreamRequest: Identifiable {
    let item: MediaItem
    let selection: StreamSelection
    let title: String
    let isMovie: Bool
    let episodeCode: String?
    let episodeTitle: String?
    let facts: TitleFacts.Content
    let synopsis: String?
    /// The synopsis is the show's because the episode has none ("About the show").
    let synopsisIsShow: Bool
    let artwork: ImageRef?
    let logo: ImageRef?
    /// For the plain logo light mode draws (`PlainLogos`).
    let plainTitle: PlainLogoTitle?

    var id: String { item.id }
}

extension StreamRequest {
    /// The movie, or the requested episode of the show on screen.
    @MainActor
    init(target: MediaItem, model: TitleModel, selection: StreamSelection) {
        let show = model.item
        item = target
        self.selection = selection
        title = show.name
        isMovie = !model.isSeries
        artwork = show.backdrop ?? show.poster
        logo = show.logo
        plainTitle = model.plainLogoTitle
        guard model.isSeries else {
            episodeCode = nil
            episodeTitle = nil
            facts = TitleFacts.Content(model: model)
            synopsis = model.details?.overview ?? show.overview
            synopsisIsShow = false
            return
        }
        let episode = model.seasonEpisodes.first { $0.id == target.id }
        let catalog = episode.flatMap(model.catalogEpisode)
        let coordinates = episode?.coordinates ?? EpisodeCoordinates(season: target.seasonNumber ?? 0, episode: target.episodeNumber ?? 0)
        episodeCode = coordinates.map { TitleFormat.episodeCode(season: $0.season, episode: $0.episode) }
        episodeTitle = catalog?.name ?? target.name
        var facts = TitleFacts.Content()
        if let day = TitleFormat.day(catalog?.releaseDate) ?? episode?.releaseDate {
            facts.release = TitleFormat.releaseDate(day)
        }
        facts.runtime = TitleFormat.runtime(catalog?.runtimeLabel) ?? target.runtimeMinutes.flatMap { TitleFormat.runtime("\($0)") }
        if let imdb = TitleFormat.rating(catalog?.imdbRating) {
            facts.imdb = imdb
        } else if let rating = TitleFormat.rating(catalog?.rating) {
            facts.rating = (rating, catalog?.ratingSource?.rawValue ?? "Episode")
        }
        facts.certification = model.details?.certification ?? show.officialRating
        self.facts = facts
        let own = (catalog?.overview ?? target.overview)?.trimmingCharacters(in: .whitespacesAndNewlines)
        if let own, !own.isEmpty {
            synopsis = own
            synopsisIsShow = false
        } else {
            synopsis = model.details?.overview ?? show.overview
            synopsisIsShow = synopsis != nil
        }
    }
}

/// The stream (version) page for a title with several files
/// (`mobile/components/details/stream-results-screen.tsx`).
///
/// It covers the title page: on a phone the artwork, the identity, the
/// Refresh and Filters rail and the cards scroll together under a
/// collapsing header; on a roomy, tall window the identity stays in a
/// column beside the results over the full backdrop. It rises from the
/// bottom while it settles from 94% (260 ms) and sinks back on close
/// (200 ms). A pan from a side edge, or anywhere on the iPad identity,
/// carries it away. Back closes the filter pane first.
struct StreamScreen: View {
    let request: StreamRequest
    let close: () -> Void
    let choose: (StreamRequest, JellyfinMediaSource) -> Void

    @Environment(AppModel.self) private var app
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.displayScale) private var displayScale
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// Seeded once from the request; Refresh replaces it.
    @State private var selection: StreamSelection
    @State private var filters: Set<String> = []
    @State private var filterPane = false
    @State private var refreshing = false
    @State private var header = TitleHeaderState()
    /// Whether the header's scroll edge effect shows. Kept apart from
    /// `header` so the page body updates only when it changes.
    @State private var scrollEdgeShown = false
    @State private var logoAnalysis: WordmarkAnalysis?
    @State private var presented = false
    @State private var dismissal = DismissDrag()

    private static let open = Animation.timingCurve(0.23, 1, 0.32, 1, duration: StreamLayout.pageDuration(closing: false))
    private static let shut = Animation.timingCurve(0.23, 1, 0.32, 1, duration: StreamLayout.pageDuration(closing: true))
    private static let space = "stream-content"

    init(request: StreamRequest, close: @escaping () -> Void, choose: @escaping (StreamRequest, JellyfinMediaSource) -> Void) {
        self.request = request
        self.close = close
        self.choose = choose
        _selection = State(initialValue: request.selection)
    }

    private var results: [JellyfinMediaSource] { selection.filtered(options: filters) }

    private var logoURL: URL? {
        request.logo.flatMap { app.service?.imageURL($0, maxWidth: 1280) }
    }

    var body: some View {
        GeometryReader { proxy in
            let page = StreamPageGeometry(proxy: proxy, hasArtwork: request.artwork != nil,
                                          fontScale: TypeRole.body.fontScale(at: dynamicTypeSize), logo: logoAnalysis)
            // The page lays out edge to edge and pads by the insets itself.
            pageBody(page)
                .background(Palette.background)
                .modifier(PagePresentation(presented: presented, drag: dismissal, size: page.window, reduceMotion: reduceMotion))
                #if os(iOS)
                .simultaneousGesture(dismissGesture(page), including: filterPane ? .subviews : .all)
                #else
                .onExitCommand(perform: back)
                #endif
                .ignoresSafeArea()
        }
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape) { back() }
        .accessibilityIdentifier("stream-selector")
        .onAppear {
            withAnimation(reduceMotion ? .easeOut(duration: 0.2) : Self.open) { presented = true }
        }
        .task(id: logoURL) {
            guard let logoURL else { return }
            logoAnalysis = ImagePipeline.shared.cachedWordmark(logoURL)
            if logoAnalysis == nil { logoAnalysis = await ImagePipeline.shared.wordmark(for: logoURL) }
        }
    }

    @ViewBuilder
    private func pageBody(_ page: StreamPageGeometry) -> some View {
        ZStack(alignment: .top) {
            if page.fullBackdrop {
                FullBackdrop(url: artworkURL(page), identity: request.item.id, columns: page.columns != nil)
            }
            if let columns = page.columns {
                HStack(alignment: .top, spacing: columns.gap) {
                    TabletIdentity(request: request, page: page, logoURL: logoURL)
                        .frame(width: columns.leftWidth)
                    resultsPane(page, columns: columns)
                }
                .padding(.leading, page.insets.leading + columns.inset)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            } else if filterPane {
                ScrollView {
                    filterContent(page, minHeight: page.window.height - page.toolbar.height - 12 - page.insets.bottom - 24)
                        .padding(.top, page.toolbar.height + 12)
                        .padding(.bottom, page.insets.bottom + 24)
                        .padding(.horizontal, page.sidePadding)
                        .underHeaderScrollEdge(height: page.toolbar.height)
                }
                .scrollIndicators(.hidden)
                .headerScrollEdge(height: page.toolbar.height, shown: true) { toolbar(page) }
            } else {
                singleColumn(page)
            }
            // The single column and the filter pane carry the header as
            // their scroll view's bar.
            if page.columns != nil {
                toolbar(page)
            }
        }
    }

    // MARK: Phone

    private func singleColumn(_ page: StreamPageGeometry) -> some View {
        ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: 0) {
                phoneHeader(page)
                if !request.isMovie {
                    VStack(alignment: .leading, spacing: Spacing.m) {
                        TitleFacts(content: request.facts)
                        if request.synopsisIsShow {
                            Text("About the show")
                                .navigatorFont(.caption)
                                .foregroundStyle(Palette.mutedForeground)
                        }
                        if let synopsis = request.synopsis, !synopsis.isEmpty {
                            Synopsis(text: synopsis, identifier: "stream-overview")
                        }
                    }
                    .padding(.horizontal, page.sidePadding)
                    .padding(.bottom, Spacing.xl)
                }
                rail(page)
                    .padding(.horizontal, page.sidePadding)
                    .padding(.bottom, Spacing.xs)
                resultList
                    .padding(.horizontal, page.sidePadding)
            }
            .padding(.bottom, page.insets.bottom + 20)
            .coordinateSpace(.named(Self.space))
            .underHeaderScrollEdge(height: page.toolbar.height)
        }
        .scrollIndicators(.hidden)
        .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y + $0.contentInsets.top } action: { _, offset in
            header.offset = offset
            let shown = header.progress(toolbarHeight: page.toolbar.height).surface > 0
            if shown != scrollEdgeShown { withAnimation(.easeOut(duration: 0.2)) { scrollEdgeShown = shown } }
        }
        .headerScrollEdge(height: page.toolbar.height, shown: scrollEdgeShown) { toolbar(page) }
        .accessibilityIdentifier("stream-results")
    }

    private func phoneHeader(_ page: StreamPageGeometry) -> some View {
        let artwork = request.artwork != nil && !page.fullBackdrop
        // Light mode sets episode text below the artwork, on the page
        // background, instead of over the half-washed, blurred lower band.
        // The artwork keeps most of its height so its blur has room to fade.
        let artworkAbove: CGFloat? = artwork && colorScheme == .light && !request.isMovie
            ? max(page.toolbar.height + 24, (page.artworkHeight * 0.8).rounded())
            : nil
        return StreamLargeTitle(request: request, header: header, page: page, logoURL: logoURL, space: Self.space)
            .padding(.horizontal, page.sidePadding)
            .padding(.top, artworkAbove.map { $0 - StreamArtworkStage.textOverlap } ?? page.toolbar.height + 12)
            .padding(.bottom, request.isMovie ? 24 : 16)
            .frame(maxWidth: .infinity, minHeight: page.artworkHeight, alignment: .bottom)
            .background(alignment: .top) {
                if artwork {
                    StreamArtworkStage(header: header, url: artworkURL(page), identity: request.item.id, artworkHeight: artworkAbove)
                }
            }
    }

    // MARK: iPad

    private func resultsPane(_ page: StreamPageGeometry, columns: StreamLayout.TabletColumns) -> some View {
        let trailing = page.insets.trailing + columns.inset
        return ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: 0) {
                if filterPane {
                    filterContent(page, minHeight: page.window.height - page.insets.top - 16 - page.insets.bottom - 20)
                        .padding(.top, 8)
                } else {
                    rail(page)
                        .padding(.bottom, Spacing.xs)
                    resultList
                }
            }
            .frame(width: columns.rightWidth, alignment: .leading)
            .padding(.trailing, trailing)
            .padding(.top, page.insets.top + 8)
            .padding(.bottom, page.insets.bottom + 20)
        }
        .scrollIndicators(.hidden)
        // The cards start at the column's leading edge, so clipping would
        // cut their glass shadow there.
        .scrollClipDisabled()
        .frame(width: columns.rightWidth + trailing)
        .accessibilityIdentifier("stream-tablet-results")
    }

    // MARK: Shared parts

    private func filterContent(_ page: StreamPageGeometry, minHeight: CGFloat) -> some View {
        StreamFilterPane(
            groups: selection.filterGroups,
            selected: $filters,
            resultCount: results.count,
            contentWidth: page.contentWidth,
            showsHeading: page.columns != nil,
            minHeight: minHeight,
            apply: { setFilterPane(false) }
        )
    }

    /// Refresh, then Filters: an icon until a filter is on, then the
    /// inverted glass with the count.
    private func rail(_ page: StreamPageGeometry) -> some View {
        HStack(spacing: filters.isEmpty ? 0 : Spacing.xs) {
            Button(action: refresh) {
                Group {
                    if refreshing {
                        ProgressView()
                    } else {
                        LucideIcon(.refreshCw, size: 18)
                    }
                }
            }
            .glassIconButton(compact: true)
            .disabled(refreshing)
            .accessibilityLabel(refreshing ? "Finding streams" : "Refresh streams")
            .accessibilityIdentifier("stream-refresh")

            FilterButton(count: filters.count) { setFilterPane(true) }
        }
        .padding(.leading, -Spacing.xs)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private var resultList: some View {
        let results = results
        if results.isEmpty {
            VStack(spacing: 10) {
                LucideIcon(.searchX, size: 30)
                    .foregroundStyle(Palette.mutedForeground)
                Text(filters.isEmpty ? "No streams found" : "No matching streams")
                    .navigatorFont(TypeRole.headline.face(.semibold))
                    .foregroundStyle(Palette.foreground)
                    .multilineTextAlignment(.center)
                Text(filters.isEmpty ? "Your Jellyfin server returned no versions for this title." : "Try a different filter.")
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
                    .multilineTextAlignment(.center)
                if !filters.isEmpty {
                    Button {
                        filters = []
                    } label: {
                        Text("Clear filters")
                            .navigatorFont(TypeRole.notice.face(.semibold))
                    }
                    .pillButton(.secondary)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 32)
            .padding(.bottom, 24)
        } else {
            LazyVStack(alignment: .leading, spacing: 0) {
                Text(selection.serverName)
                    .navigatorFont(TypeRole.bodyMedium.face(.bold))
                    .foregroundStyle(Palette.foreground)
                    .accessibilityAddTraits(.isHeader)
                    .padding(.vertical, Spacing.s)
                ForEach(results) { source in
                    StreamCard(source: source) { select(source) }
                        .padding(.bottom, Spacing.m)
                }
            }
        }
    }

    private func toolbar(_ page: StreamPageGeometry) -> some View {
        StreamToolbar(
            request: request,
            header: header,
            page: page,
            logoURL: logoURL,
            filterPane: filterPane,
            back: back
        )
    }

    private func artworkURL(_ page: StreamPageGeometry) -> URL? {
        app.artworkURL(request.artwork, points: max(page.window.width, page.artworkHeight * 16 / 9), scale: displayScale)
    }

    // MARK: Actions

    /// A card under a dismissal drag moves with the finger, so its button
    /// sees a tap on release. Ignore it.
    private func select(_ source: JellyfinMediaSource) {
        guard !dismissal.active, !dismissal.releasing, Date.now.timeIntervalSince(dismissal.ended) > 0.35 else { return }
        choose(request, source)
    }

    private func setFilterPane(_ open: Bool) {
        header.offset = 0
        filterPane = open
    }

    private func back() {
        if filterPane {
            setFilterPane(false)
        } else {
            dismiss()
        }
    }

    private func dismiss() {
        guard presented else { return }
        withAnimation(reduceMotion ? .easeOut(duration: 0.2) : Self.shut) {
            presented = false
        } completion: {
            close()
        }
    }

    private func refresh() {
        guard let service = app.service, !refreshing else { return }
        refreshing = true
        Task {
            defer { refreshing = false }
            guard let fresh = try? await service.loadMediaSources(for: request.item) else { return }
            selection = fresh
            let available = Set(fresh.filterGroups.flatMap { $0.options.map(\.id) })
            filters.formIntersection(available)
        }
    }

    #if os(iOS)
    private func dismissGesture(_ page: StreamPageGeometry) -> some Gesture {
        DragGesture(minimumDistance: 10, coordinateSpace: .global)
            .onChanged { value in
                let width = Double(page.window.width), height = Double(page.window.height)
                if dismissal.zone == nil {
                    let identity = page.columns.map { Double(page.insets.leading) + $0.inset + $0.leftWidth } ?? 0
                    dismissal.zone = StreamDismiss.zone(x: Double(value.startLocation.x), width: width, identityTrailing: identity)
                    dismissal.active = false
                }
                guard let zone = dismissal.zone else { return }
                if !dismissal.active {
                    switch StreamDismiss.intent(zone: zone, dx: value.translation.width, dy: value.translation.height) {
                    case .activate: dismissal.active = true
                    case .fail: dismissal.zone = []
                    case .wait: return
                    }
                }
                guard dismissal.active else { return }
                dismissal.offset = StreamDismiss.offset(x: value.translation.width, y: value.translation.height, width: width, height: height)
            }
            .onEnded { value in
                defer { dismissal.zone = nil }
                guard dismissal.active else { return }
                dismissal.active = false
                dismissal.ended = .now
                let width = Double(page.window.width), height = Double(page.window.height)
                let offset = dismissal.offset
                if StreamDismiss.shouldDismiss(x: offset.width, y: offset.height, vx: value.velocity.width, vy: value.velocity.height, width: width, height: height) {
                    let exit = StreamDismiss.exit(x: offset.width, y: offset.height, width: width, height: height)
                    withAnimation(.timingCurve(0.25, 0.1, 0.3, 1, duration: StreamDismiss.releaseDuration)) {
                        dismissal.offset = exit
                        dismissal.releasing = true
                    } completion: {
                        close()
                    }
                } else {
                    withAnimation(.interpolatingSpring(stiffness: 340, damping: 34)) { dismissal.offset = .zero }
                }
            }
    }
    #endif
}

// MARK: Geometry

/// Sizes for one layout pass of the stream page.
struct StreamPageGeometry {
    let window: CGSize
    let insets: EdgeInsets
    let column: StreamLayout.Column
    let columns: StreamLayout.TabletColumns?
    let fullBackdrop: Bool
    let roomy: Bool
    let contentWidth: CGFloat
    let movieWordmark: CGSize
    let tabletWordmark: CGSize
    let compact: (inset: Double, width: Double, height: Double)
    let fontScale: Double

    var toolbar: ArtworkToolbar { column.toolbar }
    var artworkHeight: CGFloat { column.artworkHeight }
    var sidePadding: CGFloat { insets.leading + column.sidePadding }

    init(proxy: GeometryProxy, hasArtwork: Bool, fontScale: Double, logo: WordmarkAnalysis?) {
        insets = proxy.safeAreaInsets
        window = CGSize(width: proxy.size.width + insets.leading + insets.trailing, height: proxy.size.height + insets.top + insets.bottom)
        self.fontScale = fontScale
        let safeWidth = Double(window.width - insets.leading - insets.trailing)
        let tablet = TitleLayout.isTablet(width: Double(window.width), height: Double(window.height))
        column = StreamLayout.column(safeWidth: safeWidth, height: Double(window.height), topInset: Double(insets.top),
                                     hasArtwork: hasArtwork, fontScale: fontScale, tablet: tablet)
        columns = StreamLayout.tabletColumns(safeWidth: safeWidth, availableHeight: Double(window.height) - column.toolbar.height - Double(insets.bottom),
                                             fontScale: fontScale, tablet: tablet)
        fullBackdrop = tablet && hasArtwork
        roomy = safeWidth >= 720
        contentWidth = columns?.rightWidth ?? column.contentWidth
        movieWordmark = StreamLayout.movieWordmark(contentWidth: Double(contentWidth), roomy: roomy, windowHeight: Double(window.height),
                                                   aspect: logo?.aspect, bounds: logo?.bounds)
        tabletWordmark = StreamLayout.movieWordmark(contentWidth: columns?.leftWidth ?? Double(contentWidth), roomy: true,
                                                    windowHeight: Double(window.height), aspect: logo?.aspect, bounds: logo?.bounds)
        compact = TitleLayout.compactWordmark(safeWidth: safeWidth, gutter: column.gutter, roomy: roomy,
                                              aspect: logo?.aspect, bounds: logo?.bounds, leadingTablet: false)
    }
}

/// The finger-tracking state of a dismissal drag.
struct DismissDrag {
    var zone: StreamDismiss.Zone?
    var active = false
    var releasing = false
    var offset: CGSize = .zero
    /// When the last dismissal drag let go.
    var ended = Date.distantPast
}

/// Rise from the bottom while scaling up from 94% with rounding corners;
/// follow a dismissal drag smaller and rounder. Reduce Motion fades.
private struct PagePresentation: ViewModifier {
    let presented: Bool
    let drag: DismissDrag
    let size: CGSize
    let reduceMotion: Bool

    func body(content: Content) -> some View {
        let motion = StreamLayout.pageMotion(progress: presented ? 1 : 0, reduceMotion: reduceMotion)
        let follow = StreamDismiss.motion(x: drag.offset.width, y: drag.offset.height, width: size.width, height: size.height, reduceMotion: reduceMotion)
        let scale = drag.releasing ? (reduceMotion ? 1 : 0.68) : motion.scale * follow.scale
        let radius = drag.releasing ? (reduceMotion ? 0 : 28) : max(motion.radius, follow.radius)
        content
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .scaleEffect(scale)
            .offset(x: drag.offset.width, y: drag.offset.height + (reduceMotion || presented ? 0 : size.height * 1.05))
            .opacity(reduceMotion ? motion.opacity : 1)
    }
}

// MARK: Identity

/// The phone identity: the movie wordmark, or the episode code, title and
/// show name. It fades as the compact title takes over.
private struct StreamLargeTitle: View {
    let request: StreamRequest
    let header: TitleHeaderState
    let page: StreamPageGeometry
    let logoURL: URL?
    let space: String

    var body: some View {
        let progress = header.progress(toolbarHeight: page.toolbar.height)
        Group {
            if request.isMovie {
                TitleWordmark(url: logoURL, title: request.title, plainTitle: request.plainTitle, slot: page.movieWordmark, alignment: .bottom,
                              canvasWidth: page.contentWidth, fallbackRole: .detailWordmarkFallback, fallbackColor: Palette.foreground)
                    .frame(maxWidth: .infinity)
            } else {
                VStack(alignment: .leading, spacing: Spacing.xs) {
                    if let code = request.episodeCode {
                        Text(code)
                            .navigatorFont(TypeRole.metadata.face(.semibold))
                            .foregroundStyle(Palette.mutedForeground)
                    }
                    Text(request.episodeTitle ?? request.title)
                        .navigatorFont(.largeTitle)
                        .foregroundStyle(Palette.foreground)
                        .accessibilityAddTraits(.isHeader)
                    if request.episodeTitle != nil {
                        Text(request.title)
                            .navigatorFont(.body)
                            .foregroundStyle(Palette.mutedForeground)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .opacity(1 - progress.title)
        .accessibilityHidden(progress.title >= 0.5)
        .accessibilityIdentifier("stream-selector-title")
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(space)) } action: { header.titleFrame = $0 }
    }
}

/// The identity column beside the iPad results: wordmark, episode, facts
/// and as much synopsis as fits.
private struct TabletIdentity: View {
    let request: StreamRequest
    let page: StreamPageGeometry
    let logoURL: URL?

    @State private var titleHeight: CGFloat?

    var body: some View {
        let lines = StreamLayout.tabletSynopsisLines(
            availableHeight: Double(page.window.height) - page.toolbar.height - Double(page.insets.bottom) - 24,
            titleHeight: titleHeight.map(Double.init) ?? Double(page.tabletWordmark.height) + (request.isMovie ? 56 : 160) * max(1, page.fontScale),
            fontScale: page.fontScale, movie: request.isMovie, showsFallbackLabel: request.synopsisIsShow
        )
        VStack(spacing: Spacing.l) {
            VStack(spacing: TitleLayout.identityGap(roomy: true)) {
                TitleWordmark(url: logoURL, title: request.title, plainTitle: request.plainTitle, slot: page.tabletWordmark, alignment: .center,
                              canvasWidth: page.columns.map { $0.leftWidth } ?? page.contentWidth,
                              fallbackRole: .detailWordmarkFallback, fallbackColor: Palette.foreground)
                    .accessibilityIdentifier("stream-selector-title")
                VStack(spacing: Spacing.s) {
                    if !request.isMovie, request.episodeCode != nil || request.episodeTitle != nil {
                        VStack(spacing: Spacing.xs) {
                            if let code = request.episodeCode {
                                Text(code)
                                    .navigatorFont(TypeRole.metadata.face(.semibold))
                                    .foregroundStyle(Palette.foreground)
                            }
                            if let title = request.episodeTitle {
                                Text(title)
                                    .navigatorFont(.streamEpisodeTitle)
                                    .foregroundStyle(Palette.foreground)
                                    .lineLimit(3)
                                    .accessibilityAddTraits(.isHeader)
                            }
                        }
                        .multilineTextAlignment(.center)
                    }
                    TitleFacts(content: request.facts, centered: true)
                }
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { titleHeight = $0 }
            if request.synopsisIsShow, lines > 0 {
                Text("About the show")
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
            }
            if let synopsis = request.synopsis, !synopsis.isEmpty, lines > 0 {
                Text(synopsis)
                    .navigatorFont(.synopsis)
                    .foregroundStyle(Palette.foreground)
                    .multilineTextAlignment(.center)
                    .lineLimit(lines)
                    .accessibilityLabel(synopsis)
            }
        }
        .padding(.top, page.toolbar.height)
        .padding(.bottom, page.insets.bottom + 24)
        .frame(maxHeight: .infinity)
        .contentShape(Rectangle())
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("stream-tablet-identity")
    }
}

// MARK: Artwork

/// The phone header artwork with its scrim. A pull past the top stretches it.
/// Dark mode darkens the top behind the white status bar and back button.
/// Light mode leaves the top to the artwork's own white wash, as the title
/// page does, so the black status bar text does not sit on a dark band.
/// With `artworkHeight` set (light-mode episodes), the artwork stops there
/// and its own wash fades it to white just above the text.
private struct StreamArtworkStage: View {
    let header: TitleHeaderState
    let url: URL?
    let identity: String
    var artworkHeight: CGFloat?

    /// How far the shortened artwork runs under the top of the text. Its
    /// wash is nearly opaque white there.
    static let textOverlap: CGFloat = 8

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        GeometryReader { proxy in
            let pull = max(0, -header.offset)
            let height = min(proxy.size.height, artworkHeight ?? proxy.size.height)
            let top: [Gradient.Stop] = colorScheme == .dark
                ? [.init(color: .black.opacity(0xA6 / 255), location: 0), .init(color: .black.opacity(0x70 / 255), location: 0.12)]
                : [.init(color: .clear, location: 0)]
            ProgressiveArtwork(url: url, quality: .full, identity: identity)
                .overlay {
                    if artworkHeight == nil {
                        LinearGradient(stops: top + [
                            .init(color: .clear, location: 0.46),
                            .init(color: Palette.background, location: 0.88),
                            .init(color: Palette.background, location: 1),
                        ], startPoint: .top, endPoint: .bottom)
                    }
                }
                .frame(width: proxy.size.width, height: height)
                .clipped()
                .scaleEffect(reduceMotion ? 1 : 1 + pull / max(1, height), anchor: .bottom)
                .frame(width: proxy.size.width, height: proxy.size.height, alignment: .top)
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// The iPad backdrop behind both columns, under a scrim that darkens (or
/// lightens) toward the results.
private struct FullBackdrop: View {
    let url: URL?
    let identity: String
    let columns: Bool

    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        let dark = colorScheme == .dark
        let stops: [Gradient.Stop] = dark
            ? [.init(color: .black.opacity(0xA8 / 255), location: 0), .init(color: .black.opacity(0xC4 / 255), location: 0.35), .init(color: .black.opacity(0xC4 / 255), location: 1)]
            : [.init(color: .white.opacity(0xD2 / 255), location: 0), .init(color: .white.opacity(0xD9 / 255), location: 0.35), .init(color: .white.opacity(0xD9 / 255), location: 1)]
        ProgressiveArtwork(url: url, quality: .full, identity: identity)
            .overlay {
                LinearGradient(stops: stops, startPoint: columns ? .leading : .top, endPoint: columns ? .trailing : .bottom)
            }
            .ignoresSafeArea()
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .accessibilityIdentifier("stream-ipad-backdrop")
    }
}

// MARK: Toolbar

/// Back, the header surface and the compact title. The filter pane keeps
/// the header collapsed with "Filters" as its title.
private struct StreamToolbar: View {
    let request: StreamRequest
    let header: TitleHeaderState
    let page: StreamPageGeometry
    let logoURL: URL?
    let filterPane: Bool
    let back: () -> Void

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let toolbar = page.toolbar
        let progress = filterPane ? (surface: 1.0, title: 1.0) : header.progress(toolbarHeight: toolbar.height)
        let centerMovie = request.isMovie && !filterPane
        let surface: Color = page.fullBackdrop
            ? (colorScheme == .dark ? Color(hex: 0x0A0A0A).opacity(0xE0 / 255) : Color.white.opacity(0xF0 / 255))
            : Palette.background
        ZStack(alignment: .topLeading) {
            if page.columns == nil {
                HeaderSurface(color: surface, progress: progress.surface, fade: toolbar.paddingBottom)
                if centerMovie {
                    TitleWordmark(url: logoURL, title: request.title, plainTitle: request.plainTitle,
                                  slot: CGSize(width: page.compact.width, height: page.compact.height),
                                  alignment: .center, fallbackRole: TypeRole.bodyMedium.face(.semibold), fallbackColor: Palette.foreground)
                        .padding(.top, toolbar.paddingTop)
                        .padding(.bottom, toolbar.paddingBottom)
                        .padding(.horizontal, page.insets.leading + page.compact.inset)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .opacity(progress.title)
                        .offset(y: reduceMotion ? 0 : 4 * (1 - progress.title))
                        .allowsHitTesting(false)
                        .accessibilityHidden(progress.title < 0.5)
                }
            }
            HStack(spacing: Spacing.m) {
                BackControl(identifier: "stream-selector-close", label: filterPane ? "Back to streams" : "Back to title", action: back)
                if page.columns == nil && !centerMovie {
                    VStack(alignment: .leading, spacing: 0) {
                        Text(filterPane ? "Filters" : request.episodeTitle ?? request.title)
                            .navigatorFont(TypeRole.headline.face(.semibold))
                            .foregroundStyle(Palette.foreground)
                            .lineLimit(1)
                            .accessibilityAddTraits(.isHeader)
                        if !filterPane, let subtitle = request.episodeTitle != nil ? request.title : request.episodeCode {
                            Text(subtitle)
                                .navigatorFont(.caption)
                                .foregroundStyle(Palette.mutedForeground)
                                .lineLimit(1)
                        }
                    }
                    .opacity(progress.title)
                    .offset(y: reduceMotion || filterPane ? 0 : 4 * (1 - progress.title))
                    .allowsHitTesting(false)
                    .accessibilityHidden(progress.title < 0.5)
                }
            }
            .padding(.leading, page.insets.leading + toolbar.backGutter - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2)
            .padding(.trailing, page.insets.trailing + page.column.gutter)
            .padding(.top, toolbar.paddingTop)
            .frame(height: toolbar.height, alignment: .top)
        }
        // Full width, so Back keeps the leading edge when no surface fills
        // the bar, as in the iPad columns.
        .frame(maxWidth: .infinity, alignment: .leading)
        .frame(height: toolbar.height)
    }
}

/// Filters: a compact glass icon, or the inverted glass capsule with the
/// number of filters on.
private struct FilterButton: View {
    let count: Int
    let action: () -> Void

    @Environment(\.colorScheme) private var colorScheme
    @Environment(HapticsService.self) private var haptics

    var body: some View {
        if count == 0 {
            Button {
                haptics.play(.selection)
                action()
            } label: {
                LucideIcon(.slidersHorizontal, size: 18)
            }
            .glassIconButton(compact: true)
            .accessibilityLabel("Filters")
            .accessibilityIdentifier("stream-quality-filter")
        } else {
            let colors = Palette.Action.colors(for: colorScheme)
            Button {
                haptics.play(.selection)
                action()
            } label: {
                HStack(spacing: 6) {
                    LucideIcon(.slidersHorizontal, size: 18)
                    Text("\(count)")
                        .navigatorFont(.control)
                        .monospacedDigit()
                }
                .foregroundStyle(colors.label)
                .padding(.horizontal, Spacing.m)
                .frame(height: ControlMetrics.compactHeight)
                .contentShape(Capsule())
                .glassSurface(in: Capsule(), tint: colors.fill, interactive: true, appearance: colors.glassScheme, fallback: .fill(colors.fill))
                .frame(height: ControlMetrics.minHeight)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Filters, \(count) selected")
            .accessibilityAddTraits(.isSelected)
            .accessibilityIdentifier("stream-quality-filter")
        }
    }
}
