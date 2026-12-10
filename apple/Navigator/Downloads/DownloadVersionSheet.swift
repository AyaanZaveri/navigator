#if os(iOS)
import NavigatorKit
import SwiftUI

/// A title can have several original files. Show the exact version and size
/// before enqueueing, including when there is only one file.
struct DownloadVersionSheet: View {
    let item: MediaItem

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.dismiss) private var dismiss

    @State private var selection: StreamSelection?
    @State private var isLoading = true
    @State private var loadRevision = 0
    @State private var preparingID: String?
    @State private var loadError: String?
    @State private var downloadError: String?

    var body: some View {
        NavigationStack {
            Group {
                if isLoading {
                    ProgressView("Loading versions")
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else if let loadError {
                    ContentUnavailableView {
                        Label("Could not load versions", systemImage: "exclamationmark.circle")
                    } description: {
                        Text(loadError)
                    } actions: {
                        Button("Try again") { loadRevision += 1 }
                            .pillButton(.secondary)
                    }
                } else if let selection, !selection.sources.isEmpty {
                    Form {
                        Section {
                            ForEach(selection.sources) { source in
                                version(source)
                            }
                        } header: {
                            ListHeader(item.name)
                        } footer: {
                            ListFooter("Save an original file for offline viewing. Downloads use Wi-Fi. Manage your files in Downloads.")
                        }
                        .groupedRows()
                    }
                    .groupedList()
                } else {
                    ContentUnavailableView("No versions available", systemImage: "film",
                        description: Text("Jellyfin did not return an original file for this item."))
                }
            }
            .navigationTitle("Download")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .task(id: loadRevision) { await load() }
            .alert("Could not download", isPresented: Binding(
                get: { downloadError != nil },
                set: { if !$0 { downloadError = nil } }
            )) {
                Button("OK", role: .cancel) { downloadError = nil }
            } message: {
                Text(downloadError ?? "")
            }
            .accessibilityIdentifier("download-version-picker")
        }
    }

    private func version(_ source: JellyfinMediaSource) -> some View {
        let existing = downloadRecord(item: item, source: source, app: app, downloads: downloads)
        return Button {
            prepare(source)
        } label: {
            HStack(spacing: Spacing.m) {
                DownloadSourceDetails(source: source, state: existing.map(DownloadDisplay.state))
                if preparingID == source.id {
                    ProgressView()
                        .accessibilityHidden(true)
                } else {
                    Image(systemName: existing.map(downloadSymbol) ?? "arrow.down.circle")
                        .font(.system(size: 22, weight: .medium))
                        .foregroundStyle(Palette.foreground)
                        .accessibilityHidden(true)
                }
            }
            .frame(minHeight: ControlMetrics.minHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(existing != nil || preparingID != nil)
        .accessibilityHint(existing == nil ? "Download this version" : "Manage this version in Downloads")
        .accessibilityIdentifier("download-version-\(source.id)")
    }

    private func load() async {
        guard let service = app.service else {
            loadError = "Sign in to Jellyfin and try again."
            isLoading = false
            return
        }
        isLoading = true
        loadError = nil
        defer { isLoading = false }
        do {
            let result = try await service.loadMediaSources(for: item)
            guard !Task.isCancelled else { return }
            selection = result
        } catch is CancellationError {
        } catch {
            loadError = "Check your server connection and try again."
        }
    }

    private func prepare(_ source: JellyfinMediaSource) {
        guard let service = app.service, preparingID == nil else { return }
        preparingID = source.id
        Task {
            defer { preparingID = nil }
            do {
                let plan = try await service.downloadPlan(for: item, mediaSourceID: source.id)
                try downloads.enqueue(plan)
            } catch {
                downloadError = error.localizedDescription
            }
        }
    }
}

/// The facts that tell one original file from another: name, format,
/// file name and size. Shared by the single and batch download sheets.
struct DownloadSourceDetails: View {
    let source: JellyfinMediaSource
    var state: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            Text(source.versionTitle ?? source.name ?? source.resolution ?? source.container?.uppercased() ?? "Original file")
                .foregroundStyle(Palette.foreground)
                .navigatorFont(.bodyMedium)
            if let details = source.technicalLine, !details.isEmpty {
                Text(details)
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
            }
            if let filename = source.filename, !filename.isEmpty, filename != source.name {
                Text(filename)
                    .navigatorFont(.footnote)
                    .foregroundStyle(Palette.mutedForeground)
            }
            Text(source.sizeLabel ?? "Size unknown")
                .navigatorFont(.footnote)
                .monospacedDigit()
                .foregroundStyle(Palette.mutedForeground)
            if let state {
                Text(state)
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.foreground)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A distinct secondary button on the stream page; the stream card itself
/// remains a Play button and shows the source size.
struct StreamDownloadAction: View {
    let item: MediaItem
    let source: JellyfinMediaSource

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads

    @State private var preparing = false
    @State private var errorMessage: String?

    var body: some View {
        if let service = app.service {
            let existing = downloadRecord(item: item, source: source, app: app, downloads: downloads)
            Button {
                guard !preparing, existing == nil else { return }
                preparing = true
                Task {
                    defer { preparing = false }
                    do {
                        let plan = try await service.downloadPlan(for: item, mediaSourceID: source.id)
                        try downloads.enqueue(plan)
                    } catch {
                        errorMessage = error.localizedDescription
                    }
                }
            } label: {
                Group {
                    if preparing {
                        ProgressView()
                    } else {
                        Image(systemName: existing.map(downloadSymbol) ?? "arrow.down.circle")
                            .font(.system(size: ControlMetrics.iconSize, weight: .medium))
                    }
                }
                .frame(width: ControlMetrics.iconSize, height: ControlMetrics.iconSize)
            }
            .glassIconButton()
            .disabled(preparing || existing != nil)
            .accessibilityLabel("Download \(source.versionTitle ?? source.name ?? source.resolution ?? "version")")
            .accessibilityValue(preparing ? "Preparing" : existing.map(DownloadDisplay.state) ?? "")
            .accessibilityHint(existing == nil ? "Save this original file" : "Manage this version in Downloads")
            .accessibilityIdentifier("stream-download-\(source.id)")
            .alert("Could not download", isPresented: Binding(
                get: { errorMessage != nil },
                set: { if !$0 { errorMessage = nil } }
            )) {
                Button("OK", role: .cancel) { errorMessage = nil }
            } message: {
                Text(errorMessage ?? "")
            }
        }
    }
}

@MainActor
private func downloadRecord(
    item: MediaItem,
    source: JellyfinMediaSource,
    app: AppModel,
    downloads: DownloadManager
) -> DownloadRecord? {
    guard let session = app.service?.session else { return nil }
    let account = DownloadAccount(server: session.server, userID: session.userID)
    return downloads.records.first {
        $0.account == account && $0.item.id == item.id && $0.mediaSourceID == source.id
    }
}

private func downloadSymbol(_ record: DownloadRecord) -> String {
    switch record.state {
    case .ready: "checkmark.circle"
    case .paused: "pause.circle"
    case .failed: "exclamationmark.circle"
    case .queued, .waiting, .transferring: "clock"
    }
}
#endif
