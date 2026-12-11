#if os(iOS)
import NavigatorKit
import SwiftUI

/// A downloaded movie or show, drawn only from the files on the device, so
/// it works with no connection. It has the title page's backdrop under
/// the progressive blur, the logo and Play. A movie has its download
/// button below Play. A show lists its downloaded episodes by season.
struct DownloadedTitleScreen: View {
    let titleID: String

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var header = TitleHeaderState()
    @State private var scrollEdgeShown = false
    @State private var logoAnalysis: WordmarkAnalysis?
    @State private var downloadState = TitleDownloadState()
    @State private var removal: DownloadTitle?
    @State private var episodeRemoval: DownloadRecord?
    @State private var resuming: Set<UUID> = []
    @State private var errorMessage: String?
    /// The title as it last had files, drawn while the page closes.
    @State private var lastTitle: DownloadTitle?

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
        .task(id: title?.artwork(.logo, in: downloads)) {
            guard let logo = title?.artwork(.logo, in: downloads) else { return }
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

    private func page(_ title: DownloadTitle) -> some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(container: proxy)
            let page = TitlePageGeometry(metrics: metrics, topInset: proxy.safeAreaInsets.top, logo: logoAnalysis)
            let logo = title.artwork(.logo, in: downloads)
            ScrollView(.vertical) {
                VStack(alignment: .leading, spacing: 0) {
                    hero(title, logo: logo, page: page)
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
                TitleToolbar(header: header, page: page, title: title.name, logoURL: logo,
                             plainTitle: nil, waitsForPlainTitle: false, back: { dismiss() })
            }
            .ignoresSafeArea(edges: .top)
        }
    }

