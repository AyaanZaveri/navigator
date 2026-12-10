#if os(iOS)
import NavigatorKit
import SwiftUI

/// The local library does not query Jellyfin to list or play saved files.
/// Separate unfinished transfers from files that are ready to watch.
struct DownloadsScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(PlaybackController.self) private var playback
    @Environment(AppRouter.self) private var router
    @Environment(\.horizontalSizeClass) private var sizeClass

    @State private var showsSignIn = false
    @State private var removal: DownloadRecord?
    @State private var resuming: Set<UUID> = []
    @State private var errorMessage: String?

    private var records: [DownloadRecord] {
        guard let session = app.service?.session else { return [] }
        let account = DownloadAccount(server: session.server, userID: session.userID)
        // Activation can follow the account change by one UI update.
        return downloads.records.filter { $0.account == account }
    }

    var body: some View {
        let saved = records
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
                Form {
                    let ready = saved.filter { $0.state == .ready }
                    let unfinished = saved.filter { $0.state != .ready }
                    if !unfinished.isEmpty {
                        Section {
                            ForEach(unfinished) { record in
                                row(record)
                            }
                        } header: {
                            ListHeader("In progress")
                        } footer: {
                            ListFooter("Downloads use Wi-Fi and pause on a low data connection.")
                        }
                        .groupedRows()
                    }
                    if !ready.isEmpty {
                        Section {
                            ForEach(ready) { record in
                                row(record)
                            }
                        } header: {
                            ListHeader("Available offline")
                        } footer: {
                            ListFooter("\(DownloadDisplay.bytes(sizeOf(ready))) on this device")
                        }
                        .groupedRows()
                    }
                }
                .groupedList()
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
        .confirmationDialog("Remove download?", isPresented: Binding(
            get: { removal != nil },
            set: { if !$0 { removal = nil } }
        ), titleVisibility: .visible, presenting: removal) { record in
            Button("Remove download", role: .destructive) {
                downloads.remove(record.id)
                removal = nil
                if downloads.records.contains(where: { $0.id == record.id }) {
                    errorMessage = "Could not remove this download. Try again."
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { record in
            Text("Remove the local file for \(record.item.name) from this device? You can download it again later.")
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

    private func row(_ record: DownloadRecord) -> some View {
        DownloadRow(
            record: record,
            artwork: downloads.artworkURL(for: record.id),
            resuming: resuming.contains(record.id),
            canResume: downloads.canResume(record.id),
            play: { play(record) },
            pause: { downloads.pause(record.id) },
            resume: { resume(record) },
            remove: { removal = record }
        )
    }

    private func sizeOf(_ records: [DownloadRecord]) -> Int64 {
        records.reduce(0) { total, record in
            let (sum, overflow) = total.addingReportingOverflow(max(0, record.receivedBytes))
            return overflow ? Int64.max : sum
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
        Task {
            defer { resuming.remove(record.id) }
            do {
                let request = try await service.downloadRequest(for: record)
                try downloads.resume(record.id, request: request)
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }
}

/// Each row updates with its own transfer values. The artwork and controls
/// use stable dimensions; the text grows vertically with Dynamic Type.
private struct DownloadRow: View {
    let record: DownloadRecord
    let artwork: URL?
    let resuming: Bool
    let canResume: Bool
    let play: () -> Void
    let pause: () -> Void
    let resume: () -> Void
    let remove: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.s) {
            HStack(alignment: .top, spacing: Spacing.m) {
                ArtworkImage(url: artwork, reveal: false, identity: record.id.uuidString)
                    .frame(width: 48, height: 72)
                    .clipShape(RoundedRectangle(cornerRadius: Radius.medium))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: Spacing.xs) {
                    Text(record.item.name)
                        .navigatorFont(.bodyMedium)
                        .foregroundStyle(Palette.foreground)
                        .fixedSize(horizontal: false, vertical: true)
                    if let episode = episodeLine {
                        Text(episode)
                            .navigatorFont(.caption)
                            .foregroundStyle(Palette.mutedForeground)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let version = record.versionTitle, !version.isEmpty, version != record.item.name {
                        Text(version)
                            .navigatorFont(.caption)
                            .foregroundStyle(Palette.mutedForeground)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let line = record.technicalLine ?? record.container?.uppercased(), !line.isEmpty {
                        Text(line)
                            .navigatorFont(.footnote)
                            .foregroundStyle(Palette.mutedForeground)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    status
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .combine)
                if !dynamicTypeSize.isAccessibilitySize {
                    controls
                }
            }
            if dynamicTypeSize.isAccessibilitySize {
                controls
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
            if record.state != .ready {
                transferProgress
            }
            if record.state == .failed, let error = record.errorMessage {
                Text(error)
                    .navigatorFont(.footnote)
                    .foregroundStyle(Palette.destructive)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.vertical, Spacing.xs)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("download-row-\(record.id.uuidString)")
    }

    private var episodeLine: String? {
        guard record.item.kind == .episode else { return nil }
        let parts = [record.item.seriesName, record.item.episodeCode].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private var status: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(DownloadDisplay.state(record))
                .navigatorFont(.caption)
                .foregroundStyle(Palette.foreground)
            Text(DownloadDisplay.detail(record))
                .navigatorFont(.footnote)
                .monospacedDigit()
                .foregroundStyle(Palette.mutedForeground)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    @ViewBuilder
    private var transferProgress: some View {
        if let fraction = DownloadDisplay.fraction(record) {
            ProgressView(value: fraction)
                .tint(Palette.primary)
                .accessibilityLabel("Download progress")
                .accessibilityValue(fraction.formatted(.percent.precision(.fractionLength(0))))
        } else if record.state == .transferring {
            ProgressView()
                .controlSize(.small)
                .tint(Palette.primary)
                .accessibilityLabel("Downloading, total size unknown")
        }
    }

    private var controls: some View {
        HStack(spacing: 0) {
            switch record.state {
            case .ready:
                action(record.isPlayed || record.positionSeconds == 0 ? "Play offline" : "Resume offline",
                       symbol: "play.fill", perform: play)
            case .transferring, .queued:
                action("Pause download", symbol: "pause.fill", perform: pause)
            case .waiting where !canResume:
                action("Pause download", symbol: "pause.fill", perform: pause)
            case .paused, .failed, .waiting:
                if resuming {
                    ProgressView()
                        .frame(width: ControlMetrics.minHeight, height: ControlMetrics.minHeight)
                        .accessibilityLabel("Preparing download")
                } else {
                    action(record.state == .failed ? "Retry download" : "Resume download",
                           symbol: record.state == .failed ? "arrow.clockwise" : "arrow.down.circle",
                           perform: resume)
                }
            }
            action("Remove download", symbol: "trash", perform: remove)
        }
    }

    private func action(_ title: String, symbol: String, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            Image(systemName: symbol)
                .font(.system(size: 20, weight: .medium))
                .frame(width: ControlMetrics.minHeight, height: ControlMetrics.minHeight)
                .contentShape(Rectangle())
                .foregroundStyle(Palette.foreground)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
        .accessibilityHint(record.item.name)
    }
}

enum DownloadDisplay {
    static func state(_ record: DownloadRecord) -> String {
        switch record.state {
        case .queued: "Queued"
        case .transferring: "Downloading"
        case .paused: "Paused"
        case .waiting: "Waiting for connection"
        case .failed: "Download failed"
        case .ready: "Downloaded"
        }
    }

    static func fraction(_ record: DownloadRecord) -> Double? {
        guard let expected = record.expectedBytes, expected > 0 else { return nil }
        return min(1, max(0, Double(record.receivedBytes) / Double(expected)))
    }

    static func bytes(_ value: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: max(0, value), countStyle: .file)
    }

    static func detail(_ record: DownloadRecord) -> String {
        if record.state == .ready {
            let size = bytes(record.receivedBytes)
            if record.isPlayed { return size + " · Watched" }
            if let duration = record.durationSeconds, record.positionSeconds > 0, duration > record.positionSeconds {
                return size + " · " + TimeLeftLabel(seconds: duration - record.positionSeconds).label
            }
            return size
        }
        var text = bytes(record.receivedBytes)
        if let expected = record.expectedBytes, expected > 0 {
            text += " of \(bytes(expected))"
        }
        let speed = record.bytesPerSecond
        if record.state == .transferring, speed.isFinite, speed > 0, speed < Double(Int64.max) {
            text += " · \(bytes(Int64(speed)))/s"
        }
        return text
    }
}
#endif
