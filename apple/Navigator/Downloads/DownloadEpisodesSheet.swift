#if os(iOS)
import NavigatorKit
import SwiftUI

struct EpisodeDownloadRequest: Identifiable {
    let series: MediaItem
    let scope: EpisodeDownloadScope
    let account: DownloadAccount

    var id: String { series.id + "-" + title }

    var title: String {
        switch scope {
        case .upcoming(_, let count): count == 1 ? "Next episode" : "Next \(count) episodes"
        case .season(0): "Specials"
        case .season(let number): "Season \(number)"
        case .unwatched: "Unwatched episodes"
        case .all: "All episodes"
        }
    }
}

enum TitleDownloadRequest: Identifiable {
    case single(MediaItem)
    case episodes(EpisodeDownloadRequest)

    var id: String {
        switch self {
        case .single(let item): "item-" + item.id
        case .episodes(let request): "batch-" + request.id
        }
    }
}

/// Downloads several episodes as one release. The viewer chooses a version
/// of the first episode. Navigator matches the same release for the others
/// ("Match selected release") and flags any episode without a close match.
/// The regular download manager owns every transfer once it is queued.
struct DownloadEpisodesSheet: View {
    let request: EpisodeDownloadRequest

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.dismiss) private var dismiss

    @State private var rows: [EpisodeRow] = []
    @State private var reference: JellyfinMediaSource?
    /// The first episode's versions, while the viewer chooses one.
    @State private var referenceChoices: [JellyfinMediaSource] = []
    @State private var skipped = 0
    @State private var candidateCount = 0
    @State private var isLoading = true
    @State private var loadRevision = 0
    @State private var loadError: String?
    @State private var matchTask: Task<Void, Never>?
    @State private var queueTask: Task<Void, Never>?
    @State private var attemptTotal = 0
    @State private var processed = 0
    @State private var path: [String] = []

    private static let parallelLookups = 3

    private var isPreparing: Bool { queueTask != nil }
    private var existingItemIDs: Set<String> {
        Set(downloads.records.filter { $0.account == request.account }.map(\.item.id))
    }
    private var ready: [EpisodeRow] { rows.filter { $0.selected != nil && $0.queue.canStart } }
    private var needsChoice: Int { rows.filter { $0.selection == .needsSelection && $0.queue.canStart }.count }
    private var queued: Int { rows.filter { $0.queue == .queued }.count }
    private var queueSkipped: Int { rows.filter { $0.queue == .skipped }.count }
    private var isMatching: Bool { rows.contains { $0.selection == .loading } }

    var body: some View {
        NavigationStack(path: $path) {
            Group {
                if isLoading {
                    ProgressView("Loading episodes")
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else if let loadError {
                    ContentUnavailableView {
                        Label("Could not load episodes", systemImage: "exclamationmark.circle")
                    } description: {
                        Text(loadError)
                    } actions: {
                        Button("Try again") { loadRevision += 1 }
                            .pillButton(.secondary)
                    }
                } else if candidateCount == 0 {
                    ContentUnavailableView(request.scope == .unwatched ? "No unwatched episodes" : "No episodes available",
                        systemImage: "film", description: Text("There are no playable episodes in this selection."))
                } else if reference == nil, let first = rows.first(where: { $0.selection == .choosingReference }) {
                    EpisodeVersionList(
                        episode: first.episode, sources: referenceChoices, selectedID: nil,
                        footer: "Choose a version. Navigator picks the same release for the other episodes."
                    ) { source in chooseReference(source, for: first.id) }
                } else {
                    review
                }
            }
            .navigationTitle(reference == nil && !referenceChoices.isEmpty ? "Choose a version" : "Download episodes")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(for: String.self) { id in versionChooser(rowID: id) }
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    if isPreparing {
                        Button("Stop") { queueTask?.cancel() }
                    } else {
                        Button("Done") { dismiss() }
                    }
                }
            }
            .task(id: loadRevision) { await load() }
            .onChange(of: app.service?.downloadAccount) {
                if app.service?.downloadAccount != request.account {
                    cancelAll()
                    dismiss()
                }
            }
            .accessibilityIdentifier("download-episodes-picker")
        }
        .interactiveDismissDisabled(isPreparing)
        .onDisappear { cancelAll() }
    }

    // MARK: Review

    private var review: some View {
        Form {
            if !rows.isEmpty {
                Section {
                    ForEach(rows) { row in
                        NavigationLink(value: row.id) {
                            EpisodeRowLabel(row: row)
                        }
                        .disabled(isPreparing || !row.queue.canStart || row.selection == .loading
                                  || row.selection == .unavailable)
                        .accessibilityHint(row.queue.canStart ? "Choose a different version" : "")
                        .accessibilityIdentifier("download-batch-episode-\(row.id)")
                    }
                } header: {
                    ListHeader("\(request.series.name) · \(request.title)")
                } footer: {
                    if let reference {
                        ListFooter("Matched to your selected version, \(reference.summaryLine). Tap an episode to choose a different one.")
                    }
                }
                .groupedRows()
            }

            Section {
                if isPreparing {
                    ProgressView(value: Double(processed), total: Double(max(1, attemptTotal))) {
                        Text("Preparing downloads")
                    } currentValueLabel: {
                        Text("\(processed) of \(attemptTotal) episodes")
                            .monospacedDigit()
                    }
                    .accessibilityIdentifier("download-batch-progress")
                } else if rows.isEmpty {
                    Text("All available episodes are already in Downloads.")
                }
                if !ready.isEmpty {
                    LabeledContent("Total size") {
                        Text(totalSize)
                            .monospacedDigit()
                    }
                }
                if queued > 0 {
                    Label("\(episodeCount(queued)) queued", systemImage: "checkmark.circle")
                }
                if skipped + queueSkipped > 0 {
                    Label("\(episodeCount(skipped + queueSkipped)) already in Downloads", systemImage: "arrow.down.circle")
                }
                if !isPreparing, !ready.isEmpty {
                    Button {
                        begin()
                    } label: {
                        Label(rows.contains { $0.queue.isFailure } ? "Retry \(episodeCount(ready.count))"
                                  : "Download \(episodeCount(ready.count))",
                              systemImage: "arrow.down.circle")
                        .foregroundStyle(Palette.foreground)
                        .navigatorFont(.bodyMedium)
                    }
                    .disabled(isMatching)
                    .accessibilityIdentifier("download-batch-confirm")
                }
            } footer: {
                ListFooter(footer)
            }
            .groupedRows()
        }
        .groupedList()
    }

    private var footer: String {
        if isPreparing {
            return "Stop to cancel preparation of the remaining episodes. Downloads already queued will continue."
        }
        if isMatching { return "Matching the other episodes to your version." }
        if needsChoice > 0 {
            return needsChoice == 1
                ? "1 episode has no close match. Choose a version for it, or Navigator skips it."
                : "\(needsChoice) episodes have no close match. Choose a version for each, or Navigator skips them."
        }
        return "Downloads use Wi-Fi."
    }

    private var totalSize: String {
        let sizes = ready.map { $0.selected?.sizeBytes }
        let total = Int64(sizes.compactMap { $0 }.reduce(0, +))
        let label = total.formatted(.byteCount(style: .file))
        return sizes.contains(nil) ? "At least \(label)" : label
    }

    @ViewBuilder
    private func versionChooser(rowID: String) -> some View {
        if let row = rows.first(where: { $0.id == rowID }) {
            if let sources = row.sources, !sources.isEmpty {
                EpisodeVersionList(episode: row.episode, sources: sources, selectedID: row.selection.sourceID,
                                   footer: "Navigator downloads the version you choose for this episode.") { source in
                    update(rowID) { $0.selection = .chosen(source.id) }
                    path.removeAll()
                }
            } else if row.selection == .failed {
                ContentUnavailableView {
                    Label("Could not load versions", systemImage: "exclamationmark.circle")
                } actions: {
                    Button("Try again") { retry(rowID) }
                        .pillButton(.secondary)
                }
            } else if row.selection == .loading {
                ProgressView("Loading versions")
            } else {
                ContentUnavailableView("No versions available", systemImage: "film",
                    description: Text("Jellyfin did not return an original file for this episode."))
            }
        }
    }

    // MARK: Loading and matching

    private func load() async {
        cancelAll()
        isLoading = true
        loadError = nil
        reference = nil
        referenceChoices = []
        rows = []
        defer { isLoading = false }
        guard let service = app.service, service.downloadAccount == request.account else {
            loadError = "Sign in to Jellyfin and try again."
            return
        }
        do {
            let episodes = try await service.loadEpisodes(seriesID: request.series.id, season: request.scope.seasonNumber)
            try Task.checkCancellation()
            guard app.service?.downloadAccount == request.account else { return }
            candidateCount = request.scope.select(from: episodes).count
            let pending = request.scope.select(from: episodes, excluding: existingItemIDs)
            skipped = candidateCount - pending.count
            rows = pending.map { EpisodeRow(episode: $0) }
            try await loadReference(using: service)
        } catch is CancellationError {
        } catch {
            loadError = "Check your server connection and try again."
        }
    }

    /// Loads the first episode with versions. One version becomes the
    /// reference at once. Several wait for the viewer to choose.
    private func loadReference(using service: JellyfinService) async throws {
        for row in rows {
            let sources = try await service.loadMediaSources(for: row.episode.item).sources
            try Task.checkCancellation()
            guard app.service?.downloadAccount == request.account else { return }
            update(row.id) { $0.sources = sources }
            if sources.isEmpty {
                update(row.id) { $0.selection = .unavailable }
            } else if sources.count == 1 {
                chooseReference(sources[0], for: row.id)
                return
            } else {
                update(row.id) { $0.selection = .choosingReference }
                referenceChoices = sources
                return
            }
        }
    }

    private func chooseReference(_ source: JellyfinMediaSource, for rowID: String) {
        reference = source
        referenceChoices = []
        update(rowID) { $0.selection = .reference(source.id) }
        guard let service = app.service else { return }
        let fingerprint = source.releaseFingerprint
        let pending = rows.filter { $0.selection == .loading }.map(\.episode)
        matchTask = Task { await match(pending, to: fingerprint, using: service) }
    }

    private func retry(_ rowID: String) {
        guard let service = app.service, let reference,
              let episode = rows.first(where: { $0.id == rowID })?.episode else { return }
        update(rowID) { $0.selection = .loading }
        let fingerprint = reference.releaseFingerprint
        Task { await match([episode], to: fingerprint, using: service) }
    }

    /// Loads versions a few episodes at a time and matches each to the
    /// reference, never to the previous episode, so choices cannot drift.
    private func match(_ episodes: [SeriesEpisode], to reference: ReleaseFingerprint, using service: JellyfinService) async {
        await withTaskGroup(of: (String, [JellyfinMediaSource]?).self) { group in
            var next = episodes.makeIterator()
            for _ in 0..<Self.parallelLookups {
                guard let episode = next.next() else { break }
                group.addTask { await Self.versions(of: episode, using: service) }
            }
            while let result = await group.next() {
                let (id, sources) = result
                guard !Task.isCancelled, app.service?.downloadAccount == request.account else {
                    group.cancelAll()
                    return
                }
                update(id) { row in
                    row.sources = sources
                    guard let sources else { row.selection = .failed; return }
                    guard !sources.isEmpty else { row.selection = .unavailable; return }
                    let result = ReleaseMatcher.match(reference, in: sources.map(\.releaseFingerprint))
                    row.selection = result.sourceID.map(EpisodeRow.Selection.matched) ?? .needsSelection
                }
                if let episode = next.next() {
                    group.addTask { await Self.versions(of: episode, using: service) }
                }
            }
        }
    }

    private nonisolated static func versions(of episode: SeriesEpisode, using service: JellyfinService) async
        -> (String, [JellyfinMediaSource]?) {
        (episode.id, try? await service.loadMediaSources(for: episode.item).sources)
    }

    // MARK: Queueing

    private func begin() {
        guard queueTask == nil, !ready.isEmpty,
              let service = app.service, service.downloadAccount == request.account else { return }
        let batch = ready.compactMap { row in row.selected.map { (row.id, row.episode.item, $0.id) } }
        attemptTotal = batch.count
        processed = 0
        queueTask = Task {
            defer { queueTask = nil }
            for (rowID, item, sourceID) in batch {
                guard !Task.isCancelled, app.service?.downloadAccount == request.account else { return }
                let stop = await enqueue(rowID: rowID, item: item, sourceID: sourceID, using: service)
                processed += 1
                if stop { return }
            }
        }
    }

    /// Returns true when the rest of the batch cannot succeed either.
    private func enqueue(rowID: String, item: MediaItem, sourceID: String, using service: JellyfinService) async -> Bool {
        if existingItemIDs.contains(item.id) {
            update(rowID) { $0.queue = .skipped }
            return false
        }
        do {
            let plan = try await service.downloadPlan(for: item, mediaSourceID: sourceID)
            try Task.checkCancellation()
            guard app.service?.downloadAccount == request.account else { return true }
            // Another screen may have started a download while the plan was
            // resolving. Skip any version of this episode.
            if existingItemIDs.contains(item.id) {
                update(rowID) { $0.queue = .skipped }
            } else {
                try downloads.enqueue(plan)
                update(rowID) { $0.queue = .queued }
            }
            return false
        } catch is CancellationError {
            return true
        } catch {
            if error as? DownloadError == .alreadyDownloaded {
                update(rowID) { $0.queue = .skipped }
                return false
            }
            update(rowID) { $0.queue = .failed(failureReason(error)) }
            if let error = error as? DownloadError {
                return [.insufficientSpace, .unavailableStorage, .accountMismatch].contains(error)
            }
            return false
        }
    }

    private func failureReason(_ error: Error) -> String {
        if let error = error as? DownloadError { return error.localizedDescription }
        if let error = error as? DownloadResolutionError { return error.localizedDescription }
        return "Check your server connection and try again."
    }

    // MARK: Helpers

    private func update(_ rowID: String, _ change: (inout EpisodeRow) -> Void) {
        guard let index = rows.firstIndex(where: { $0.id == rowID }) else { return }
        change(&rows[index])
    }

    private func cancelAll() {
        matchTask?.cancel()
        matchTask = nil
        queueTask?.cancel()
    }

    private func episodeCount(_ count: Int) -> String {
        count == 1 ? "1 episode" : "\(count) episodes"
    }
}

