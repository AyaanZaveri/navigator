#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: downloads.offline-title
/// A downloaded movie or show. It is the title page with the download: the
/// same facts, buttons and sections in the same places, but Play starts the
/// saved file, the Download pill manages the files and the rail holds only
/// the saved episodes. The art and episodes come from the files on the
/// device. The facts load as on the title page; with no connection they come
/// from the copy saved with the files (`DownloadDetailsStore`).
struct DownloadedTitleScreen: View {
    let titleID: String

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics
    @Environment(MetadataSettings.self) private var metadataSettings: MetadataSettings?
    @Environment(\.dismiss) private var dismiss
    // a regular width ipad shows the floating tab bar, whose row back joins, as on title pages.
    @Environment(\.horizontalSizeClass) private var sizeClass
    /// Whether the account pill holds Ask, which makes it wider.
    @Environment(\.openAskNavigator) private var openAsk
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var header = TitleHeaderState()
    @State private var scrollEdgeShown = false
    @State private var logoAnalysis: WordmarkAnalysis?
    /// Provider logo confirmed loadable, so offline sessions fall back cleanly
    /// to the saved local logo sidecar instead of showing text.
    @State private var resolvedProviderLogo: URL?
    @State private var loadingProviderLogo = false
    @State private var downloadState = TitleDownloadState()
    @State private var removal: DownloadTitle?
    @State private var episodeRemoval: DownloadRecord?
    @State private var resuming: Set<UUID> = []
    @State private var errorMessage: String?
    /// The title as it last had files, drawn while the page closes.
    @State private var lastTitle: DownloadTitle?
    /// The title page's details: ratings, seasons, synopsis and credits.
    @State private var model: TitleModel?
    /// Cast photos kept with the files, by person ID.
    @State private var savedPhotos: [String: URL] = [:]
    /// The season the menu shows; nil follows Play's episode.
    @State private var chosenSeason: Int?

