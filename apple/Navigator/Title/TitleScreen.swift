import NavigatorKit
import SwiftUI

/// A movie or show page (`mobile/components/details/media-detail-screen.tsx`).
///
/// The backdrop runs under the status bar with progressive blur and the
/// theme scrim; the wordmark sits at its foot. Below come the facts, Play
/// with Shuffle and Like, the synopsis and credits, then for shows the
/// season menu and episode rail, the cast, related titles and networks.
/// A floating header keeps Back in reach and fades in a compact title once
/// the wordmark scrolls under it.
///
/// The episode route opens the same page with that episode's season shown
/// and the episode selected for Play.
///
/// A catalog title (signed out, or not in the library) gets the same page
/// from Cinemeta or TMDB, as on mobile. Signed out, Play and the episode
/// cards offer sign in.
struct TitleScreen: View {
    let item: MediaItem
    var episode: EpisodeCoordinates?
    /// What Play can do on a catalog page. nil for a library title.
    var access: CatalogAccess?
    /// Checks the library again after a failed check.
    var retry: () -> Void = {}
    /// The art the tapped hero or card already shows. It wins over the
    /// details' art, so the page never redraws it.
    var artwork: TitleArtwork?
    /// Reports the logo the page shows, so a page that replaces it can keep it.
    var onLogo: ((URL?) -> Void)?

