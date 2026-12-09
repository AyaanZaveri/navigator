import NavigatorKit
import SwiftUI

struct CatalogTitleView: View {
    @Environment(AppModel.self) private var model
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.displayScale) private var displayScale

    let item: MediaItem
    var catalog: CatalogEntry?

    @State private var detail: MediaItem?
    @State private var publicDetail: CatalogTitle?
    @State private var availability: LibraryAvailability?
    @State private var resolving = false
    @State private var error: String?

    #if os(tvOS)
    @FocusState private var playFocused: Bool
    #endif

    private var shown: MediaItem { detail ?? publicDetail?.mediaSummary ?? item }
    private var publicTitle: CatalogTitle? { publicDetail ?? catalog?.title }
    private var titleLogo: URL? { shown.logo.flatMap { logoURL($0) } ?? publicTitle?.logo }

    var body: some View {
        // A title already in the library gets the library title page, as
        // mobile's Search does; the catalog page covers everything else.
        if catalog != nil, let detail {
            TitleScreen(item: detail)
        } else {
            catalogPage
        }
    }

    private var catalogPage: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(container: proxy)
            ScrollView(.vertical) {
                VStack(alignment: .leading, spacing: 0) {
                    header(metrics: metrics)
                    content(metrics: metrics)
                }
                .padding(.bottom, Spacing.huge)
            }
            .scrollIndicators(.hidden)
            .ignoresSafeArea(edges: .top)
        }
        .background(Palette.background)
        .task(id: model.service.map(ObjectIdentifier.init)) {
            await loadLibraryDetail()
        }
        .task(id: model.metadataSettings.titleRevision) {
            guard let catalog else { return }
            let metadata = model.metadataSettings.client
            if let cached = await metadata.cachedTitle(kind: catalog.title.kind, imdbID: catalog.title.id) {
                publicDetail = CatalogTitle.merge(catalog.title, cached)
            }
            let fresh = try? await metadata.title(kind: catalog.title.kind, imdbID: catalog.title.id)
            guard !Task.isCancelled, let fresh else { return }
            publicDetail = CatalogTitle.merge(catalog.title, fresh)
        }
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(.hidden, for: .navigationBar)
        #endif
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("title-\(item.id)")
    }

    /// The backdrop height, top safe area included.
    private func backdropHeight(_ metrics: LayoutMetrics) -> CGFloat {
        if LayoutMetrics.isTV { return metrics.height * 0.62 }
        if metrics.width < 600 { return min(metrics.width * 1.16, metrics.height * 0.6) }
        let target = metrics.isLandscape ? metrics.height * 0.66 : metrics.height * 0.52
        return min(max(target, 400), 780)
    }

    private func header(metrics: LayoutMetrics) -> some View {
        let height = backdropHeight(metrics)
        let analysis = titleLogo.flatMap { ImagePipeline.shared.cachedWordmark($0) }
        let slot = Wordmark.detailSize(
            availableWidth: Double(metrics.width - 2 * metrics.gutter),
            roomy: metrics.isRoomy,
            aspect: analysis?.aspect,
            bounds: analysis?.bounds
        )
        return ZStack(alignment: .bottom) {
            ProgressiveArtwork(
                url: model.artworkURL(shown.backdrop ?? shown.poster, points: max(metrics.width, height * 16 / 9), scale: displayScale)
                    ?? publicTitle?.textlessBackdrop ?? publicTitle?.backdrop ?? publicTitle?.poster,
                quality: .full,
                identity: shown.id
            )
            .overlay { DetailBlend() }
            .frame(height: height)
            .frame(maxWidth: .infinity)
            .clipped()

            TitleWordmark(
                url: titleLogo,
                title: shown.name,
                slot: slot,
                alignment: metrics.isWide ? .bottomLeading : .bottom,
                canvasWidth: min(metrics.width * 0.96, metrics.isRoomy ? 520 : metrics.width),
                fallbackRole: .detailWordmarkFallback
            )
            .padding(.horizontal, metrics.gutter)
            .frame(maxWidth: .infinity, alignment: metrics.isWide ? .leading : .center)
        }
        .frame(height: height)
    }

    private func content(metrics: LayoutMetrics) -> some View {
        VStack(alignment: metrics.isWide ? .leading : .center, spacing: Spacing.xl) {
            MetadataLine(
                facts: facts,
                role: metrics.isWide ? .metadataWide : .metadata,
                color: Palette.mutedForeground,
                separatorColor: Palette.mutedForeground,
                alignment: metrics.isWide ? .leading : .center
            )

            playButton(wide: metrics.isWide)

            if let error {
                Text(error)
                    .navigatorFont(.notice)
                    .foregroundStyle(Palette.destructive)
            }

            if let overview = shown.overview, !overview.isEmpty {
                Text(overview)
                    .navigatorFont(.synopsis)
                    .foregroundStyle(Palette.foreground.opacity(0.88))
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: LayoutMetrics.isTV ? 1100 : 640, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("title-overview")
                    #if os(tvOS)
                    .focusable()
                    #endif
            }

            if !shown.genres.isEmpty {
                FlowChips(items: shown.genres)
            }
        }
        .padding(.horizontal, metrics.gutter)
        .padding(.top, Spacing.xl)
        .frame(maxWidth: .infinity, alignment: metrics.isWide ? .leading : .center)
        #if os(tvOS)
        .defaultFocus($playFocused, true)
        #endif
    }

    @ViewBuilder
    private func playButton(wide: Bool) -> some View {
        if catalog != nil, availability == .missing, model.service != nil {
            Button {} label: {
                HStack(spacing: Spacing.s) {
                    LucideIcon(.serverOff, size: 20)
                    Text("Not in your Jellyfin library")
                }
                .frame(maxWidth: wide ? nil : .infinity)
            }
            .pillButton(.secondary, minWidth: wide ? 200 : nil)
            .disabled(true)
            .accessibilityIdentifier("detail-not-in-library")
        } else {
            Button {
                if catalog != nil, model.service == nil {
                    router.tab = .settings
                } else if catalog != nil, detail == nil {
                    Task { await loadLibraryDetail() }
                } else {
                    Task { await play() }
                }
            } label: {
                PlayActionLabel(verb: catalogPlayLabel, isLoading: resolving || checkingAvailability)
                    .frame(maxWidth: wide ? nil : .infinity)
            }
            .pillButton(.action, minWidth: wide ? 200 : nil)
            .disabled(resolving || checkingAvailability)
            .accessibilityIdentifier("title-play")
            #if os(tvOS)
            .focused($playFocused)
            #endif
        }
    }

    private var checkingAvailability: Bool {
        catalog != nil && model.service != nil && (availability == nil || (libraryItemID != nil && detail == nil && error == nil))
    }

    private var libraryItemID: String? {
        if case let .available(id) = availability { return id }
        return nil
    }

    private var catalogPlayLabel: String {
        guard catalog != nil else { return playLabel }
        if model.service == nil { return "Sign in to Jellyfin" }
        if availability == .unknown || (libraryItemID != nil && detail == nil && error != nil) { return "Try again" }
        return playLabel
    }

    private func loadLibraryDetail() async {
        guard detail == nil, let service = model.service else { return }
        guard let catalog else {
            detail = try? await service.loadItem(id: item.id)
            return
        }
        error = nil
        do {
            availability = if let id = catalog.libraryItemID {
                .available(itemID: id)
            } else {
                try await service.libraryAvailability(for: catalog.title)
            }
            try Task.checkCancellation()
            if let libraryItemID {
                let fresh = try await service.loadItem(id: libraryItemID)
                try Task.checkCancellation()
                detail = fresh
            } else if availability == .unknown {
                error = "Could not check your Jellyfin library."
            }
        } catch {
            if !Task.isCancelled { self.error = error.localizedDescription }
        }
    }

    private func logoURL(_ ref: ImageRef) -> URL? {
        model.service?.imageURL(ref, maxWidth: 1280)
    }

    private var playLabel: String {
        if shown.kind == .series { return "Play" }
        if let progress = shown.progress, progress > 0 { return "Resume" }
        return "Play"
    }

    private var facts: [MetadataFact] {
        [
            shown.year.map(String.init),
            shown.kind == .series ? "TV show" : shown.runtimeMinutes.map { "\($0 / 60 > 0 ? "\($0 / 60)h " : "")\($0 % 60)m" },
            shown.officialRating,
        ].compactMap { $0 }.map { MetadataFact($0) }
            + (shown.communityRating.map { [MetadataFact(String(format: "%.1f", $0), icon: .star)] } ?? [])
    }

    private func play() async {
        guard let service = model.service else { return }
        haptics.play(.impact)
        resolving = true
        defer { resolving = false }
        do {
            let target = try await service.playTarget(for: shown)
            router.open(.player(target))
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// In dark mode the header fades into the page background at its bottom
/// edge; the light scrim already ends in white.
private struct DetailBlend: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        if colorScheme == .dark {
            LinearGradient(
                stops: [
                    .init(color: Palette.background.opacity(0), location: 0),
                    .init(color: Palette.background.opacity(0), location: 0.74),
                    .init(color: Palette.background.opacity(0.16), location: 0.89),
                    .init(color: Palette.background, location: 0.98),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            .allowsHitTesting(false)
        }
    }
}

/// Genre chips that wrap onto new lines.
private struct FlowChips: View {
    let items: [String]

    var body: some View {
        FlowLayout(spacing: Spacing.s) {
            ForEach(items, id: \.self) { genre in
                DetailChip(text: genre)
            }
        }
        .accessibilityElement(children: .combine)
    }
}