    private func hero(_ title: DownloadTitle, logo: URL?, page: TitlePageGeometry) -> some View {
        let backdrop = title.artwork(.backdrop, in: downloads)
            ?? title.artwork(.still, in: downloads)
            ?? title.artwork(.poster, in: downloads)
        return TitleIdentity(header: header, url: logo, title: title.name, plainTitle: nil,
                             waitsForPlainTitle: false, waitsForLogo: false, page: page)
            .padding(.top, page.topInset + 48)
            .padding(.bottom, page.identityGap)
            .frame(maxWidth: .infinity, minHeight: page.artworkHeight, alignment: .bottom)
            .background(alignment: .top) {
                TitleBackdrop(header: header, url: backdrop, identity: title.id,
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
        let roomy = page.roomy
        return VStack(alignment: .leading, spacing: roomy ? 32 : 24) {
            summary(title, page: page)
                .padding(.horizontal, page.metrics.gutter)
            if title.isSeries {
                episodes(title, metrics: page.metrics)
            }
        }
    }

    private func summary(_ title: DownloadTitle, page: TitlePageGeometry) -> some View {
        let roomy = page.roomy
        return VStack(alignment: .leading, spacing: roomy ? 32 : 24) {
            VStack(alignment: roomy ? .leading : .center, spacing: 20) {
                MetadataLine(parts: facts(title), role: roomy ? .metadataWide : .metadata,
                             alignment: roomy ? .leading : .center)
                    .padding(.top, page.metrics.heroIdentityGap - page.identityGap)
                // The title page's action row: Play, then one round button.
                // A movie still on its way has no Play yet, so its Download
                // pill shows the transfer instead.
                Group {
                    if let next = title.next {
                        HStack(spacing: Spacing.s) {
                            OfflinePlayButton(record: next, showsEpisode: title.isSeries) { play(next) }
                                .frame(width: roomy ? nil : Self.playWidth(title, bodyWidth: page.bodyWidth))
                            manageButton(title)
                        }
                    } else if !title.isSeries {
                        TitleDownloadButton(item: title.lead.item, state: downloadState)
                    }
                }
                .frame(maxWidth: roomy ? 360 : .infinity)
            }
            .frame(maxWidth: .infinity, alignment: roomy ? .leading : .center)

            if !title.isSeries, let overview = title.lead.item.overview, !overview.isEmpty {
                Synopsis(text: overview)
            }
        }
    }

    /// Play is as wide as on the title page, where it shares the row with
    /// Shuffle, Watched and Like for a show, or Watched and Like for a
    /// movie. The offline row is then centered under the logo.
    private static func playWidth(_ title: DownloadTitle, bodyWidth: CGFloat) -> CGFloat {
        let buttons: CGFloat = title.isSeries ? 3 : 2
        return max(ControlMetrics.minHeight * 3, bodyWidth - buttons * (ControlMetrics.minHeight + Spacing.s))
    }

    private func facts(_ title: DownloadTitle) -> [String] {
        if title.isSeries {
            return [title.genre, DownloadDisplay.episodes(title.records.count), DownloadDisplay.bytes(title.receivedBytes)]
                .compactMap { $0 }
        }
        return [title.year.map(String.init), title.genre, title.lead.durationSeconds.map(Self.runtime),
                DownloadDisplay.bytes(title.receivedBytes)]
            .compactMap { $0 }
    }

    // MARK: Episodes

    /// The downloaded episodes on the title page's own cards, one rail
    /// for each season, so episodes 1, 3 and 5 show as those three cards.
    private func episodes(_ title: DownloadTitle, metrics: LayoutMetrics) -> some View {
        let layout = EpisodeCardLayout(availableWidth: metrics.width, fontScale: TypeRole.body.fontScale(at: dynamicTypeSize))
        let seasons = Dictionary(grouping: title.records) { $0.item.seasonNumber ?? 0 }
            .sorted { $0.key < $1.key }
        return VStack(alignment: .leading, spacing: Spacing.xxl) {
            ForEach(seasons, id: \.key) { season, records in
                VStack(alignment: .leading, spacing: Spacing.s) {
                    Text(season == 0 ? "Specials" : "Season \(season)")
                        .navigatorFont(.railTitle)
                        .foregroundStyle(Palette.foreground)
                        .accessibilityAddTraits(.isHeader)
                        .padding(.horizontal, metrics.gutter)
                    ScrollView(.horizontal) {
                        LazyHStack(alignment: .top, spacing: EpisodeCardLayout.gap) {
                            ForEach(records) { record in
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
                                                DownloadMotion.remove([record.id], from: downloads, reduceMotion: reduceMotion)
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
                }
            }
        }
    }

    /// The title's download ring beside Play. It shows the combined
    /// progress, or a check once every file is saved, and opens a menu to
    /// remove the files.
    private func manageButton(_ title: DownloadTitle) -> some View {
        Menu {
            Button(role: .destructive) {
                removal = title
            } label: {
                DestructiveMenuLabel(DownloadRemoval.action(title),
                                     systemImage: DownloadRemoval.symbol(cancels: DownloadRemoval.cancels(title)))
            }
        } label: {
            DownloadRing(phase: title.phase, diameter: ControlMetrics.iconSize + 2)
        }
        .menuStyle(.button)
        .glassIconButton()
        // the confirmation comes out of the button that asked for it
        .confirmationDialog(DownloadRemoval.title(title), isPresented: Binding(
            get: { removal != nil },
            set: { if !$0 { removal = nil } }
        ), titleVisibility: .visible, presenting: removal) { title in
            Button(DownloadRemoval.action(title), role: .destructive) {
                removal = nil
                DownloadMotion.remove(title.records.map(\.id), from: downloads, reduceMotion: reduceMotion)
            }
            Button(DownloadRemoval.keep(title), role: .cancel) {}
        } message: { title in
            Text(DownloadRemoval.message(title))
        }
        .accessibilityLabel("Manage download")
        .accessibilityValue(title.phase.spokenValue)
        .accessibilityIdentifier("downloaded-title-manage")
    }

    /// A ready episode plays when you tap it. One on its way shows its
    /// ring in the corner, and a tap pauses, resumes or retries it.
    private func card(_ record: DownloadRecord, title: DownloadTitle, layout: EpisodeCardLayout) -> EpisodeCard? {
        guard let episode = SeriesEpisode(download: record) else { return nil }
        let isReady = record.state == .ready
        let action = DownloadRingAction(record, canResume: downloads.canResume(record.id))
        var card = EpisodeCard(
            episode: episode,
            catalog: nil,
            layout: layout,
            fallback: downloads.artworkURL(for: record.id, kind: .still) ?? title.artwork(.backdrop, in: downloads),
            play: { perform(action, on: record) },
            hint: isReady ? "Plays the downloaded file" : action.title(for: record),
            factsOverride: Self.facts(record, phase: resuming.contains(record.id) ? .preparing : DownloadPhase(record)),
            factsAlternatives: Self.shorterFacts(record)
        )
        card.factsRing = isReady ? nil : (resuming.contains(record.id) ? .preparing : DownloadPhase(record))
        card.primary = isReady ? nil : (action.title(for: record), Self.symbol(action, record: record))
        card.remove = (isReady ? "Remove download" : "Cancel download", DownloadRemoval.symbol(cancels: !isReady),
                       { episodeRemoval = record })
        return card
    }

    /// The time left or the runtime and the file size for a ready episode,
    /// or the transfer for one on its way.
    private static func facts(_ record: DownloadRecord, phase: DownloadPhase) -> [EpisodeFact] {
        func fact(_ text: String) -> EpisodeFact { EpisodeFact(text: text, spoken: text) }
        switch phase {
        case .ready:
            var facts: [EpisodeFact] = []
            if let episode = SeriesEpisode(download: record), let left = episode.timeLeft {
                facts.append(EpisodeFact(text: left.label, spoken: left.spoken))
            } else if record.isPlayed {
                facts.append(fact("Watched"))
            } else if let duration = record.durationSeconds, duration > 0 {
                facts.append(fact(runtime(duration)))
            }
            facts.append(fact(DownloadDisplay.bytes(record.receivedBytes)))
            return facts
        case .transferring(_?):
            return [fact(DownloadDisplay.amount(record))] + (DownloadDisplay.speed(record).map { [fact($0)] } ?? [])
        case .paused:
            return [fact("Paused"), fact(DownloadDisplay.amount(record))]
        case .failed:
            return [fact("Download failed")]
        case .none, .preparing, .queued, .waiting, .transferring(nil):
            return [fact(phase.label)]
        }
    }

    /// While bytes arrive, the line first drops the total, then the speed.
    private static func shorterFacts(_ record: DownloadRecord) -> [[EpisodeFact]] {
        guard let speed = DownloadDisplay.speed(record) else { return [] }
        let received = DownloadDisplay.bytes(record.receivedBytes)
        return [
            [EpisodeFact(text: received, spoken: received), EpisodeFact(text: speed, spoken: speed)],
            [EpisodeFact(text: received, spoken: received)],
        ]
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

    /// "2h 46m" or "48m".
    private static func runtime(_ seconds: Double) -> String {
        let minutes = Int((seconds / 60).rounded())
        return minutes >= 60 ? "\(minutes / 60)h \(minutes % 60)m" : "\(minutes)m"
    }
}

// MARK: Play

/// The title page's Play button for a file on the device: Play, or Resume
/// with the bar and time left. A show names the episode.
private struct OfflinePlayButton: View {
    let record: DownloadRecord
    let showsEpisode: Bool
    let action: () -> Void

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.usesLiquidGlass) private var usesLiquidGlass

    private var progress: (fraction: Double, left: TimeLeftLabel)? {
        guard !record.isPlayed, record.positionSeconds > 0,
              let duration = record.durationSeconds, duration > 0 else { return nil }
        return (min(1, record.positionSeconds / duration), TimeLeftLabel(seconds: duration - record.positionSeconds))
    }

    var body: some View {
        let progress = progress
        let verb = progress == nil ? "Play" : "Resume"
        let detail = showsEpisode ? record.item.episodeCode : nil
        styled(Button(action: action) {
            PlayActionLabel(verb: verb, detail: detail, progress: progress.map { ($0.fraction, $0.left.label) })
                .frame(maxWidth: .infinity)
        })
        .accessibilityLabel(([detail.map { "\(verb) \($0)" } ?? verb] + [progress?.left.spoken].compactMap { $0 })
            .joined(separator: ", "))
        .accessibilityHint("Plays the downloaded file")
        .accessibilityIdentifier("downloaded-title-play")
    }

    @ViewBuilder
    private func styled(_ button: some View) -> some View {
        if #available(iOS 26, *), usesLiquidGlass {
            let colors = Palette.Action.colors(for: colorScheme)
            button
                .buttonStyle(.glassProminent)
                .buttonBorderShape(.capsule)
                .controlSize(.large)
                .navigatorFont(.action)
                .lineLimit(1)
                .foregroundStyle(colors.label)
                .tint(colors.fill)
                .environment(\.pillLabel, colors.label)
                .environment(\.pillDetail, colors.detail)
                .environment(\.colorScheme, colors.glassScheme)
        } else {
            button.pillButton(.action)
        }
    }
}
#endif