    @Environment(AppModel.self) private var app
    @Environment(AppRouter.self) private var router
    @Environment(MetadataSettings.self) private var metadataSettings: MetadataSettings?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.displayScale) private var displayScale

    @State private var model: TitleModel
    @State private var header = TitleHeaderState()
    /// Whether the header's scroll edge effect shows. Kept apart from
    /// `header` so the page body updates only when it changes.
    @State private var scrollEdgeShown = false
    /// The metadata revision the page opened with. The handed-over artwork
    /// came from that source, so a later Settings change drops it.
    @State private var openedRevision: Int?
    @State private var streams: StreamRequest?
    /// The button or card the stream page zooms out of and back into.
    @State private var streamSource: String?
    /// The top inset from before the stream page opened. The stream page
    /// hides the tab bar, which removes the iPad bar's inset; holding the
    /// old value keeps the title page under it from shifting.
    @State private var openTopInset: CGFloat = 0
    @State private var resolving = false
    /// The control that started the current stream lookup.
    @State private var streamSourceRequest: String?
    @State private var playError: String?
    @State private var logoAnalysis: WordmarkAnalysis?
    @State private var showsSignIn = false
    #if os(iOS)
    @State private var downloadTarget: EpisodeDownloadRequest?
    #endif

    init(item: MediaItem, episode: EpisodeCoordinates? = nil, artwork: TitleArtwork? = nil) {
        self.item = item
        self.episode = episode
        self.artwork = artwork
        _model = State(initialValue: TitleModel(summary: item, episode: episode))
    }

    /// A catalog title's page.
    init(catalog: CatalogEntry, access: CatalogAccess, artwork: TitleArtwork? = nil,
         onLogo: ((URL?) -> Void)? = nil, retry: @escaping () -> Void) {
        item = catalog.title.mediaSummary
        self.access = access
        self.artwork = artwork
        self.onLogo = onLogo
        self.retry = retry
        _model = State(initialValue: TitleModel(summary: catalog.title.mediaSummary, catalog: catalog))
    }

    private var metadata: MetadataClient { metadataSettings?.client ?? MetadataClient() }

    /// The window's top safe area (the status bar), without the inset the
    /// iPad floating tab bar adds. Back moves into the tab bar's row.
    private var windowTopInset: CGFloat? {
        #if os(iOS)
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        return scene?.keyWindow?.safeAreaInsets.top
        #else
        nil
        #endif
    }

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(container: proxy)
            let topInset = streams == nil ? proxy.safeAreaInsets.top : openTopInset
            let page = TitlePageGeometry(metrics: metrics, topInset: topInset, windowTopInset: windowTopInset, logo: logoAnalysis)
            ZStack(alignment: .top) {
                ScrollView(.vertical) {
                    VStack(alignment: .leading, spacing: 0) {
                        hero(page)
                        // The scroll view already clears the tab bar and the
                        // home indicator, so add only the page's own gap.
                        details(page)
                            .padding(.bottom, Spacing.xxl)
                    }
                    .coordinateSpace(.named(TitleHeaderState.space))
                    .underHeaderScrollEdge(height: page.toolbar.height)
                }
                .scrollIndicators(.hidden)
                .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y + $0.contentInsets.top } action: { _, offset in
                    header.offset = offset
                    let shown = header.progress(toolbarHeight: page.toolbar.height).surface > 0
                    if shown != scrollEdgeShown { withAnimation(.easeOut(duration: 0.2)) { scrollEdgeShown = shown } }
                }
                .accessibilityIdentifier("title-scroll")
                .headerScrollEdge(height: page.toolbar.height, shown: scrollEdgeShown) {
                    TitleToolbar(
                        header: header,
                        page: page,
                        title: model.item.name,
                        logoURL: logoURL,
                        plainTitle: plainLogoTitle,
                        waitsForPlainTitle: plainLogoTitle == nil && model.isLoadingDetails,
                        back: { dismiss() }
                    )
                }
                .ignoresSafeArea(edges: .top)

            }
            .sheet(isPresented: $showsSignIn) {
                #if os(iOS)
                // As Home: a dialog on wide windows and a drawer on phones.
                SignInView(presentation: metrics.isRoomy ? .dialog : .sheet)
                #else
                SignInView()
                #endif
            }
        }
        .background(Palette.background)
        #if os(iOS)
        .onGeometryChange(for: CGFloat.self) { $0.safeAreaInsets.top } action: { top in
            if streams == nil { openTopInset = top }
        }
        .toolbar(.hidden, for: .navigationBar)
        .background { InteractivePopGesture(isEnabled: true) }
        .sheet(item: $downloadTarget) { request in
            DownloadEpisodesSheet(request: request)
        }
        #endif
        // The stream page is a system push that zooms out of the Play button,
        // Shuffle or the episode card, so the standard back swipe, swipe down
        // and pinch close it and it zooms back into its source.
        .navigationDestination(isPresented: streamsShown) {
            if let streams {
                StreamScreen(request: streams, close: { self.streams = nil }, choose: choose)
                    .id(streams.id)
                    .navigationBackground()
                    .zoomDestination(streamSource)
            }
        }
        // Reloads when Settings changes the metadata source, so the artwork follows it.
        .task(id: "\(item.id)-\(metadataSettings?.titleRevision ?? 0)") {
            if model.isCatalog {
                await model.loadCatalog(metadata: metadata)
                return
            }
            guard let service = app.service else { return }
            await model.load(service: service, metadata: metadata)
        }
        .onChange(of: app.phase) {
            if app.phase == .signedIn { showsSignIn = false }
        }
        .onAppear {
            if openedRevision == nil { openedRevision = metadataSettings?.titleRevision ?? 0 }
        }
        .onChange(of: logoURL, initial: true) { onLogo?(logoURL) }
        .task(id: logoURL) {
            guard let logoURL else { return }
            logoAnalysis = ImagePipeline.shared.cachedWordmark(logoURL)
            if logoAnalysis == nil { logoAnalysis = await ImagePipeline.shared.wordmark(for: logoURL) }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("title-\(item.id)")
    }

    /// The handed-over logo, then the metadata source's (Cinemeta or TMDB,
    /// as Settings chooses), then the server's, as mobile merges the
    /// provider's title over the library summary.
    private var logoURL: URL? {
        Self.logoURL(artwork: handedArtwork, details: model.details, item: model.item, service: app.service)
    }

    /// The hero's or card's artwork while the metadata source is the one the
    /// page opened with. After Settings changes it, the page draws the new
    /// source's logo and backdrop instead.
    private var handedArtwork: TitleArtwork? {
        guard let openedRevision, openedRevision != metadataSettings?.titleRevision ?? 0 else { return artwork }
        return nil
    }

    /// The page's logo. `TitlePrefetch` loads the same one ahead of time.
    static func logoURL(artwork: TitleArtwork?, details: TitleDetails?, item: MediaItem, service: JellyfinService?) -> URL? {
        artwork?.logo ?? details?.metadata?.logo ?? item.logo.flatMap { service?.imageURL($0, maxWidth: 1280) }
    }

    /// The title's identity for its light-mode plain logo: the hero's or
    /// card's first, so the page draws that logo from its first frame, then
    /// the details'.
    private var plainLogoTitle: PlainLogoTitle? {
        PlainLogoTitle(kind: model.isSeries ? .series : .movie, imdbID: artwork?.imdbID, tmdbID: artwork?.tmdbID)
            ?? model.plainLogoTitle
    }

    /// The handed-over backdrop, then the metadata source's, then the
    /// server's backdrop or poster, then the catalog poster.
    private func backdropURL(_ page: TitlePageGeometry) -> URL? {
        Self.backdropURL(artwork: handedArtwork, details: model.details, item: model.item, service: app.service,
                         pixels: max(page.metrics.width, page.artworkHeight * 16 / 9) * displayScale)
    }

    /// The page's backdrop for a header `pixels` wide. `TitlePrefetch` loads
    /// the same one ahead of time.
    static func backdropURL(artwork: TitleArtwork?, details: TitleDetails?, item: MediaItem,
                            service: JellyfinService?, pixels: CGFloat) -> URL? {
        let backdrop = item.backdrop ?? item.poster
        return artwork?.backdrop
            ?? details?.metadata?.backdrop
            ?? backdrop.flatMap { service?.imageURL($0, maxWidth: ArtworkSize.tier(forPixels: pixels)) }
            ?? details?.metadata?.poster
    }

    // MARK: Hero

    private func hero(_ page: TitlePageGeometry) -> some View {
        TitleIdentity(
            header: header,
            url: logoURL,
            title: model.item.name,
            plainTitle: plainLogoTitle,
            waitsForPlainTitle: plainLogoTitle == nil && model.isLoadingDetails,
            // No text title while the details may still bring a logo.
            waitsForLogo: logoURL == nil && model.isLoadingDetails,
            page: page
        )
        .padding(.top, page.topInset + 48)
        .padding(.bottom, page.identityGap)
        .frame(maxWidth: .infinity, minHeight: page.artworkHeight, alignment: .bottom)
        .background(alignment: .top) {
            TitleBackdrop(
                header: header,
                url: backdropURL(page),
                identity: model.item.id,
                height: page.artworkHeight + page.overlap - 4
            )
        }
        .overlay(alignment: .bottom) {
            // Hides the seam where the artwork's fade meets the page.
            Palette.background
                .frame(height: 5)
                .offset(y: page.overlap)
                .allowsHitTesting(false)
        }
        .zIndex(-1)
    }

    // MARK: Details

    private func details(_ page: TitlePageGeometry) -> some View {
        let metrics = page.metrics
        let roomy = page.roomy
        return VStack(alignment: .leading, spacing: roomy ? 32 : 20) {
            VStack(alignment: roomy ? .leading : .center, spacing: 20) {
                // The Home hero's line under the logo, so the title keeps the
                // same identity from the hero to its page. It sits the hero's
                // gap under the logo, closer than the facts sit under it, so
                // it reads with the logo.
                VStack(alignment: roomy ? .leading : .center, spacing: Spacing.l) {
                    MetadataLine(parts: identityLine, role: roomy ? .metadataWide : .metadata,
                                 alignment: roomy ? .leading : .center)
                        .padding(.top, metrics.heroIdentityGap - page.identityGap)
                    TitleFacts(content: .init(model: model), centered: !roomy)
                }
                .frame(maxWidth: .infinity, alignment: roomy ? .leading : .center)
                actions
                .frame(maxWidth: TitleLayout.actionsMaxWidth(roomy: roomy).map { CGFloat($0) })
                if let playError {
                    Text(playError)
                        .navigatorFont(.notice)
                        .foregroundStyle(Palette.destructive)
                }
                if let overview = model.details?.overview ?? model.item.overview, !overview.isEmpty {
                    Synopsis(text: overview)
                } else if model.isLoadingDetails {
                    ProgressView()
                        .tint(Palette.mutedForeground)
                        .accessibilityLabel("Loading title details")
                } else {
                    Synopsis(text: "No description is available.")
                }
                credits(width: page.bodyWidth)
            }
            .frame(maxWidth: TitleLayout.contentMaxWidth(roomy: roomy).map { CGFloat($0) }, alignment: roomy ? .leading : .center)
            .frame(maxWidth: .infinity, alignment: roomy ? .leading : .center)
            .padding(.horizontal, metrics.gutter)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("title-content")

            if model.isSeries, !model.seasons.isEmpty {
                EpisodeRail(
                    model: model,
                    metrics: metrics,
                    fallback: app.artworkURL(model.item.backdrop, points: 272, scale: displayScale),
                    play: playEpisode,
                    selectSeason: selectSeason,
                    download: episodeDownloadAction
                )
            }
            if let cast = model.details?.cast, !cast.isEmpty {
                CastRail(people: cast, metrics: metrics)
            }
            if !model.related.isEmpty {
                RelatedRail(items: model.related, metrics: metrics)
            } else if !model.relatedCatalog.isEmpty {
                RelatedRail(catalog: model.relatedCatalog, metrics: metrics)
            }
            if model.isSeries, let networks = model.details?.networks, !networks.isEmpty {
                NetworkCredits(networks: networks, metrics: metrics)
            }
        }
    }

    /// The media type and up to two genres, as on the Home hero.
    private var identityLine: [String] {
        var item = model.item
        if let genres = model.details?.genres, !genres.isEmpty { item.genres = genres }
        return HeroPresentation.metadata(for: item, rating: false)
    }

    @ViewBuilder
    private func credits(width: CGFloat) -> some View {
        let crew = model.details?.crew ?? []
        let creators = Self.names(crew, credit: "Creator")
        let directors = Self.names(crew, credit: "Director")
        let writers = Self.names(crew, credit: "Writer")
        if !creators.isEmpty || !directors.isEmpty || !writers.isEmpty {
            // A short credits block reads with the synopsis above it, so it
            // sits 12 points under it, not the section's 20.
            TitleCredits(creators: creators, directors: directors, writers: writers, width: width)
                .padding(.top, -Spacing.s)
        }
    }

    private static func names(_ people: [TitlePerson], credit: String) -> [String] {
        var seen = Set<String>()
        return people.filter { $0.credit == credit }.map(\.name).filter { seen.insert($0.lowercased()).inserted }
    }

    private var actions: some View {
        let episode = model.playEpisode
        let resume = model.resumeSeconds
        let verb = resume == nil ? "Play" : "Resume"
        // A started title shows its progress and time left instead of the
        // resume time.
        let progress = access == .unknown ? nil : model.resumeProgress
        let detail: String? = if let episode, progress != nil {
            // The progress label omits the episode code; VoiceOver reads it.
            "S\(episode.coordinates.season) E\(episode.coordinates.episode)"
        } else if let episode {
            TitleFormat.episodeCode(season: episode.coordinates.season, episode: episode.coordinates.episode)
        } else if let resume, progress == nil {
            "from \(TitleFormat.playbackTime(seconds: resume))"
        } else { nil }
        return TitleActions(
            verb: access == .unknown ? "Try again" : verb,
            detail: access == .unknown ? nil : detail,
            isLoading: access == .checking,
            canPlay: model.playTarget != nil || access == .signedOut || access == .unknown,
            isChoosing: resolving && streamSourceRequest == StreamZoom.play,
            liked: model.liked,
            progress: progress,
            watched: model.canMarkWatched ? model.isWatched : nil,
            missing: access == .missing,
            play: { request(model.playTarget, from: StreamZoom.play, intent: .playDefault) },
            chooseStream: { request(model.playTarget, from: StreamZoom.play, intent: .choose) },
            like: model.toggleLike,
            toggleWatched: toggleWatched,
            secondary: downloadAction
        )
    }

    private var downloadAction: AnyView? {
        #if os(iOS)
        guard access == nil, app.service != nil, let target = model.playTarget else { return nil }
        return AnyView(downloadButton(target))
        #else
        return nil
        #endif
    }

    #if os(iOS)
    @ViewBuilder
    private func downloadButton(_ target: MediaItem) -> some View {
        if model.isSeries, target.kind == .episode {
            // A menu with a primary action, not `.contextMenu`: the context
            // menu lifts a snapshot of the interactive glass pill and
            // cross-fades it with the live button, which blinks on open and
            // close. The menu grows out of the button itself.
            Menu {
                Button("Download episode", systemImage: "arrow.down.circle") {
                    openDownloadStreams(target)
                }
                if let start = model.playEpisode?.coordinates {
                    Button("Download next 3 episodes", systemImage: "text.append") {
                        openEpisodeDownload(.upcoming(from: start, count: 3))
                    }
                }
                Button(model.season == 0 ? "Download specials" : "Download season \(model.season)", systemImage: "rectangle.stack") {
                    openEpisodeDownload(.season(model.season))
                }
                Button("Download unwatched episodes", systemImage: "eye.slash") {
                    openEpisodeDownload(.unwatched)
                }
                Button("Download all episodes", systemImage: "arrow.down.to.line") {
                    openEpisodeDownload(.all)
                }
            } label: {
                downloadLabel(target)
            } primaryAction: {
                openDownloadStreams(target)
            }
            .menuOrder(.fixed)
            .pillButton(.secondary)
            .zoomSource(StreamZoom.download, cornerRadius: ControlMetrics.minHeight / 2, style: .circular, clipsContent: false)
            .accessibilityLabel("Download episode")
            .accessibilityIdentifier("title-download")
            .accessibilityHint("Choose a file version, or touch and hold for more download options")
        } else {
            Button {
                openDownloadStreams(target)
            } label: {
                downloadLabel(target)
            }
            .pillButton(.secondary)
            .zoomSource(StreamZoom.download, cornerRadius: ControlMetrics.minHeight / 2, style: .circular, clipsContent: false)
            .accessibilityLabel(target.kind == .episode ? "Download episode" : "Download")
            .accessibilityIdentifier("title-download")
            .accessibilityHint("Choose an original file to download")
        }
    }

    private func openEpisodeDownload(_ scope: EpisodeDownloadScope) {
        guard let account = app.service?.downloadAccount else { return }
        downloadTarget = .init(series: model.item, scope: scope, account: account)
    }

    /// Opens the stream page in download mode: tapping a stream downloads it.
    private func openDownloadStreams(_ target: MediaItem) {
        request(target, from: StreamZoom.download, intent: .choose, purpose: .download)
    }

    private func downloadLabel(_ target: MediaItem) -> some View {
        let loading = resolving && streamSourceRequest == StreamZoom.download
        return HStack(spacing: Spacing.s) {
            // the spinner takes the icon's slot, so the label does not shift while versions load
            ZStack {
                LucideIcon(.download, size: ControlMetrics.iconSize, strokeWidth: ControlMetrics.actionIconStroke)
                    .opacity(loading ? 0 : 1)
                if loading { ProgressView().controlSize(.small) }
            }
            .frame(width: ControlMetrics.iconSize, height: ControlMetrics.iconSize)
            Text("Download")
        }
        .frame(maxWidth: .infinity)
    }
    #endif

    private var episodeDownloadAction: ((SeriesEpisode) -> Void)? {
        #if os(iOS)
        guard access == nil, app.service != nil else { return nil }
        return { episode in
            request(episode.item, from: StreamZoom.episode(episode.coordinates), intent: .choose, purpose: .download)
        }
        #else
        return nil
        #endif
    }

    private func toggleWatched() {
        guard let service = app.service else { return }
        let watched = !model.isWatched
        Task {
            do {
                try await model.setWatched(watched, service: service, metadata: metadata)
            } catch {
                playError = watched ? "Could not mark as watched." : "Could not mark as unwatched."
            }
        }
    }

    private var streamsShown: Binding<Bool> {
        Binding(get: { streams != nil }, set: { if !$0 { streams = nil } })
    }

    // MARK: Playback

    private func selectSeason(_ season: Int) {
        model.choose(season: season)
        let service = app.service
        Task {
            if let service { await model.loadEpisodes(service: service, season: season) }
            if let tmdbID = model.tmdbID { await model.loadSeasonFacts(metadata: metadata, tmdbID: tmdbID, season: season) }
        }
    }

    private func playEpisode(_ episode: SeriesEpisode) {
        model.selectedEpisode = episode.coordinates
        model.railFocus = nil
        request(episode.item, from: StreamZoom.episode(episode.coordinates))
    }

    /// What a play request does with the title's versions.
    private enum StreamIntent {
        /// Play the server's default version at once (Play).
        case playDefault
        /// Always open the stream page (the chevron beside Play).
        case choose
        /// Open the stream page only when there are several versions.
        case automatic
    }

    /// Plays or opens the stream page, as `intent` says. A catalog page
    /// offers sign in, or checks the library again after a failed check.
    private func request(_ target: MediaItem?, from source: String, intent: StreamIntent = .automatic,
                         purpose: StreamPurpose = .play) {
        switch access {
        case .signedOut?:
            showsSignIn = true
            return
        case .unknown?:
            retry()
            return
        case .checking?, .missing?:
            return
        case nil:
            break
        }
        guard let target, let service = app.service, !resolving else { return }
        if intent == .playDefault {
            // The player resolves the server's default version itself.
            playError = nil
            router.open(.player(target, mediaSourceID: nil))
            return
        }
        resolving = true
        streamSourceRequest = source
        playError = nil
        Task {
            defer { resolving = false }
            do {
                let selection = try await service.loadMediaSources(for: target)
                if purpose == .download, selection.sources.isEmpty {
                    playError = "No versions are available to download."
                } else if selection.sources.count > 1 || (intent == .choose && !selection.sources.isEmpty) {
                    streamSource = source
                    var request = StreamRequest(target: target, model: model, selection: selection)
                    request.purpose = purpose
                    streams = request
                } else {
                    router.open(.player(target, mediaSourceID: selection.sources.first?.id))
                }
            } catch {
                playError = "Could not load streams."
            }
        }
    }

    private func choose(_ request: StreamRequest, _ source: JellyfinMediaSource) {
        router.open(.player(request.item, mediaSourceID: source.id))
        // The player covers the page; close the streams under it.
        Task {
            try? await Task.sleep(for: .milliseconds(600))
            streams = nil
        }
    }
}

