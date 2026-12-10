#if os(iOS)
import NavigatorKit
import SwiftUI

/// The local library does not query Jellyfin to list or play saved files.
/// Transfers sit at the top with their rings. Saved files follow, grouped
/// by show, with movies first. A file that finishes while the page is open
/// stays in place for a moment so its ring can close, then moves down.
struct DownloadsScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(PlaybackController.self) private var playback
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var showsSignIn = false
    @State private var removal: DownloadRecord?
    @State private var resuming: Set<UUID> = []
    @State private var errorMessage: String?
    @State private var availableBytes: Int64?
    /// Files that just finished, held in the transfer section while their
    /// ring shows the check.
    @State private var finishing: Set<UUID> = []
    /// The transfers from the last update. A file that finishes is still in
    /// this set on the frame it turns ready, so its row never jumps
    /// sections before `finishing` holds it.
    @State private var lastPending: Set<UUID> = []

    var body: some View {
        let saved = downloads.records(for: app.downloadAccount)
        Group {
            if saved.isEmpty {
                ContentUnavailableView {
                    Label("No downloads", systemImage: "arrow.down.circle")
                } description: {
                    Text(app.service == nil
                         ? "Sign in to Jellyfin to download movies and episodes."
                         : "Download a movie or episode to watch it offline.")
                } actions: {
                    Button(app.service == nil ? "Sign in" : "Browse Home") {
                        if app.service == nil {
                            showsSignIn = true
                        } else {
                            router.tab = .home
                        }
                    }
                    .pillButton(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Palette.background)
            } else {
                list(saved)
            }
        }
        .navigationTitle("Downloads")
        .navigationBarTitleDisplayMode(.large)
        .sheet(isPresented: $showsSignIn) {
            SignInView(presentation: sizeClass == .regular ? .dialog : .sheet)
        }
        .onChange(of: app.service != nil) { _, signedIn in
            if signedIn { showsSignIn = false }
        }
        .onAppear { lastPending = DownloadSnapshot(saved).pending }
        .onChange(of: DownloadSnapshot(saved)) { old, new in
            hold(new.ready.intersection(old.pending))
            lastPending = new.pending
        }
        .task(id: saved.count) { availableBytes = Self.availableCapacity() }
        .confirmationDialog(removal.map(removalTitle) ?? "Remove download?", isPresented: Binding(
            get: { removal != nil },
            set: { if !$0 { removal = nil } }
        ), titleVisibility: .visible, presenting: removal) { record in
            Button(record.state == .ready ? "Remove download" : "Cancel download", role: .destructive) {
                remove(record)
            }
            Button(record.state == .ready ? "Keep download" : "Keep downloading", role: .cancel) {}
        } message: { record in
            Text(record.state == .ready
                 ? "Delete \(record.item.name) from this device? You can download it again later."
                 : "Stop downloading \(record.item.name) and delete the partial file?")
        }
        .alert("Downloads", isPresented: Binding(
            get: { errorMessage != nil },
            set: { if !$0 { errorMessage = nil } }
        )) {
            Button("OK", role: .cancel) { errorMessage = nil }
        } message: {
            Text(errorMessage ?? "")
        }
        .accessibilityIdentifier("downloads-screen")
    }

    // MARK: List

    private func list(_ saved: [DownloadRecord]) -> some View {
        let held = finishing.union(lastPending)
        let active = saved
            .filter { $0.state != .ready || held.contains($0.id) }
            .sorted { $0.createdAt < $1.createdAt }
        let groups = DownloadGroup.groups(saved.filter { $0.state == .ready && !held.contains($0.id) })
        let storage = storageLine(saved)
        return Form {
            if !active.isEmpty {
                Section {
                    ForEach(active) { record in
                        row(record, showsSeries: true)
                    }
                } header: {
                    ListHeader("Downloading")
                } footer: {
                    ListFooter(groups.isEmpty
                               ? "Downloads use Wi-Fi and pause on a low data connection. \(storage)"
                               : "Downloads use Wi-Fi and pause on a low data connection.")
                }
                .groupedRows()
            }
            ForEach(groups) { group in
                Section {
                    ForEach(group.records) { record in
                        row(record, showsSeries: group.kind == .movies)
                    }
                } header: {
                    ListHeader(group.title)
                } footer: {
                    if group.id == groups.last?.id {
                        ListFooter(storage)
                    }
                }
                .groupedRows()
            }
        }
        .groupedList()
        .animation(reduceMotion ? nil : Motion.easeOut(0.35), value: finishing)
    }

    private func row(_ record: DownloadRecord, showsSeries: Bool) -> some View {
        DownloadRow(
            record: record,
            artwork: downloads.artworkURL(for: record.id),
            showsSeries: showsSeries,
            resuming: resuming.contains(record.id),
            canResume: downloads.canResume(record.id),
            finishing: record.state == .ready && (finishing.contains(record.id) || lastPending.contains(record.id)),
            perform: { perform($0, on: record) },
            remove: { removal = record }
        )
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
        guard downloads.localURL(for: record.id) != nil else {
            errorMessage = "This file is no longer available. Remove it and download it again."
            return
        }
        playback.playDownload(record)
    }

    private func resume(_ record: DownloadRecord) {
        guard let service = app.service else {
            errorMessage = "Sign in to Jellyfin to resume this download."
            return
        }
        guard resuming.insert(record.id).inserted else { return }
        haptics.play(.selection)
        Task {
            defer { resuming.remove(record.id) }
            do {
                try await downloads.resume(record, service: service)
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }

    private func remove(_ record: DownloadRecord) {
        downloads.remove(record.id)
        finishing.remove(record.id)
        removal = nil
        if downloads.records.contains(where: { $0.id == record.id }) {
            errorMessage = "Could not remove this download. Try again."
        }
    }

    private func removalTitle(_ record: DownloadRecord) -> String {
        record.state == .ready ? "Remove download?" : "Cancel download?"
    }

    /// Keeps newly finished files in the transfer section for two seconds.
    private func hold(_ ids: Set<UUID>) {
        guard !ids.isEmpty else { return }
        finishing.formUnion(ids)
        Task {
            try? await Task.sleep(for: .seconds(2))
            finishing.subtract(ids)
        }
    }

    // MARK: Storage

    private func storageLine(_ records: [DownloadRecord]) -> String {
        let used = records.reduce(Int64(0)) { total, record in
            let (sum, overflow) = total.addingReportingOverflow(max(0, record.receivedBytes))
            return overflow ? Int64.max : sum
        }
        let usedText = "\(DownloadDisplay.bytes(used)) used"
        guard let availableBytes else { return usedText }
        return "\(usedText) · \(DownloadDisplay.bytes(availableBytes)) available"
    }

    private static func availableCapacity() -> Int64? {
        let values = try? URL.homeDirectory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return values?.volumeAvailableCapacityForImportantUsage
    }
}

/// Which records were still transferring and which were ready, to notice
/// the moment a file finishes.
private struct DownloadSnapshot: Equatable {
    let pending: Set<UUID>
    let ready: Set<UUID>

    init(_ records: [DownloadRecord]) {
        pending = Set(records.filter { $0.state != .ready }.map(\.id))
        ready = Set(records.filter { $0.state == .ready }.map(\.id))
    }
}

/// Saved files under one heading: all movies, or one show's episodes in
/// season and episode order.
private struct DownloadGroup: Identifiable {
    enum Kind: Equatable { case movies, series }

    let id: String
    let kind: Kind
    let title: String
    let records: [DownloadRecord]

    static func groups(_ records: [DownloadRecord]) -> [DownloadGroup] {
        let movies = records.filter { $0.item.kind != .episode }
            .sorted { $0.item.name.localizedStandardCompare($1.item.name) == .orderedAscending }
        let episodes = Dictionary(grouping: records.filter { $0.item.kind == .episode }) {
            $0.item.seriesID ?? $0.item.seriesName ?? "series"
        }
        let shows = episodes.map { key, records in
            DownloadGroup(
                id: "series-\(key)",
                kind: .series,
                title: records.first?.item.seriesName ?? "Episodes",
                records: records.sorted {
                    ($0.item.seasonNumber ?? 0, $0.item.episodeNumber ?? 0) < ($1.item.seasonNumber ?? 0, $1.item.episodeNumber ?? 0)
                }
            )
        }
        .sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
        let movieGroup = movies.isEmpty ? [] : [DownloadGroup(id: "movies", kind: .movies, title: "Movies", records: movies)]
        return movieGroup + shows
    }
}

// MARK: Row

/// One saved file. A ready file plays when you tap the row. A transfer
/// shows its ring, which pauses, resumes or retries. Swipe left or touch
/// and hold to remove. The bar on the artwork is the watch position, never
/// the download.
private struct DownloadRow: View {
    let record: DownloadRecord
    let artwork: URL?
    /// Movies and the transfer section name the show; a show's own section
    /// already does.
    let showsSeries: Bool
    let resuming: Bool
    let canResume: Bool
    /// Just finished: the closed ring stays for a moment.
    let finishing: Bool
    let perform: (DownloadRingAction) -> Void
    let remove: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    private var phase: DownloadPhase { resuming ? .preparing : DownloadPhase(record) }
    private var action: DownloadRingAction { DownloadRingAction(record, canResume: canResume) }
    private var isReady: Bool { record.state == .ready }

    var body: some View {
        // The ring is a sibling of the row's main button, never inside it,
        // so it keeps its identity when the file finishes and can close
        // with its glow. Borderless buttons take their own taps in a list.
        HStack(alignment: .center, spacing: Spacing.s) {
            main
            if !isReady || finishing {
                ring
            }
        }
        .padding(.vertical, Spacing.xs)
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button(isReady ? "Remove" : "Cancel", systemImage: "trash", action: remove)
                .tint(Palette.destructive)
        }
        .contextMenu {
            Button(action.title(for: record), systemImage: actionSymbol) { perform(action) }
                .disabled(resuming)
            Button(isReady ? "Remove download" : "Cancel download", systemImage: "trash", role: .destructive, action: remove)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("download-row-\(record.id.uuidString)")
    }

    @ViewBuilder
    private var main: some View {
        if isReady {
            Button { perform(.play) } label: {
                info
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(spokenLabel)
            .accessibilityHint(action.title(for: record))
            .accessibilityAddTraits(.isButton)
        } else {
            info
                .accessibilityElement(children: .combine)
        }
    }

    private var info: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: Spacing.s))
            : AnyLayout(HStackLayout(alignment: .center, spacing: Spacing.m))
        return layout {
            thumbnail
            text
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var text: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(record.item.name)
                .navigatorFont(.bodyMedium)
                .foregroundStyle(Palette.foreground)
                .lineLimit(2)
            if let subtitle {
                Text(subtitle)
                    .navigatorFont(.footnote)
                    .foregroundStyle(Palette.mutedForeground)
                    .lineLimit(1)
            }
            detail
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    @ViewBuilder
    private var detail: some View {
        switch phase {
        case .ready:
            Text(readyLine)
                .navigatorFont(.footnote)
                .monospacedDigit()
                .foregroundStyle(Palette.mutedForeground)
                .lineLimit(2)
        case .failed:
            Text(record.errorMessage ?? "Download failed. Try again.")
                .navigatorFont(.footnote)
                .foregroundStyle(Palette.destructive)
                .fixedSize(horizontal: false, vertical: true)
        case .transferring(_?):
            DownloadStatusText(phase: phase, text: DownloadDisplay.transfer(record))
        case .transferring(nil):
            DownloadStatusText(phase: phase, text: "Downloading · \(DownloadDisplay.bytes(record.receivedBytes))")
        case .paused:
            DownloadStatusText(phase: phase, text: "Paused · \(DownloadDisplay.amount(record))")
        case .none, .preparing, .queued, .waiting:
            DownloadStatusText(phase: phase)
        }
    }

    private var subtitle: String? {
        if record.item.kind == .episode {
            let parts = [showsSeries ? record.item.seriesName : nil, record.item.episodeCode].compactMap { $0 }
            return parts.isEmpty ? nil : parts.joined(separator: " · ")
        }
        return record.item.year.map(String.init)
    }

    private var readyLine: String {
        var parts = record.versionSummary.parts()
        parts.append(DownloadDisplay.bytes(record.receivedBytes))
        if record.isPlayed { parts.append("Watched") }
        return parts.joined(separator: " · ")
    }

    // MARK: Artwork

    private var thumbnail: some View {
        let episode = record.item.kind == .episode
        let size = episode ? CGSize(width: 96, height: 54) : CGSize(width: 40, height: 60)
        let shape = RoundedRectangle(cornerRadius: Radius.medium, style: .continuous)
        return ArtworkImage(url: artwork, reveal: false, identity: record.id.uuidString)
            .frame(width: size.width, height: size.height)
            .overlay(alignment: .bottom) { watchBar(width: size.width) }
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
                    .frame(width: max(3, (width - 8) * fraction))
            }
            .frame(width: width - 8, height: 3)
            .padding(.bottom, 4)
        }
    }

    private var playBadge: some View {
        LucideIcon(.play, size: 11, strokeWidth: 2.5, filled: true)
            .foregroundStyle(.white)
            .offset(x: 1)
            .frame(width: 24, height: 24)
            .background(Color.black.opacity(0.5), in: Circle())
    }

    // MARK: Ring

    private var ring: some View {
        Button { perform(action) } label: {
            DownloadRing(phase: phase, diameter: 36)
                .frame(width: ControlMetrics.minHeight, height: ControlMetrics.minHeight)
                .contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .disabled(resuming)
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
        ([record.item.name, subtitle, readyLine]).compactMap { $0 }.joined(separator: ", ")
    }
}

enum DownloadDisplay {
    static func state(_ record: DownloadRecord) -> String {
        DownloadPhase(record).label
    }

    static func fraction(_ record: DownloadRecord) -> Double? {
        guard let expected = record.expectedBytes, expected > 0 else { return nil }
        return min(1, max(0, Double(record.receivedBytes) / Double(expected)))
    }

    static func bytes(_ value: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: max(0, value), countStyle: .file)
    }

    /// "88 MB of 210 MB", or the received amount alone.
    static func amount(_ record: DownloadRecord) -> String {
        var text = bytes(record.receivedBytes)
        if let expected = record.expectedBytes, expected > 0 {
            text += " of \(bytes(expected))"
        }
        return text
    }

    /// The amount with the current speed while bytes are arriving.
    static func transfer(_ record: DownloadRecord) -> String {
        var text = amount(record)
        let speed = record.bytesPerSecond
        if record.state == .transferring, speed.isFinite, speed > 0, speed < Double(Int64.max) {
            text += " · \(bytes(Int64(speed)))/s"
        }
        return text
    }
}
#endif
