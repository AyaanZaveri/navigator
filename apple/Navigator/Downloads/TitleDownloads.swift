#if os(iOS)
import NavigatorKit
import SwiftUI

/// A version list to show when a title has several files.
struct DownloadVersionChoice: Identifiable {
    let item: MediaItem
    let selection: StreamSelection
    var id: String { item.id }
}

/// Download state that belongs to one title page: which items are being
/// prepared, the version list to show, and the last error. The saved
/// records themselves live in `DownloadManager`.
@MainActor
@Observable
final class TitleDownloadState {
    private(set) var preparing: Set<String> = []
    var versionChoice: DownloadVersionChoice?
    var errorMessage: String?

    /// The phase a control for `itemID` shows.
    func phase(for itemID: String, account: DownloadAccount?, downloads: DownloadManager) -> DownloadPhase {
        DownloadPhase(downloads.record(forItem: itemID, account: account), preparing: preparing.contains(itemID))
    }

    /// Starts a download. One version starts at once; several open the
    /// version list.
    func download(_ item: MediaItem, service: JellyfinService, downloads: DownloadManager, haptics: HapticsService) {
        guard preparing.insert(item.id).inserted else { return }
        haptics.play(.impact)
        Task {
            defer { preparing.remove(item.id) }
            do {
                let selection = try await service.loadMediaSources(for: item)
                if selection.sources.count > 1 {
                    versionChoice = DownloadVersionChoice(item: item, selection: selection)
                    return
                }
                try await downloads.start(item, sourceID: selection.sources.first?.id, service: service)
            } catch is CancellationError {
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }

    /// Queues the default version of each episode, one after another.
    func download(episodes items: [MediaItem], service: JellyfinService, downloads: DownloadManager, haptics: HapticsService) {
        let queued = items.filter { preparing.insert($0.id).inserted }
        guard !queued.isEmpty else { return }
        haptics.play(.impact)
        Task {
            var failures = 0
            for item in queued {
                do {
                    try await downloads.start(item, sourceID: nil, service: service)
                } catch {
                    failures += 1
                }
                preparing.remove(item.id)
            }
            if failures == queued.count {
                errorMessage = "Could not download these episodes. Check your server connection and try again."
            } else if failures > 0 {
                errorMessage = "Some episodes did not download. Touch and hold an episode card to try it again."
            }
        }
    }
}

// MARK: Title button

/// The Download pill under Play. The pill you press becomes the progress:
/// its ring fills and the label counts up, then it closes into a check.
/// Once a file exists, the pill opens a menu to play, pause, resume or
/// remove it.
struct TitleDownloadButton: View {
    let item: MediaItem
    let state: TitleDownloadState

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(PlaybackController.self) private var playback
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var removal: DownloadRecord?
    @State private var resuming = false

    var body: some View {
        let record = downloads.record(forItem: item.id, account: app.downloadAccount)
        let phase = resuming ? .preparing : DownloadPhase(record, preparing: state.preparing.contains(item.id))
        Group {
            if let record {
                Menu {
                    menu(record)
                } label: {
                    label(phase)
                }
                .menuStyle(.button)
            } else {
                Button {
                    guard let service = app.service else { return }
                    state.download(item, service: service, downloads: downloads, haptics: haptics)
                } label: {
                    label(phase)
                }
                .disabled(phase == .preparing)
            }
        }
        .pillButton(.secondary)
        // The spoken name starts with the visible text.
        .accessibilityLabel(phase == .none ? downloadTitle : phase.label)
        .accessibilityValue(phase.percent.map { "\($0) percent" } ?? "")
        .accessibilityHint(record == nil ? "Saves this title to watch offline" : "Shows download options")
        .accessibilityIdentifier("title-download")
        .confirmationDialog(removal?.state == .ready ? "Remove download?" : "Cancel download?", isPresented: Binding(
            get: { removal != nil },
            set: { if !$0 { removal = nil } }
        ), titleVisibility: .visible, presenting: removal) { record in
            Button(record.state == .ready ? "Remove download" : "Cancel download", role: .destructive) {
                downloads.remove(record.id)
                removal = nil
            }
            Button(record.state == .ready ? "Keep download" : "Keep downloading", role: .cancel) {}
        } message: { record in
            Text(record.state == .ready
                 ? "Delete \(record.item.name) from this device? You can download it again later."
                 : "Stop downloading \(record.item.name) and delete the partial file?")
        }
    }

    private var downloadTitle: String {
        item.kind == .episode ? "Download episode" : "Download"
    }

    private func label(_ phase: DownloadPhase) -> some View {
        HStack(spacing: Spacing.s) {
            DownloadRing(phase: phase, diameter: ControlMetrics.iconSize + 2)
            text(phase)
        }
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder
    private func text(_ phase: DownloadPhase) -> some View {
        switch phase {
        case .none:
            ViewThatFits(in: .horizontal) {
                Text(downloadTitle)
                Text("Download")
            }
        case let .transferring(fraction?):
            Text("Downloading \(DownloadPhase.transferring(fraction).percent ?? 0)%")
                .monospacedDigit()
                .contentTransition(reduceMotion ? .identity : .numericText())
                .animation(reduceMotion ? nil : Motion.easeOut(0.2), value: phase.percent)
        case .paused:
            Text(phase.percent.map { "Paused · \($0)%" } ?? "Paused")
                .monospacedDigit()
        case .failed, .ready:
            Text(phase.label)
        case .preparing, .queued, .waiting, .transferring(nil):
            ShimmerText(text: phase.label, role: .action, color: Palette.mutedForeground, highlight: Palette.foreground)
        }
    }

    @ViewBuilder
    private func menu(_ record: DownloadRecord) -> some View {
        let action = DownloadRingAction(record, canResume: downloads.canResume(record.id))
        switch action {
        case .play:
            Button(action.title(for: record), systemImage: "play.fill") {
                guard downloads.localURL(for: record.id) != nil else {
                    state.errorMessage = "This file is no longer available. Remove it and download it again."
                    return
                }
                playback.playDownload(record)
            }
        case .pause:
            Button(action.title(for: record), systemImage: "pause.fill") {
                downloads.pause(record.id)
            }
        case .resume:
            Button(action.title(for: record), systemImage: record.state == .failed ? "arrow.clockwise" : "arrow.down.circle") {
                resume(record)
            }
        }
        Button("Show in Downloads", systemImage: "arrow.down.circle") {
            router.tab = .downloads
        }
        Button(record.state == .ready ? "Remove download" : "Cancel download", systemImage: "trash", role: .destructive) {
            removal = record
        }
    }

    private func resume(_ record: DownloadRecord) {
        guard let service = app.service, !resuming else { return }
        resuming = true
        Task {
            defer { resuming = false }
            do {
                try await downloads.resume(record, service: service)
            } catch {
                state.errorMessage = error.localizedDescription
            }
        }
    }
}

// MARK: Episode badge

/// The ring in the corner of an episode card while the episode downloads
/// or once it is saved. Cards are always dark, so the ring sits on a dark
/// disc in white.
struct EpisodeDownloadBadge: View {
    let phase: DownloadPhase

    var body: some View {
        DownloadRing(phase: phase, diameter: 20, tint: .white, track: Color.white.opacity(0.25))
            .padding(5)
            .background(Color.black.opacity(0.55), in: Circle())
            .environment(\.colorScheme, .dark)
            .accessibilityHidden(true)
    }
}

// MARK: Season button

/// Downloads every episode of the shown season that is not on the device.
/// Its ring shows the season's combined progress, and a check once every
/// episode is saved. While anything downloads, it opens Downloads.
struct SeasonDownloadButton: View {
    let episodes: [SeriesEpisode]
    let seasonName: String
    let state: TitleDownloadState

    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics

    @State private var confirming = false

    var body: some View {
        let account = app.downloadAccount
        let playable = episodes.filter(\.isPlayable)
        let phases = playable.map { state.phase(for: $0.item.id, account: account, downloads: downloads) }
        let missing = zip(playable, phases).filter { $0.1 == .none }.map(\.0.item)
        let phase = Self.combined(phases)
        Button {
            if phase.isActive || missing.isEmpty {
                router.tab = .downloads
            } else {
                confirming = true
            }
        } label: {
            DownloadRing(phase: phase, diameter: ControlMetrics.iconSize + 2)
        }
        .glassIconButton()
        .disabled(playable.isEmpty)
        .accessibilityLabel(phase.isActive || missing.isEmpty ? "Show in Downloads" : "Download \(seasonName)")
        .accessibilityValue(phase == .none ? "" : phase.spokenValue)
        .accessibilityIdentifier("season-download")
        .confirmationDialog("Download \(seasonName)?", isPresented: $confirming, titleVisibility: .visible) {
            Button("Download ^[\(missing.count) episode](inflect: true)") {
                guard let service = app.service else { return }
                state.download(episodes: missing, service: service, downloads: downloads, haptics: haptics)
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Saves the default version of each episode that is not on this device yet. Downloads use Wi-Fi.")
        }
    }

    /// One phase for the season: progress across the episodes that were
    /// requested, a check when every episode is saved, otherwise the arrow.
    static func combined(_ phases: [DownloadPhase]) -> DownloadPhase {
        let requested = phases.filter { $0 != .none }
        guard !requested.isEmpty else { return .none }
        if requested.contains(where: \.isActive) {
            let total = requested.reduce(0.0) { $0 + ($1.fraction ?? 0) }
            return .transferring(total / Double(requested.count))
        }
        return requested.count == phases.count && requested.allSatisfy { $0 == .ready } ? .ready : .none
    }
}
#endif