// MARK: Geometry

/// Sizes for one layout pass of the title page.
struct TitlePageGeometry {
    let metrics: LayoutMetrics
    let topInset: CGFloat
    let roomy: Bool
    let tablet: Bool
    let artworkHeight: CGFloat
    let overlap: CGFloat
    let identityGap: CGFloat
    let bodyWidth: CGFloat
    let toolbar: ArtworkToolbar
    let wordmarkSlot: CGSize
    let compact: (inset: Double, width: Double, height: Double)

    init(metrics: LayoutMetrics, topInset: CGFloat, windowTopInset: CGFloat? = nil, logo: WordmarkAnalysis?) {
        self.metrics = metrics
        self.topInset = topInset
        let width = Double(metrics.width)
        roomy = TitleLayout.isRoomy(width: width)
        tablet = TitleLayout.isTablet(width: width, height: Double(metrics.height))
        artworkHeight = TitleLayout.artworkHeight(width: width, height: Double(metrics.height), roomy: roomy)
        overlap = TitleLayout.artworkOverlap(roomy: roomy, height: Double(metrics.height))
        identityGap = TitleLayout.identityGap(roomy: roomy)
        let gutter = TitleLayout.gutter(roomy: roomy)
        bodyWidth = max(1, width - 2 * gutter)
        let windowTop = windowTopInset.map(Double.init)
        toolbar = ArtworkToolbar(topInset: Double(topInset), fontScale: 1, gutter: gutter, tablet: tablet, windowTopInset: windowTop)
        wordmarkSlot = Wordmark.detailSize(availableWidth: Double(bodyWidth), roomy: roomy, aspect: logo?.aspect, bounds: logo?.bounds)
        var compact = TitleLayout.compactWordmark(safeWidth: width, gutter: gutter, roomy: roomy, aspect: logo?.aspect, bounds: logo?.bounds, leadingTablet: tablet)
        if ArtworkToolbar.sharesTabBarRow(topInset: Double(topInset), windowTopInset: windowTop, tablet: tablet) {
            // The compact title shares the row with the centered tab bar, so
            // it stops 12 points before the bar.
            let room = width / 2 - ArtworkToolbar.tabBarHalfWidth - Spacing.m - compact.inset
            compact.width = max(80, min(compact.width, room))
        }
        self.compact = compact
    }
}

