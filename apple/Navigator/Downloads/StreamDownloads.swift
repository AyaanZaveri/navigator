#if os(iOS)
import NavigatorKit
import SwiftUI

/// The facts that tell one original file from another: name, format,
/// file name and size, in the batch download sheet.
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

/// Downloads from the stream page: its card in download mode and each
/// card's download button share one queue state and one error alert.
@MainActor
@Observable
final class StreamDownloads {
    var preparingID: String?
    var errorMessage: String?

    func record(item: MediaItem, source: JellyfinMediaSource, app: AppModel, downloads: DownloadManager) -> DownloadRecord? {
        downloadRecord(item: item, source: source, app: app, downloads: downloads)
    }

    func start(item: MediaItem, source: JellyfinMediaSource, app: AppModel, downloads: DownloadManager) {
        guard let service = app.service, preparingID == nil,
              record(item: item, source: source, app: app, downloads: downloads) == nil else { return }
        preparingID = source.id
        Task {
            defer { preparingID = nil }
            do {
                let plan = try await service.downloadPlan(for: item, mediaSourceID: source.id)
                try downloads.enqueue(plan)
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }
}

/// A distinct secondary button on the stream page; the stream card itself
/// plays (or, in download mode, downloads) and shows the source size.
struct StreamDownloadAction: View {
    let item: MediaItem
    let source: JellyfinMediaSource
    let downloader: StreamDownloads

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads

    var body: some View {
        if app.service != nil {
            let existing = downloader.record(item: item, source: source, app: app, downloads: downloads)
            let preparing = downloader.preparingID == source.id
            Button {
                downloader.start(item: item, source: source, app: app, downloads: downloads)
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
            .disabled(downloader.preparingID != nil || existing != nil)
            .accessibilityLabel("Download \(source.versionTitle ?? source.name ?? source.resolution ?? "version")")
            .accessibilityValue(preparing ? "Preparing" : existing.map(DownloadDisplay.state) ?? "")
            .accessibilityHint(existing == nil ? "Save this original file" : "Manage this version in Downloads")
            .accessibilityIdentifier("stream-download-\(source.id)")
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
