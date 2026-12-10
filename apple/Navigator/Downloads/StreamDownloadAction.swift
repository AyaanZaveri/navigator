#if os(iOS)
import NavigatorKit
import SwiftUI

/// The download control beside each stream card. On the play page the card
/// itself stays a Play button and this ring saves that exact version. On
/// the download page the card and the ring do the same thing: `action`.
struct StreamDownloadAction: View {
    let item: MediaItem
    let source: JellyfinMediaSource
    /// Replaces the ring's own download, as the download page does.
    var action: (() -> Void)?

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
                if let action {
                    action()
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