/// The scroll position and the large title's frame, kept apart from the
/// page so only the backdrop, the wordmark and the header redraw while
/// scrolling.
@MainActor
@Observable
final class TitleHeaderState {
    nonisolated static let space = "title-content"
    var offset: CGFloat = 0
    var titleFrame: CGRect = .zero

    func progress(toolbarHeight: Double) -> (surface: Double, title: Double) {
        ArtworkToolbar.progress(scrollY: Double(offset), titleTop: Double(titleFrame.minY),
                                titleHeight: Double(titleFrame.height), toolbarHeight: toolbarHeight)
    }
}

// MARK: Backdrop and identity

/// The title backdrop. A pull past the top stretches it from its bottom
/// edge, as the Home hero does. Scrolling up moves the image slower than
/// the page, under the fixed fade.
private struct TitleBackdrop: View {
    let header: TitleHeaderState
    let url: URL?
    let identity: String
    let height: CGFloat

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let pull = max(0, -header.offset)
        ProgressiveArtwork(url: url, quality: .full, identity: identity)
            .frame(height: height)
            .frame(maxWidth: .infinity)
            .offset(y: reduceMotion ? 0 : Motion.backdropParallaxOffset(scrolled: header.offset))
            .overlay {
                if colorScheme == .dark {
                    LinearGradient(stops: [
                        .init(color: .black.opacity(0.44), location: 0),
                        .init(color: .clear, location: 0.32),
                        .init(color: .clear, location: 0.62),
                        .init(color: Palette.background, location: 0.96),
                        .init(color: Palette.background, location: 1),
                    ], startPoint: .top, endPoint: .bottom)
                }
            }
            .clipped()
            .scaleEffect(reduceMotion ? 1 : 1 + pull / max(1, height), anchor: .bottom)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

/// The wordmark at the foot of the backdrop. It fades out as the compact
/// title fades in.
private struct TitleIdentity: View {
    let header: TitleHeaderState
    let url: URL?
    let title: String
    let plainTitle: PlainLogoTitle?
    let waitsForPlainTitle: Bool
    let waitsForLogo: Bool
    let page: TitlePageGeometry

