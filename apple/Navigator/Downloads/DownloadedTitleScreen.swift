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

    @State private var header = TitleHeaderState()
    @State private var scrollEdgeShown = false
    @State private var logoAnalysis: WordmarkAnalysis?
    @State private var downloadState = TitleDownloadState()
    @State private var removal: DownloadTitle?
    @State private var episodeRemoval: DownloadRecord?
    @State private var resuming: Set<UUID> = []
    @State private var errorMessage: String?

    var body: some View {
        let title = DownloadTitle.title(id: titleID, in: downloads.records(for: app.downloadAccount))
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
        .onChange(of: title == nil) { _, gone in
            if gone { dismiss() }
        }
        .task(id: title?.artwork(.logo, in: downloads)) {
            guard let logo = title?.artwork(.logo, in: downloads) else { return }
            logoAnalysis = ImagePipeline.shared.cachedWordmark(logo)
            if logoAnalysis == nil { logoAnalysis = await ImagePipeline.shared.wordmark(for: logo) }
        }
        .confirmationDialog(removal.map(DownloadRemoval.title) ?? "Remove downloads?", isPresented: Binding(
            get: { removal != nil },
            set: { if !$0 { removal = nil } }
        ), titleVisibility: .visible, presenting: removal) { title in
            Button(DownloadRemoval.action(title), role: .destructive) {
                for record in title.records { downloads.remove(record.id) }
                removal = nil
            }
            Button(DownloadRemoval.keep(title), role: .cancel) {}
        } message: { title in
            Text(DownloadRemoval.message(title))
        }
        .confirmationDialog(episodeRemoval?.state == .ready ? "Remove download?" : "Cancel download?", isPresented: Binding(
            get: { episodeRemoval != nil },
            set: { if !$0 { episodeRemoval = nil } }
        ), titleVisibility: .visible, presenting: episodeRemoval) { record in
            Button(record.state == .ready ? "Remove download" : "Cancel download", role: .destructive) {
                downloads.remove(record.id)
                episodeRemoval = nil
            }
            Button(record.state == .ready ? "Keep download" : "Keep downloading", role: .cancel) {}
        } message: { record in
            Text(record.state == .ready
                 ? "Delete \(record.item.name) from this device? You can download it again later."
                 : "Stop downloading \(record.item.name) and delete the partial file?")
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
            VStack(alignment: roomy ? .leading : .center, spacing: 20) {
                MetadataLine(parts: facts(title), role: roomy ? .metadataWide : .metadata,
                             alignment: roomy ? .leading : .center)
                    .padding(.top, page.metrics.heroIdentityGap - page.identityGap)
                VStack(spacing: Spacing.s) {
                    if let next = title.next {
                        OfflinePlayButton(record: next, showsEpisode: title.isSeries) { play(next) }
                    }
                    if !title.isSeries {
                        TitleDownloadButton(item: title.lead.item, state: downloadState)
                    }
                }
                .frame(maxWidth: roomy ? 360 : .infinity)
            }
            .frame(maxWidth: .infinity, alignment: roomy ? .leading : .center)

            if !title.isSeries, let overview = title.lead.item.overview, !overview.isEmpty {
                Synopsis(text: overview)
            }
            if title.isSeries {
                episodes(title)
            }
        }
        .padding(.horizontal, page.metrics.gutter)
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

    private func episodes(_ title: DownloadTitle) -> some View {
        let seasons = Dictionary(grouping: title.records) { $0.item.seasonNumber ?? 0 }
            .sorted { $0.key < $1.key }
        return VStack(alignment: .leading, spacing: Spacing.xxl) {
            ForEach(seasons, id: \.key) { season, records in
                VStack(alignment: .leading, spacing: Spacing.m) {
                    Text(season == 0 ? "Specials" : "Season \(season)")
                        .navigatorFont(.railTitle)
                        .foregroundStyle(Palette.foreground)
                        .accessibilityAddTraits(.isHeader)
                    ForEach(records) { record in
                        DownloadedEpisodeRow(
                            record: record,
                            still: downloads.artworkURL(for: record.id, kind: .still)
                                ?? title.artwork(.backdrop, in: downloads),
                            resuming: resuming.contains(record.id),
                            canResume: downloads.canResume(record.id),
                            perform: { perform($0, on: record) },
                            remove: { episodeRemoval = record }
                        )
                    }
                }
            }
            if title.records.count > 1 {
                Button(role: .destructive) {
                    removal = title
                } label: {
                    Text("Remove all episodes")
                        .foregroundStyle(Palette.destructive)
                        .frame(maxWidth: .infinity)
                }
                .pillButton(.secondary)
                .accessibilityIdentifier("downloaded-title-remove")
            }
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

// MARK: Episode row

/// One downloaded episode: its still with the watch bar, the code, the
/// name and the file. A ready episode plays when you tap it. A transfer
/// has its ring, which pauses, resumes or retries. Touch and hold to
/// remove.
private struct DownloadedEpisodeRow: View {
    let record: DownloadRecord
    let still: URL?
    let resuming: Bool
    let canResume: Bool
    let perform: (DownloadRingAction) -> Void
    let remove: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    /// Keeps the ring for a moment after the file finishes, so its check
    /// and glow show.
    @State private var holdsRing = false

    private var phase: DownloadPhase { resuming ? .preparing : DownloadPhase(record) }
    private var action: DownloadRingAction { DownloadRingAction(record, canResume: canResume) }
    private var isReady: Bool { record.state == .ready }

    var body: some View {
        // The ring is a sibling of the main button, so it keeps its
        // identity when the file finishes and can close with its glow.
        HStack(alignment: .center, spacing: Spacing.s) {
            Button { if isReady { perform(.play) } } label: {
                info.contentShape(Rectangle())
            }
            .cardButton(pressScale: isReady, scale: Motion.episodePressScale)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(spokenLabel)
            .accessibilityHint(isReady ? action.title(for: record) : "")
            if !isReady || holdsRing {
                ring.transition(.opacity)
            }
        }
        .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: Radius.medium, style: .continuous))
        .contextMenu {
            Button(action.title(for: record), systemImage: actionSymbol) { perform(action) }
                .disabled(resuming)
            Button(isReady ? "Remove download" : "Cancel download", systemImage: "trash", role: .destructive, action: remove)
        }
        .onChange(of: record.state) { old, new in
            guard old != .ready, new == .ready else { return }
            holdsRing = true
            Task {
                try? await Task.sleep(for: .seconds(2))
                withAnimation(reduceMotion ? nil : Motion.easeOut(0.3)) { holdsRing = false }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("downloaded-episode-\(record.id.uuidString)")
    }

    private var info: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: Spacing.s))
            : AnyLayout(HStackLayout(alignment: .center, spacing: Spacing.m))
        return layout {
            thumbnail
            VStack(alignment: .leading, spacing: 2) {
                if let code = record.item.episodeCode {
                    Text(code)
                        .navigatorFont(.episodeEyebrow)
                        .foregroundStyle(Palette.mutedForeground)
                }
                Text(record.item.name)
                    .navigatorFont(.episodeTitle)
                    .foregroundStyle(Palette.foreground)
                    .lineLimit(2)
                detail
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private var detail: some View {
        switch phase {
        case .ready:
            Text(readyLine)
                .navigatorFont(.footnote)
                .monospacedDigit()
                .foregroundStyle(Palette.mutedForeground)
                .lineLimit(1)
        case .failed:
            Text(record.errorMessage ?? "Download failed. Try again.")
                .navigatorFont(.footnote)
                .foregroundStyle(Palette.destructive)
                .fixedSize(horizontal: false, vertical: true)
        case .transferring(_?):
            // One line: the speed goes first when it does not fit, then
            // the total.
            ViewThatFits(in: .horizontal) {
                DownloadStatusText(phase: phase, text: DownloadDisplay.transfer(record)).lineLimit(1)
                DownloadStatusText(phase: phase, text: DownloadDisplay.amount(record)).lineLimit(1)
                DownloadStatusText(phase: phase, text: DownloadDisplay.bytes(record.receivedBytes)).lineLimit(1)
            }
        case .transferring(nil):
            DownloadStatusText(phase: phase, text: "Downloading · \(DownloadDisplay.bytes(record.receivedBytes))")
                .lineLimit(1)
        case .paused:
            ViewThatFits(in: .horizontal) {
                DownloadStatusText(phase: phase, text: "Paused · \(DownloadDisplay.amount(record))").lineLimit(1)
                DownloadStatusText(phase: phase, text: "Paused · \(phase.percent ?? 0)%").lineLimit(1)
            }
        case .none, .preparing, .queued, .waiting:
            DownloadStatusText(phase: phase)
        }
    }

    private var readyLine: String {
        var parts: [String] = []
        if let duration = record.durationSeconds, duration > 0 { parts.append("\(Int((duration / 60).rounded())) min") }
        parts.append(DownloadDisplay.bytes(record.receivedBytes))
        if record.isPlayed { parts.append("Watched") }
        return parts.joined(separator: " · ")
    }

    private var thumbnail: some View {
        let width: CGFloat = 128
        let shape = RoundedRectangle(cornerRadius: Radius.medium, style: .continuous)
        return ArtworkImage(url: still, reveal: false, identity: record.id.uuidString)
            .frame(width: width, height: (width * 9 / 16).rounded())
            .overlay(alignment: .bottom) { watchBar(width: width) }
            .overlay {
                if isReady { playBadge }
            }
            .clipShape(shape)
            // A neutral edge, never a tinted gray, so the artwork shows no fringe.
            .overlay { shape.strokeBorder(Color(light: 0x000000, lightOpacity: 0.1, dark: 0xFFFFFF, darkOpacity: 0.1), lineWidth: 1) }
            .accessibilityHidden(true)
    }

    @ViewBuilder
    private func watchBar(width: CGFloat) -> some View {
        if isReady, !record.isPlayed, let duration = record.durationSeconds, duration > 0, record.positionSeconds > 0 {
            let fraction = min(1, record.positionSeconds / duration)
            ZStack(alignment: .leading) {
                Capsule().fill(Palette.Resume.track)
                Capsule().fill(Palette.Resume.fill)
                    .frame(width: max(3, (width - 12) * fraction))
            }
            .frame(width: width - 12, height: 3)
            .padding(.bottom, 6)
        }
    }

    private var playBadge: some View {
        LucideIcon(.play, size: 12, strokeWidth: 2.5, filled: true)
            .foregroundStyle(.white)
            .offset(x: 1)
            .frame(width: 28, height: 28)
            .background(Color.black.opacity(0.5), in: Circle())
    }

    private var ring: some View {
        Button { perform(action) } label: {
            DownloadRing(phase: phase, diameter: 36)
                .frame(width: ControlMetrics.minHeight, height: ControlMetrics.minHeight)
                .contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .disabled(resuming)
        // A finished ring stays only to show its check.
        .allowsHitTesting(!isReady)
        .accessibilityLabel(action.title(for: record))
        .accessibilityValue(phase.spokenValue)
        .accessibilityHint(record.item.name)
        .accessibilityIdentifier("download-ring-\(record.id.uuidString)")
    }

    private var actionSymbol: String {
        switch action {
        case .play: "play.fill"
        case .pause: "pause.fill"
        case .resume: record.state == .failed ? "arrow.clockwise" : "arrow.down.circle"
        }
    }

    private var spokenLabel: String {
        let status = isReady ? readyLine : phase.spokenValue
        return [record.item.episodeCode, record.item.name, status].compactMap { $0 }.joined(separator: ", ")
    }
}
#endif
