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

/// Confirms the episode count before preparing each default original file.
/// The regular download manager owns every transfer once it is queued.
struct DownloadEpisodesSheet: View {
    let request: EpisodeDownloadRequest

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.dismiss) private var dismiss

    @State private var remaining: [SeriesEpisode] = []
    @State private var failures: [Failure] = []
    @State private var queued = 0
    @State private var skipped = 0
    @State private var candidateCount = 0
    @State private var isLoading = true
    @State private var loadRevision = 0
    @State private var loadError: String?
    @State private var queueTask: Task<Void, Never>?
    @State private var attemptTotal = 0
    @State private var processed = 0

    private struct Failure: Identifiable {
        let episode: SeriesEpisode
        let reason: String
        var id: String { episode.id }
    }

    private var isPreparing: Bool { queueTask != nil }
    private var pendingCount: Int { remaining.count + failures.count }
    private var existingItemIDs: Set<String> {
        Set(downloads.records.filter { $0.account == request.account }.map(\.item.id))
    }

    var body: some View {
        NavigationStack {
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
                } else {
                    confirmation
                }
            }
            .navigationTitle("Download episodes")
            .navigationBarTitleDisplayMode(.inline)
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
                    queueTask?.cancel()
                    dismiss()
                }
            }
            .accessibilityIdentifier("download-episodes-picker")
        }
        .interactiveDismissDisabled(isPreparing)
        .onDisappear { queueTask?.cancel() }
    }

    private var confirmation: some View {
        Form {
            Section {
                if isPreparing {
                    ProgressView(value: Double(processed), total: Double(max(1, attemptTotal))) {
                        Text("Preparing downloads")
                    } currentValueLabel: {
                        Text("\(processed) of \(attemptTotal) episodes")
                            .monospacedDigit()
                    }
                    .accessibilityIdentifier("download-batch-progress")
                } else if pendingCount == 0, queued == 0 {
                    Text("All available episodes are already in Downloads.")
                }
                if queued > 0 {
                    Label("\(episodeCount(queued)) queued", systemImage: "checkmark.circle")
                }
                if skipped > 0 {
                    Label("\(episodeCount(skipped)) already in Downloads", systemImage: "arrow.down.circle")
                }
                if !isPreparing, pendingCount > 0 {
                    Button {
                        begin()
                    } label: {
                        Label(failures.isEmpty ? "Download \(episodeCount(pendingCount))" : "Retry \(episodeCount(pendingCount))",
                              systemImage: "arrow.down.circle")
                        .foregroundStyle(Palette.foreground)
                        .navigatorFont(.bodyMedium)
                    }
                    .accessibilityIdentifier("download-batch-confirm")
                }
            } header: {
                ListHeader("\(request.series.name) · \(request.title)")
            } footer: {
                ListFooter(isPreparing
                           ? "Stop to cancel preparation of the remaining episodes. Downloads already queued will continue."
                           : "Navigator uses the server's default original file for each episode. File sizes vary. Downloads use Wi-Fi.")
            }
            .groupedRows()

            if !failures.isEmpty {
                Section {
                    ForEach(failures) { failure in
                        VStack(alignment: .leading, spacing: Spacing.xs) {
                            Text("\(failure.episode.coordinates.code) · \(failure.episode.item.name)")
                                .navigatorFont(.bodyMedium)
                                .foregroundStyle(Palette.foreground)
                            Text(failure.reason)
                                .navigatorFont(.caption)
                                .foregroundStyle(Palette.mutedForeground)
                        }
                    }
                } header: {
                    ListHeader("Could not queue")
                } footer: {
                    ListFooter("Check the errors and try again. Already queued episodes will not be downloaded twice.")
                }
                .groupedRows()
            }
        }
        .groupedList()
    }

    private func episodeCount(_ count: Int) -> String {
        count == 1 ? "1 episode" : "\(count) episodes"
    }

    private func load() async {
        isLoading = true
        loadError = nil
        defer { isLoading = false }
        guard let service = app.service, service.downloadAccount == request.account else {
            loadError = "Sign in to Jellyfin and try again."
            return
        }
        do {
            let episodes = try await service.loadEpisodes(seriesID: request.series.id, season: request.scope.seasonNumber)
            try Task.checkCancellation()
            guard app.service?.downloadAccount == request.account else { return }
            let selected = request.scope.select(from: episodes)
            candidateCount = selected.count
            remaining = request.scope.select(from: selected, excluding: existingItemIDs)
            skipped = candidateCount - remaining.count
        } catch is CancellationError {
        } catch {
            loadError = "Check your server connection and try again."
        }
    }

    private func begin() {
        guard queueTask == nil, pendingCount > 0,
              let service = app.service, service.downloadAccount == request.account else { return }
        remaining = (failures.map(\.episode) + remaining).sorted { $0.coordinates < $1.coordinates }
        failures = []
        attemptTotal = remaining.count
        processed = 0
        queueTask = Task {
            defer { queueTask = nil }
            await prepare(using: service)
        }
    }

    private func prepare(using service: JellyfinService) async {
        while let episode = remaining.first {
            guard !Task.isCancelled, app.service?.downloadAccount == request.account else { return }
            do {
                if existingItemIDs.contains(episode.id) {
                    skipped += 1
                } else {
                    let plan = try await service.downloadPlan(for: episode.item)
                    try Task.checkCancellation()
                    guard app.service?.downloadAccount == request.account else { return }
                    // Another screen may have started a download while the
                    // plan was resolving. Skip any version of this episode.
                    if existingItemIDs.contains(episode.id) {
                        skipped += 1
                    } else {
                        try downloads.enqueue(plan)
                        queued += 1
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled, app.service?.downloadAccount == request.account else { return }
                if error as? DownloadError == .alreadyDownloaded {
                    skipped += 1
                } else {
                    failures.append(Failure(episode: episode, reason: failureReason(error)))
                }
                if let error = error as? DownloadError,
                   [.insufficientSpace, .unavailableStorage, .accountMismatch].contains(error) {
                    remaining.removeFirst()
                    processed += 1
                    return
                }
            }
            remaining.removeFirst()
            processed += 1
        }
    }

    private func failureReason(_ error: Error) -> String {
        if let error = error as? DownloadError { return error.localizedDescription }
        if let error = error as? DownloadResolutionError { return error.localizedDescription }
        return "Check your server connection and try again."
    }
}
#endif