    var body: some View {
        let progress = header.progress(toolbarHeight: page.toolbar.height)
        TitleWordmark(
            url: url,
            title: title,
            plainTitle: plainTitle,
            waitsForPlainTitle: waitsForPlainTitle,
            waitsForLogo: waitsForLogo,
            slot: page.wordmarkSlot,
            alignment: page.roomy ? .bottomLeading : .bottom,
            canvasWidth: min(page.metrics.width * 0.96, page.roomy ? 520 : page.metrics.width),
            fallbackRole: .detailWordmarkFallback
        )
        .opacity(1 - progress.title)
        .accessibilityHidden(progress.title >= 0.5)
        .accessibilityIdentifier("title-name")
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(TitleHeaderState.space)) } action: { header.titleFrame = $0 }
        .padding(.horizontal, page.metrics.gutter)
        .frame(maxWidth: .infinity, alignment: page.roomy ? .leading : .center)
    }
}

/// Back, the header surface and the compact title.
private struct TitleToolbar: View {
    let header: TitleHeaderState
    let page: TitlePageGeometry
    let title: String
    let logoURL: URL?
    let plainTitle: PlainLogoTitle?
    let waitsForPlainTitle: Bool
    let back: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let toolbar = page.toolbar
        let progress = header.progress(toolbarHeight: toolbar.height)
        ZStack(alignment: .topLeading) {
            HeaderSurface(color: Palette.background, progress: progress.surface, fade: toolbar.paddingBottom)
            compactTitle(progress: progress.title)
                .padding(.top, toolbar.paddingTop)
                .padding(.bottom, toolbar.paddingBottom)
                .padding(.horizontal, page.compact.inset)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: page.tablet ? .leading : .center)
                .opacity(progress.title)
                .offset(y: reduceMotion ? 0 : 4 * (1 - progress.title))
                .allowsHitTesting(false)
                .accessibilityHidden(progress.title < 0.5)
            BackControl(action: back)
                .padding(.leading, toolbar.backGutter - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2)
                .padding(.top, toolbar.paddingTop)
        }
        .frame(height: toolbar.height)
        .ignoresSafeArea(edges: .top)
    }

    @ViewBuilder
    private func compactTitle(progress: Double) -> some View {
        if logoURL != nil {
            TitleWordmark(
                url: logoURL,
                title: title,
                plainTitle: plainTitle,
                waitsForPlainTitle: waitsForPlainTitle,
                slot: CGSize(width: page.compact.width, height: page.compact.height),
                alignment: page.tablet ? .leading : .center,
                fallbackRole: TypeRole.bodyMedium.face(.semibold)
            )
            .accessibilityIdentifier("title-compact-name")
        } else {
            Text(title)
                .navigatorFont(TypeRole.bodyMedium.face(.semibold))
                .foregroundStyle(Palette.foreground)
                .lineLimit(2)
                .multilineTextAlignment(page.tablet ? .leading : .center)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("title-compact-name")
        }
    }
}