    var body: some View {
        let live = DownloadTitle.title(id: titleID, in: downloads.records(for: app.downloadAccount))
        // once the last file goes, keep drawing it while the page pops; it went blank mid-swipe
        let title = live ?? lastTitle
        Group {
            if let title {
                page(title)
            } else {
                Palette.background.ignoresSafeArea()
            }
        }
        .background(Palette.background)
        .toolbar(.hidden, for: .navigationBar)
        .background { InteractivePopGesture(isEnabled: true) }
        // Every file is gone, from here or from the shelf.
        .onChange(of: live == nil) { _, gone in
            if gone { dismiss() }
        }
        .onChange(of: live?.records.map(\.id) ?? [], initial: true) {
            if let live { lastTitle = live }
        }
        // the same load as the title page, which first draws its saved copy
        .task(id: "\(titleID)-\(metadataSettings?.titleRevision ?? 0)") {
            guard let title else { return }
            let metadata = metadataSettings?.client ?? MetadataClient()
            #if DEBUG
            if downloads.isPreviewing, let entry = DownloadDemo.catalogEntry(title) {
                // a sample has no server, so its facts come from the public catalog
                let model = model ?? TitleModel(summary: title.summary, catalog: entry)
                self.model = model
                return await model.loadCatalog(metadata: metadata)
            }
            #endif
            let model = model ?? TitleModel(summary: title.summary)
            if let saved = await DownloadDetailsStore.shared.details(id: titleID, account: title.lead.account) {
                await DownloadDetailsLoader.restorePlainLogo(title, details: saved.details)
                model.restore(saved, titleRevision: metadata.titleRevision)
            }
            self.model = model
            guard let service = app.service else { return }
            await model.load(service: service, metadata: metadata)
            adoptWatched(model)
        }
        .task(id: model?.details?.cast.map(\.id) ?? []) {
            guard let cast = model?.details?.cast, let account = title?.lead.account, !downloads.isPreviewing else { return }
            savedPhotos = await DownloadDetailsStore.shared.photos(of: cast.map(\.id), id: titleID, account: account)
        }
        .task(id: onlineLogo) {
            guard let remote = onlineLogo else {
                resolvedProviderLogo = nil
                loadingProviderLogo = false
                return
            }
            if ImagePipeline.shared.cached(remote) != nil {
                resolvedProviderLogo = remote
                loadingProviderLogo = false
                return
            }
            loadingProviderLogo = true
            defer { loadingProviderLogo = false }
            if await ImagePipeline.shared.image(for: remote) != nil, !Task.isCancelled {
                resolvedProviderLogo = remote
            }
        }
        .task(id: title.flatMap(logoURL)) {
            guard let logo = title.flatMap(logoURL) else {
                logoAnalysis = nil
                return
            }
            logoAnalysis = ImagePipeline.shared.cachedWordmark(logo)
            if logoAnalysis == nil { logoAnalysis = await ImagePipeline.shared.wordmark(for: logo) }
        }
        .alert("Downloads", isPresented: Binding(
            get: { errorMessage != nil || downloadState.errorMessage != nil },
            set: { if !$0 { errorMessage = nil; downloadState.errorMessage = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(errorMessage ?? downloadState.errorMessage ?? "")
        }
        .accessibilityIdentifier("downloaded-title-\(titleID)")
    }

    // MARK: Page

    private var providerMetadata: CatalogTitle? {
        guard metadataSettings?.preferences.usesLibraryMetadata != true else { return nil }
        return model?.details?.metadata
    }

    /// The server's own picture, as on the title page, when Jellyfin is the
    /// source and the files do not have it.
    private func serverArt(_ kind: DownloadArtwork) -> URL? {
        guard metadataSettings?.preferences.usesLibraryMetadata == true, let item = model?.details?.item,
              let title = DownloadTitle.title(id: titleID, in: downloads.records(for: app.downloadAccount)) else { return nil }
        // files with no provider title were saved with the server's pictures
        guard title.artworkTitle != nil || title.artwork(kind, in: downloads) == nil else { return nil }
        let image = switch kind {
        case .poster: item.poster
        case .backdrop: item.backdrop
        case .logo: item.logo
        case .still: nil as ImageRef?
        }
        return image.flatMap { app.service?.imageURL($0, maxWidth: kind == .logo ? 1280 : kind.maxWidth) }
    }

    /// The logo of the chosen source. The saved one stands in until it loads.
    private var onlineLogo: URL? {
        providerMetadata?.logo ?? serverArt(.logo)
    }

    private func displayName(_ title: DownloadTitle) -> String {
        // the record's name is the one of the source on the day of the download
        let name = (providerMetadata?.name ?? model?.details?.item.name)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return name.isEmpty ? title.name : name
    }

    private func logoURL(_ title: DownloadTitle) -> URL? {
        if let remote = onlineLogo,
           resolvedProviderLogo == remote || ImagePipeline.shared.cached(remote) != nil {
            return remote
        }
        return title.artwork(.logo, in: downloads)
    }

    private func backdropSources(_ title: DownloadTitle) -> [URL] {
        var sources: [URL] = []
        if let provider = providerMetadata {
            sources.append(contentsOf: ArtworkURL.hero(provider))
        }
        let local = [
            serverArt(.backdrop),
            title.artwork(.backdrop, in: downloads),
            title.artwork(.still, in: downloads),
            title.artwork(.poster, in: downloads),
            serverArt(.poster),
        ].compactMap { $0 }
        for url in local where !sources.contains(url) {
            sources.append(url)
        }
        return sources
    }

    private func page(_ title: DownloadTitle) -> some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(container: proxy)
            let page = TitlePageGeometry(metrics: metrics, topInset: proxy.safeAreaInsets.top,
                                         windowTopInset: TitleScreen.windowTopInset,
                                         tabBarOnTop: sizeClass == .regular, logo: logoAnalysis,
                                         trailingControl: TitleAccountControl.width(asks: openAsk != nil))
            let name = displayName(title)
            let logo = logoURL(title)
            // the title page's identity, with every source. without it, light mode kept the
            // colored logo here
            let plain = model?.plainLogoTitle
            ScrollView(.vertical) {
                VStack(alignment: .leading, spacing: 0) {
                    hero(title, name: name, logo: logo, plainTitle: plain, page: page)
                    details(title, page: page)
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
            .headerScrollEdge(height: page.toolbar.height, shown: scrollEdgeShown) {
                TitleToolbar(header: header, page: page, title: name, logoURL: logo,
                             plainTitle: plain, waitsForPlainTitle: plain == nil && isLoadingDetails, back: { dismiss() })
            }
            .ignoresSafeArea(edges: .top)
        }
    }

    private func hero(_ title: DownloadTitle, name: String, logo: URL?, plainTitle: PlainLogoTitle?,
                      page: TitlePageGeometry) -> some View {
        return TitleIdentity(header: header, url: logo, title: name, plainTitle: plainTitle,
                             waitsForPlainTitle: plainTitle == nil && isLoadingDetails,
                             waitsForLogo: logo == nil && loadingProviderLogo,
                             page: page)
            .padding(.top, page.topInset + 48)
            .padding(.bottom, page.identityGap)
            .frame(maxWidth: .infinity, minHeight: page.artworkHeight, alignment: .bottom)
            .background(alignment: .top) {
                TitleBackdrop(header: header, sources: backdropSources(title), identity: title.id,
                              height: page.artworkHeight + page.overlap - 4)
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

    private func details(_ title: DownloadTitle, page: TitlePageGeometry) -> some View {
        let metrics = page.metrics
        let roomy = page.roomy
        return VStack(alignment: .leading, spacing: roomy ? 32 : 20) {
            summary(title, page: page)
                .frame(maxWidth: TitleLayout.contentMaxWidth(roomy: roomy).map { CGFloat($0) }, alignment: roomy ? .leading : .center)
                .frame(maxWidth: .infinity, alignment: roomy ? .leading : .center)
                .padding(.horizontal, metrics.gutter)
            if title.isSeries {
                episodes(title, metrics: metrics)
            }
            if let model {
                TitleLowerSections(model: model, metrics: metrics, savedPhotos: savedPhotos)
                    .modifier(TitleRailArt(model: model, metrics: metrics))
            }
        }
    }

    /// The title page's top half: identity line, fact chips, Play, the
    /// synopsis and the credits.
    private func summary(_ title: DownloadTitle, page: TitlePageGeometry) -> some View {
        let roomy = page.roomy
        let facts = model.map { TitleFacts.Content(model: $0) } ?? TitleFacts.Content()
        let waitsForFacts = isLoadingDetails && facts == TitleFacts.Content()
        return VStack(alignment: roomy ? .leading : .center, spacing: 20) {
            // the title page's spacing: the line reads with the logo, the
            // chips a step under it
            VStack(alignment: roomy ? .leading : .center, spacing: Spacing.l) {
                MetadataLine(parts: identityLine(title), role: roomy ? .metadataWide : .metadata,
                             alignment: roomy ? .leading : .center)
                    .padding(.top, page.metrics.heroIdentityGap - page.identityGap)
                // one unseen chip keeps the row while the facts load, so the buttons do not move
                if waitsForFacts || facts != TitleFacts.Content() {
                    TitleFacts(content: waitsForFacts ? .init(release: " ") : facts, centered: !roomy)
                        .opacity(waitsForFacts ? 0 : 1)
                        .accessibilityHidden(waitsForFacts)
                }
            }
            .frame(maxWidth: .infinity, alignment: roomy ? .leading : .center)
            actions(title)
                .frame(maxWidth: TitleLayout.actionsMaxWidth(roomy: roomy).map { CGFloat($0) })
            if let overview = overview(title) {
                Synopsis(text: overview)
            } else if isLoadingDetails {
                SynopsisPlaceholder()
            } else {
                Synopsis(text: "No description is available.")
            }
            credits(width: page.bodyWidth)
        }
    }

    /// The facts are on their way, from the files or the server.
    private var isLoadingDetails: Bool { model?.isLoadingDetails ?? true }

    /// The title page's rows: Play, then the Download pill with Shuffle,
    /// Watched and Like. With nothing to play yet, the pill takes Play's place.
    private func actions(_ title: DownloadTitle) -> some View {
        let next = title.next
        let progress = next.flatMap(Self.progress)
        // "S01E04", as on the title page
        let episode = next.flatMap { record in
            title.isSeries ? record.item.seasonNumber.flatMap { season in
                record.item.episodeNumber.map { TitleFormat.episodeCode(season: season, episode: $0) } } : nil
        }
        // a movie's own pill can also ask for a version. one for all the files otherwise
        let pill = next == nil && title.records.count == 1 && !title.isSeries
            ? AnyView(TitleDownloadButton(item: title.lead.item, state: downloadState))
            : AnyView(downloadPill(title))
        return TitleActions(
            verb: progress == nil ? "Play" : "Resume",
            detail: episode,
            isLoading: false,
            canPlay: next != nil,
            showsShuffle: title.isSeries && title.ready.count > 1,
            canShuffle: true,
            liked: model?.liked ?? false,
            progress: progress,
            watched: next == nil ? nil : isWatched(title),
            play: { if let next { play(next) } },
            shuffle: { shuffle(title) },
            like: { model?.toggleLike() },
            toggleWatched: { toggleWatched(title) },
            secondary: next == nil ? nil : pill,
            inPlaceOfPlay: next == nil ? pill : nil,
            playHint: "Plays the downloaded file"
        )
    }

    private static func progress(_ record: DownloadRecord) -> (fraction: Double, left: TimeLeftLabel)? {
        guard !record.isPlayed, record.positionSeconds > 0,
              let duration = record.durationSeconds, duration > 0 else { return nil }
        return (min(1, record.positionSeconds / duration), TimeLeftLabel(seconds: duration - record.positionSeconds))
    }

    /// "TV show · Comedy · Drama", as on the title page and the Home hero.
    private func identityLine(_ title: DownloadTitle) -> [String] {
        var item = model?.item ?? title.summary
        if let genres = model?.details?.genres, !genres.isEmpty { item.genres = genres }
        return HeroPresentation.metadata(for: item, rating: false)
    }

    /// "3 episodes · 5.74 GB" or "21 GB".
    private static func saved(_ records: [DownloadRecord], episodes: Bool) -> String {
        let bytes = records.reduce(Int64(0)) { $0 + max(0, $1.receivedBytes) }
        return ((episodes ? [DownloadDisplay.episodes(records.count)] : []) + [DownloadDisplay.bytes(bytes)])
            .joined(separator: " · ")
    }

    private func overview(_ title: DownloadTitle) -> String? {
        let text = model?.details?.overview ?? (title.isSeries ? nil : title.lead.item.overview)
        return text?.isEmpty == false ? text : nil
    }

    @ViewBuilder
    private func credits(width: CGFloat) -> some View {
        let crew = model?.details?.crew ?? []
        let creators = TitleScreen.names(crew, credit: "Creator")
        let directors = TitleScreen.names(crew, credit: "Director")
        let writers = TitleScreen.names(crew, credit: "Writer")
        if !creators.isEmpty || !directors.isEmpty || !writers.isEmpty {
            // as on the title page: the credits read with the synopsis
            TitleCredits(creators: creators, directors: directors, writers: writers, width: width)
                .padding(.top, -Spacing.s)
        }
    }

    // MARK: Episodes

    /// The title page's season menu over one rail of cards. The menu
    /// lists only seasons with saved episodes, and the rail only those
    /// episodes, so episodes 1, 3 and 5 show as those three cards.
    private func episodes(_ title: DownloadTitle, metrics: LayoutMetrics) -> some View {
        let layout = EpisodeCardLayout(availableWidth: metrics.width, fontScale: TypeRole.body.fontScale(at: dynamicTypeSize))
        let bySeason = Dictionary(grouping: title.records) { $0.item.seasonNumber ?? 0 }
        let numbers = bySeason.keys.sorted()
        let fallback = title.next?.item.seasonNumber ?? numbers.first ?? 0
        let season = chosenSeason.flatMap { numbers.contains($0) ? $0 : nil } ?? fallback
        let seasons = numbers.map { number in
            // the show's own season names when the details have them
            model?.seasons.first { $0.number == number }
                ?? SeriesSeason(id: "\(title.id)-\(number)", number: number, name: nil, episodeCount: nil)
        }
        return VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: Spacing.s) {
                SeasonMenu(seasons: seasons, selected: season) { chosenSeason = $0 }
                Spacer(minLength: Spacing.m)
                // what this season holds on the device, beside the episodes
                // it counts; the title page has no place for it up top
                Text(Self.saved(bySeason[season] ?? [], episodes: true))
                    .navigatorFont(.footnote)
                    .monospacedDigit()
                    .foregroundStyle(Palette.mutedForeground)
                    .lineLimit(1)
            }
            .padding(.horizontal, metrics.gutter)
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: EpisodeCardLayout.gap) {
                    ForEach(bySeason[season] ?? []) { record in
                        if let card = card(record, title: title, layout: layout) {
                            card
                                // on the card, so the dialog grows out of the episode you held,
                                // not from wherever the finger last touched
                                .confirmationDialog(record.state == .ready ? "Remove download?" : "Cancel download?",
                                                    isPresented: Binding(
                                                        get: { episodeRemoval?.id == record.id },
                                                        set: { if !$0 { episodeRemoval = nil } }
                                                    ), titleVisibility: .visible) {
                                    Button(record.state == .ready ? "Remove download" : "Cancel download", role: .destructive) {
                                        episodeRemoval = nil
                                        DownloadMotion.remove([record.id], from: downloads, reduceMotion: reduceMotion, haptics: haptics)
                                    }
                                    Button(record.state == .ready ? "Keep download" : "Keep downloading", role: .cancel) {}
                                } message: {
                                    Text(record.state == .ready
                                         ? "Delete \(record.item.name) from this device? You can download it again later."
                                         : "Stop downloading \(record.item.name) and delete the partial file?")
                                }
                                .transition(DownloadMotion.exit(reduceMotion: reduceMotion))
                        }
                    }
                }
                .scrollTargetLayout()
                .padding(.bottom, 6)
            }
            .contentMargins(.horizontal, metrics.gutter, for: .scrollContent)
            .scrollIndicators(.hidden)
            .scrollClipDisabled()
            .scrollTargetBehavior(.cardAligned)
            // a new season starts at its first card
            .id(season)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("episode-carousel")
    }

    /// The title page's Download pill for all the files together. It shows
    /// their combined progress, or "Downloaded", and opens the menu.
    private func downloadPill(_ title: DownloadTitle) -> some View {
        let isResuming = title.records.contains { resuming.contains($0.id) }
        let phase = isResuming && !title.phase.isActive ? .preparing : title.phase
        return Menu {
            manageMenu(title)
        } label: {
            DownloadPillLabel(phase: phase, speed: DownloadDisplay.speed(title.records), failure: title.status)
        }
        .menuStyle(.button)
        .pillButton(.secondary)
        .modifier(removalDialog(of: title))
        .accessibilityLabel(phase == .failed ? title.status : phase.label)
        .accessibilityValue(phase.percent.map { "\($0) percent" } ?? "")
        .accessibilityHint("Shows download options")
        .accessibilityIdentifier("downloaded-title-manage")
    }

    /// Pause, resume and remove for the whole title. A movie saved in
    /// several versions lists each one, because they are different files.
    @ViewBuilder
    private func manageMenu(_ title: DownloadTitle) -> some View {
        if !title.isSeries, title.records.count > 1 {
            ForEach(title.records) { version in
                Section(Self.versionLine(version)) {
                    let action = DownloadRingAction(version, canResume: downloads.canResume(version.id))
                    Button(action.title(for: version), systemImage: Self.symbol(action, record: version)) {
                        perform(action, on: version)
                    }
                    let one = DownloadTitle(id: title.id, isSeries: false, records: [version])
                    removeButton(one, label: version.state == .ready ? "Remove this version" : "Cancel this version")
                }
            }
            Section { removeButton(title) }
        } else {
            if let reason = DownloadDisplay.reason(title) {
                Section(reason) { transferButtons(title) }
            } else {
                transferButtons(title)
            }
            Section(title.isSeries ? Self.saved(title.records, episodes: true) : Self.versionLine(title.lead)) {
                removeButton(title)
            }
        }
    }

    private func transferButtons(_ title: DownloadTitle) -> some View {
        DownloadTransferButtons(title: title) {
            haptics.play(.selection)
            downloads.pause(title)
        } resume: {
            for record in title.pending where downloads.canResume(record.id) { resume(record) }
        }
    }

    private func removeButton(_ title: DownloadTitle, label: String? = nil) -> some View {
        Button(role: .destructive) {
            removal = title
        } label: {
            DestructiveMenuLabel(label ?? DownloadRemoval.action(title),
                                 systemImage: DownloadRemoval.symbol(cancels: DownloadRemoval.cancels(title)))
        }
    }

    /// "2160p HEVC Dolby Vision · 21 GB".
    private static func versionLine(_ record: DownloadRecord) -> String {
        [DownloadDisplay.version(record), saved([record], episodes: false)].compactMap { $0 }.joined(separator: " · ")
    }

    /// The confirmation, which comes out of the button that asked for it.
    private func removalDialog(of title: DownloadTitle) -> RemovalDialog {
        RemovalDialog(removal: $removal, whole: title) { removed in
            DownloadMotion.remove(removed.records.map(\.id), from: downloads, reduceMotion: reduceMotion, haptics: haptics)
        }
    }

    private struct RemovalDialog: ViewModifier {
        @Binding var removal: DownloadTitle?
        /// The title with all its files. `removal` can hold one version of a movie.
        let whole: DownloadTitle
        let remove: (DownloadTitle) -> Void

        func body(content: Content) -> some View {
            content.confirmationDialog(title(removal ?? whole), isPresented: Binding(
                get: { removal != nil },
                set: { if !$0 { removal = nil } }
            ), titleVisibility: .visible, presenting: removal) { title in
                Button(isOneOfSeveral(title) ? "Remove version" : DownloadRemoval.action(title), role: .destructive) {
                    removal = nil
                    remove(title)
                }
                Button(DownloadRemoval.keep(title), role: .cancel) {}
            } message: { title in
                Text(message(title))
            }
        }

        /// One saved version of a movie goes and the others stay.
        private func isOneOfSeveral(_ title: DownloadTitle) -> Bool {
            title.records.count < whole.records.count && !DownloadRemoval.cancels(title)
        }

        private func title(_ title: DownloadTitle) -> String {
            isOneOfSeveral(title) ? "Remove this version?" : DownloadRemoval.title(title)
        }

        private func message(_ title: DownloadTitle) -> String {
            guard isOneOfSeveral(title), let version = DownloadDisplay.version(title.lead) else {
                return DownloadRemoval.message(title)
            }
            return "Deletes \(version) from this device. Your other versions stay."
        }
    }

    /// A ready episode plays when you tap it. One on its way shows its
    /// ring in the corner, and a tap pauses, resumes or retries it.
    private func card(_ record: DownloadRecord, title: DownloadTitle, layout: EpisodeCardLayout) -> EpisodeCard? {
        guard let episode = SeriesEpisode(download: record) else { return nil }
        let isReady = record.state == .ready
        let action = DownloadRingAction(record, canResume: downloads.canResume(record.id))
        var card = EpisodeCard(
            episode: episode,
            catalog: model?.catalogEpisode(episode),
            layout: layout,
            fallback: downloads.artworkURL(for: record.id, kind: .still) ?? title.artwork(.backdrop, in: downloads),
            play: { perform(action, on: record) },
            hint: isReady ? "Plays the downloaded file" : action.title(for: record),
            factsOverride: DownloadEpisodeFacts.facts(record, phase: resuming.contains(record.id) ? .preparing : DownloadPhase(record)),
            factsAlternatives: DownloadEpisodeFacts.shorter(record)
        )
        card.factsRing = isReady ? nil : (resuming.contains(record.id) ? .preparing : DownloadPhase(record))
        card.primary = isReady ? nil : (action.title(for: record), Self.symbol(action, record: record))
        card.remove = (isReady ? "Remove download" : "Cancel download", DownloadRemoval.symbol(cancels: !isReady),
                       { episodeRemoval = record })
        return card
    }

    private static func symbol(_ action: DownloadRingAction, record: DownloadRecord) -> String {
        switch action {
        case .play: "play.fill"
        case .pause: "pause.fill"
        case .resume: record.state == .failed ? "arrow.clockwise" : "arrow.down.circle"
        }
    }

    // MARK: Actions

    private func perform(_ action: DownloadRingAction, on record: DownloadRecord) {
        switch action {
        case .play: play(record)
        case .pause:
            haptics.play(.selection)
            downloads.pause(record.id)
        case .resume: resume(record)
        }
    }

    private func play(_ record: DownloadRecord) {
        if let message = DownloadPlayback.unavailableMessage(record, downloads: downloads) {
            errorMessage = message
            return
        }
        haptics.play(.impact)
        playback.playDownload(record)
    }

    /// A random saved episode other than the one Play names, as on the title page.
    private func shuffle(_ title: DownloadTitle) {
        let next = title.next?.id
        guard let pick = title.ready.filter({ $0.id != next }).randomElement() ?? title.next else { return }
        play(pick)
    }

    // parity: title.mark-watched
    /// The page is about the files on the device, so a show is watched when
    /// its saved episodes are.
    private func isWatched(_ title: DownloadTitle) -> Bool {
        !title.ready.isEmpty && title.ready.allSatisfy(\.isPlayed)
    }

    /// Works with no connection: the files keep it, and the next sync tells
    /// the server.
    private func toggleWatched(_ title: DownloadTitle) {
        downloads.setPlayed(!isWatched(title), ids: title.ready.map(\.id))
        DownloadProgressSync.shared.flush(service: app.service, manager: downloads)
    }

    /// What you watched on another device, from the details that the page has
    /// just loaded.
    private func adoptWatched(_ model: TitleModel) {
        guard model.reachedServer, let title = DownloadTitle.title(id: titleID, in: downloads.records(for: app.downloadAccount)) else { return }
        for record in title.records {
            let watched = title.isSeries
                ? model.episodesBySeason[record.item.seasonNumber ?? 0]?.first { $0.id == record.item.id }?.userData
                : model.details?.userData
            if let watched { downloads.adoptProgress(DownloadRemoteProgress(watched), id: record.id) }
        }
    }

    private func resume(_ record: DownloadRecord) {
        guard resuming.insert(record.id).inserted else { return }
        haptics.play(.selection)
        Task {
            defer { resuming.remove(record.id) }
            do {
                try await downloads.resume(record, service: app.service)
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }
}
#endif
