#if os(iOS)
import NavigatorKit
import SwiftUI

/// Opens when a title has several original files. Each row names the
/// version in one clean line and its size. Choosing one starts it and
/// closes the list; the Download pill on the title page then shows the
/// progress.
struct DownloadVersionSheet: View {
    let item: MediaItem
    /// The versions the title page already loaded. Nil loads them here.
    var selection: StreamSelection?

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(HapticsService.self) private var haptics
    @Environment(\.dismiss) private var dismiss

    @State private var loaded: StreamSelection?
    @State private var loadRevision = 0
    @State private var preparingID: String?
    @State private var loadError: String?
    @State private var downloadError: String?

    private var sources: [JellyfinMediaSource]? { (loaded ?? selection)?.sources }

    var body: some View {
        NavigationStack {
            Group {
                if let loadError {
                    ContentUnavailableView {
                        Label("Could not load versions", systemImage: "exclamationmark.circle")
                    } description: {
                        Text(loadError)
                    } actions: {
                        Button("Try again") { loadRevision += 1 }
                            .pillButton(.secondary)
                    }
                } else if let sources, !sources.isEmpty {
                    Form {
                        Section {
                            ForEach(sources) { source in
                                version(source)
                            }
                        } footer: {
                            ListFooter("Saves the original file to watch offline. Downloads use Wi-Fi.")
                        }
                        .groupedRows()
                    }
                    .groupedList()
                } else if sources != nil {
                    ContentUnavailableView("No versions available", systemImage: "film",
                        description: Text("Jellyfin did not return an original file for this item."))
                } else {
                    ShimmerText(text: "Finding versions")
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(Palette.groupedBackground)
                }
            }
            .navigationTitle("Choose a version")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
            .task(id: loadRevision) {
                if selection == nil || loadRevision > 0 { await load() }
            }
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
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func version(_ source: JellyfinMediaSource) -> some View {
        let existing = downloadRecord(item: item, source: source, app: app, downloads: downloads)
        let phase = DownloadPhase(existing, preparing: preparingID == source.id)
        let heading = source.resolution ?? source.source ?? source.versionTitle ?? source.name ?? "Original file"
        let parts = source.versionSummary.parts(badgeLimit: 3).filter { $0 != heading }
        return Button {
            prepare(source)
        } label: {
            HStack(spacing: Spacing.m) {
                VStack(alignment: .leading, spacing: 2) {
                    HStack(alignment: .firstTextBaseline, spacing: Spacing.s) {
                        Text(heading)
                            .navigatorFont(.bodyMedium)
                            .foregroundStyle(Palette.foreground)
                        Spacer(minLength: 0)
                        Text(source.sizeLabel ?? "Size unknown")
                            .navigatorFont(TypeRole.metadata.face(.semibold))
                            .monospacedDigit()
                            .foregroundStyle(Palette.foreground)
                    }
                    if !parts.isEmpty {
                        Text(parts.joined(separator: " · "))
                            .navigatorFont(.footnote)
                            .foregroundStyle(Palette.mutedForeground)
                    }
                    if existing != nil {
                        DownloadStatusText(phase: phase, text: phase == .ready ? "On this device" : nil)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                DownloadRing(phase: phase, diameter: 28)
            }
            .frame(minHeight: ControlMetrics.minHeight)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(existing != nil || preparingID != nil)
        .accessibilityElement(children: .combine)
        .accessibilityValue(existing == nil ? "" : phase.spokenValue)
        .accessibilityHint(existing == nil ? "Downloads this version" : "Manage this version in Downloads")
        .accessibilityIdentifier("download-version-\(source.id)")
    }

    private func load() async {
        guard let service = app.service else {
            loadError = "Sign in to Jellyfin and try again."
            return
        }
        loadError = nil
        do {
            let result = try await service.loadMediaSources(for: item)
            guard !Task.isCancelled else { return }
            loaded = result
        } catch is CancellationError {
        } catch {
            loadError = "Check your server connection and try again."
        }
    }

    private func prepare(_ source: JellyfinMediaSource) {
        guard let service = app.service, preparingID == nil else { return }
        preparingID = source.id
        haptics.play(.impact)
        Task {
            defer { preparingID = nil }
            do {
                try await downloads.start(item, sourceID: source.id, service: service)
                dismiss()
            } catch {
                downloadError = error.localizedDescription
            }
        }
    }
}

/// The download control beside each stream card. The card itself stays a
/// Play button; this ring saves that exact version and shows its progress.
struct StreamDownloadAction: View {
    let item: MediaItem
    let source: JellyfinMediaSource

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics

    @State private var preparing = false
    @State private var errorMessage: String?

    var body: some View {
        if let service = app.service {
            let existing = downloadRecord(item: item, source: source, app: app, downloads: downloads)
            let phase = DownloadPhase(existing, preparing: preparing)
            Button {
                if existing != nil {
                    router.tab = .downloads
                    return
                }
                guard !preparing else { return }
                preparing = true
                haptics.play(.impact)
                Task {
                    defer { preparing = false }
                    do {
                        try await downloads.start(item, sourceID: source.id, service: service)
                    } catch {
                        errorMessage = error.localizedDescription
                    }
                }
            } label: {
                DownloadRing(phase: phase, diameter: ControlMetrics.iconSize + 2)
            }
            .glassIconButton()
            .disabled(preparing)
            .accessibilityLabel(existing == nil
                ? "Download \(source.resolution ?? source.versionTitle ?? source.name ?? "version")"
                : "Show in Downloads")
            .accessibilityValue(phase == .none ? "" : phase.spokenValue)
            .accessibilityHint(existing == nil ? "Saves this original file" : "")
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
    downloads.records(for: app.downloadAccount).first {
        $0.item.id == item.id && $0.mediaSourceID == source.id
    }
}
#endif