/// One episode in the batch, with its versions and the one to download.
struct EpisodeRow: Identifiable {
    enum Selection: Equatable {
        case loading
        case choosingReference
        /// The version the viewer chose for the first episode.
        case reference(String)
        case matched(String)
        /// The viewer changed the match.
        case chosen(String)
        case needsSelection
        case unavailable
        case failed

        var sourceID: String? {
            switch self {
            case .reference(let id), .matched(let id), .chosen(let id): id
            default: nil
            }
        }
    }

    enum Queue: Equatable {
        case pending
        case queued
        case skipped
        case failed(String)

        var canStart: Bool {
            switch self {
            case .pending, .failed: true
            case .queued, .skipped: false
            }
        }

        var isFailure: Bool {
            if case .failed = self { return true }
            return false
        }
    }

    let episode: SeriesEpisode
    var sources: [JellyfinMediaSource]?
    var selection: Selection = .loading
    var queue: Queue = .pending

    var id: String { episode.id }
    var selected: JellyfinMediaSource? {
        guard let id = selection.sourceID else { return nil }
        return sources?.first { $0.id == id }
    }
}

private struct EpisodeRowLabel: View {
    let row: EpisodeRow

    var body: some View {
        HStack(spacing: Spacing.m) {
            VStack(alignment: .leading, spacing: Spacing.xs) {
                Text("\(row.episode.coordinates.code) · \(row.episode.item.name)")
                    .navigatorFont(.bodyMedium)
                    .foregroundStyle(Palette.foreground)
                if let source = row.selected {
                    Text(source.summaryLine)
                        .navigatorFont(.caption)
                        .foregroundStyle(Palette.mutedForeground)
                    Text(source.sizeLabel ?? "Size unknown")
                        .navigatorFont(.footnote)
                        .monospacedDigit()
                        .foregroundStyle(Palette.mutedForeground)
                }
                if let status {
                    Label(status.text, systemImage: status.symbol)
                        .navigatorFont(.caption)
                        .foregroundStyle(status.prominent ? Palette.foreground : Palette.mutedForeground)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            if row.selection == .loading {
                ProgressView()
                    .accessibilityHidden(true)
            }
        }
        .frame(minHeight: ControlMetrics.minHeight)
        .accessibilityElement(children: .combine)
        .accessibilityValue(row.selection == .loading ? "Matching" : "")
    }

    /// Matched episodes show no status: matching stays out of the way.
    private var status: (text: String, symbol: String, prominent: Bool)? {
        switch row.queue {
        case .queued: return ("Queued", "checkmark.circle", false)
        case .skipped: return ("Already in Downloads", "arrow.down.circle", false)
        case .failed(let reason): return (reason, "exclamationmark.circle", true)
        case .pending: break
        }
        switch row.selection {
        case .reference, .chosen: return ("Chosen by you", "hand.tap", false)
        case .needsSelection: return ("Choose a version", "exclamationmark.circle", true)
        case .unavailable: return ("No versions available", "minus.circle", false)
        case .failed: return ("Could not load versions", "exclamationmark.circle", true)
        case .loading, .choosingReference, .matched: return nil
        }
    }
}

/// The versions of one episode, as a list to choose from.
private struct EpisodeVersionList: View {
    let episode: SeriesEpisode
    let sources: [JellyfinMediaSource]
    let selectedID: String?
    let footer: String
    let pick: (JellyfinMediaSource) -> Void

    var body: some View {
        Form {
            Section {
                ForEach(sources) { source in
                    Button {
                        pick(source)
                    } label: {
                        HStack(spacing: Spacing.m) {
                            DownloadSourceDetails(source: source)
                            if source.id == selectedID {
                                Image(systemName: "checkmark")
                                    .font(.system(size: 17, weight: .semibold))
                                    .foregroundStyle(Palette.foreground)
                                    .accessibilityHidden(true)
                            }
                        }
                        .frame(minHeight: ControlMetrics.minHeight)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(source.id == selectedID ? .isSelected : [])
                    .accessibilityIdentifier("download-batch-version-\(source.id)")
                }
            } header: {
                ListHeader("\(episode.coordinates.code) · \(episode.item.name)")
            } footer: {
                ListFooter(footer)
            }
            .groupedRows()
        }
        .groupedList()
    }
}

extension JellyfinMediaSource {
    /// "2160p · WEB-DL · HEVC · DV", or the version name.
    var summaryLine: String {
        let parts = [resolution, source, videoCodec, dynamicRange].compactMap { $0?.nonEmpty }
        return parts.isEmpty ? versionTitle ?? name ?? "Original file" : parts.joined(separator: " · ")
    }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }
}
#endif