// MARK: Related

/// "More like this": titles similar to this one, as poster cards. A
/// catalog page lists catalog titles, which open their own catalog page.
private struct RelatedRail: View {
    private let items: [MediaItem]
    private let catalog: [CatalogEntry]
    let metrics: LayoutMetrics

    init(items: [MediaItem], metrics: LayoutMetrics) {
        self.items = items
        catalog = []
        self.metrics = metrics
    }

    init(catalog: [CatalogEntry], metrics: LayoutMetrics) {
        items = []
        self.catalog = catalog
        self.metrics = metrics
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.m) {
            Text("More like this")
                .navigatorFont(.railTitle)
                .foregroundStyle(Palette.foreground)
                .accessibilityAddTraits(.isHeader)
                .padding(.horizontal, metrics.gutter)
            if catalog.isEmpty {
                HorizontalRail(items: items, metrics: metrics) { item in
                    MediaCard(item: item, width: metrics.posterWidth)
                }
            } else {
                HorizontalRail(items: catalog, metrics: metrics) { entry in
                    MediaCard(item: entry.title.mediaSummary, width: metrics.posterWidth, catalog: entry, artworkTitle: entry.title)
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("title-recommendations")
    }
}

// MARK: Catalog access

/// What Play can do on a catalog title's page.
enum CatalogAccess: Equatable {
    /// No server: Play and the episode cards offer sign in.
    case signedOut
    /// Looking for the title in the signed-in library.
    case checking
    /// The library does not have the title.
    case missing
    /// The library could not be checked. Play tries again.
    case unknown
}

/// Zoom source IDs for the stream page: the control the person tapped.
enum StreamZoom {
    static let play = "streams-play"
    static let download = "streams-download"

    static func episode(_ coordinates: EpisodeCoordinates) -> String {
        "streams-episode-\(coordinates.season)-\(coordinates.episode)"
    }
}
