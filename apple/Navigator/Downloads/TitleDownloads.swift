#if os(iOS)
import NavigatorKit
import SwiftUI

/// The versions of a title with several files. The title page opens them
/// as its Streams page in download mode, zooming from `zoomSource`.
struct DownloadVersionChoice: Identifiable {
    let item: MediaItem
    let selection: StreamSelection
    var zoomSource: String?
    var id: String { item.id }
}

/// Download state that belongs to one title page: which items are being
/// prepared, the version list to show, and the last error. The saved
/// records themselves live in `DownloadManager`.
@MainActor
@Observable
final class TitleDownloadState {
    private(set) var preparing: Set<String> = []
    /// Items whose versions are still loading. The pill says "Finding
    /// versions" then, because a title with several versions opens the
    /// Streams page next instead of starting a download.
    private(set) var findingVersions: Set<String> = []
    var versionChoice: DownloadVersionChoice?
    /// A batch of episodes to review in the episodes sheet. The title page
    /// presents it.
    var batch: EpisodeDownloadScope?
    var errorMessage: String?

    /// The phase a control for `itemID` shows.
    func phase(for itemID: String, account: DownloadAccount?, downloads: DownloadManager) -> DownloadPhase {
        DownloadPhase(downloads.record(forItem: itemID, account: account), preparing: preparing.contains(itemID))
    }

    /// Starts a download. One version starts at once; several open the
    /// Streams page to choose one.
    func download(_ item: MediaItem, zoomSource: String? = nil, service: JellyfinService, downloads: DownloadManager,
                  haptics: HapticsService) {
        guard preparing.insert(item.id).inserted else { return }
        // Set with `preparing`, so the pill never shows "Starting" first.
        findingVersions.insert(item.id)
        haptics.play(.impact)
        Task {
            defer { preparing.remove(item.id) }
            defer { findingVersions.remove(item.id) }
            do {
                let selection = try await service.loadMediaSources(for: item)
                findingVersions.remove(item.id)
                if selection.sources.count > 1 {
                    versionChoice = DownloadVersionChoice(item: item, selection: selection, zoomSource: zoomSource)
                    return
                }
                try await downloads.start(item, sourceID: selection.sources.first?.id, service: service)
            } catch is CancellationError {
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }

    /// Starts the version chosen on the Streams page.
    func download(_ item: MediaItem, source: JellyfinMediaSource, service: JellyfinService, downloads: DownloadManager,
                  haptics: HapticsService) {
        guard preparing.insert(item.id).inserted else { return }
        haptics.play(.impact)
        Task {
            defer { preparing.remove(item.id) }
            do {
                try await downloads.start(item, sourceID: source.id, service: service)
            } catch is CancellationError {
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }

    /// Saves several episodes as one release, on the Streams page.
    let episodes = EpisodeBatchDownload()

    /// Shows the version lookup on the pill for `itemID`.
    func beginPreparing(_ itemID: String) {
        preparing.insert(itemID)
        findingVersions.insert(itemID)
    }

    func endPreparing(_ itemID: String) {
        preparing.remove(itemID)
        findingVersions.remove(itemID)
    }
}

// MARK: Title button

/// The episodes a show's Download pill offers on touch and hold.
struct TitleBatchOptions {
    /// The episode on the Play button, where "next 3" starts.
    var next: EpisodeCoordinates?
    /// The selected season.
    var season: Int
    /// Its name from the season menu ("Season 1", "Specials").
    var seasonName: String?
}

/// The Download pill under Play. The pill you press becomes the progress:
/// its ring fills and the label counts up, then it closes into a check.
/// Once a file exists, the pill opens a menu to play, pause, resume or
/// remove it.
struct TitleDownloadButton: View {
    let item: MediaItem
    let state: TitleDownloadState
    /// What the Streams page zooms from when it opens to choose a version.
    var zoomSource: String?
    /// On a show, touch and hold offers more episodes to download.
    var batch: TitleBatchOptions?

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
                    if let batch {
                        Section { batchButtons(batch) }
                    }
                } label: {
                    label(phase, speed: DownloadDisplay.speed(record))
                }
                .menuStyle(.button)
            } else if let batch {
                // A menu with a primary action, not `.contextMenu`: the
                // context menu lifts a snapshot of the glass pill and blinks
                // as it cross-fades with the live button. A tap downloads
                // the episode; touch and hold offers more.
                Menu {
                    Button("Download episode", systemImage: "arrow.down.circle", action: start)
                    batchButtons(batch)
                } label: {
                    label(phase)
                } primaryAction: {
                    start()
                }
                .menuOrder(.fixed)
                .disabled(phase == .preparing)
            } else {
                Button(action: start) {
                    label(phase)
                }
                .disabled(phase == .preparing)
            }
        }
        .pillButton(.secondary)
        // The spoken name starts with the visible text.
        .accessibilityLabel(phase == .none ? downloadTitle : statusText(phase))
        .accessibilityValue(phase.percent.map { "\($0) percent" } ?? "")
        .accessibilityHint(record != nil ? "Shows download options"
                           : batch != nil ? "Saves this episode to watch offline. Touch and hold for more episodes."
                           : "Saves this title to watch offline")
        .accessibilityIdentifier("title-download")
        .confirmationDialog(removal?.state == .ready ? "Remove download?" : "Cancel download?", isPresented: Binding(
            get: { removal != nil },
            set: { if !$0 { removal = nil } }
        ), titleVisibility: .visible, presenting: removal) { record in
            Button(record.state == .ready ? "Remove download" : "Cancel download", role: .destructive) {
                DownloadMotion.remove([record.id], from: downloads, reduceMotion: reduceMotion)
                removal = nil
            }
            Button(record.state == .ready ? "Keep download" : "Keep downloading", role: .cancel) {}
        } message: { record in
            Text(record.state == .ready
                 ? "Delete \(record.item.name) from this device? You can download it again later."
                 : "Stop downloading \(record.item.name) and delete the partial file?")
        }
    }

    /// The status text: while the versions load, it names that step.
    private func statusText(_ phase: DownloadPhase) -> String {
        phase == .preparing && state.findingVersions.contains(item.id) ? "Finding versions" : phase.label
    }

    private func start() {
        guard let service = app.service else { return }
        state.download(item, zoomSource: zoomSource, service: service, downloads: downloads, haptics: haptics)
    }

    @ViewBuilder
    private func batchButtons(_ batch: TitleBatchOptions) -> some View {
        if let next = batch.next {
            Button("Download next 3 episodes", systemImage: "text.append") {
                state.batch = .upcoming(from: next, count: 3)
            }
        }
        // The season keeps its name from the season menu, so "Season 1"
        // reads the same in both places.
        Button("Download \(batch.seasonName ?? (batch.season == 0 ? "Specials" : "Season \(batch.season)"))", systemImage: "rectangle.stack") {
            state.batch = .season(batch.season)
        }
        Button("Download unwatched episodes", systemImage: "eye.slash") {
            state.batch = .unwatched
        }
        Button("Download all episodes", systemImage: "arrow.down.to.line") {
            state.batch = .all
        }
    }

    /// The stages whose labels differ enough in width to swap as a whole.
    /// Queued, downloading and paused share one, so their changes stay in place.
    private enum LabelStage: Hashable {
        case idle, active, done

        init(_ phase: DownloadPhase) {
            switch phase {
            case .none: self = .idle
            case .ready: self = .done
            default: self = .active
            }
        }
    }

    private var downloadTitle: String {
        item.kind == .episode ? "Download episode" : "Download"
    }

    private func label(_ phase: DownloadPhase, speed: String? = nil) -> some View {
        HStack(spacing: Spacing.s) {
            // A wait of unknown length takes the system spinner; the ring
            // appears once there is progress to show.
            ZStack {
                if phase.shimmers {
                    ProgressView()
                        .controlSize(.small)
                } else {
                    DownloadRing(phase: phase, diameter: ControlMetrics.iconSize + 2)
                }
            }
            .frame(width: ControlMetrics.iconSize + 2, height: ControlMetrics.iconSize + 2)
            text(phase, speed: speed)
        }
        // A cancel, a remove or a finished download swaps the whole label as
        // one piece, so "Downloading 99%" and the shorter "Download" or
        // "Downloaded" never overlap at different widths.
        // a finished download changes inside the menu's label, which does not
        // run insertions, so it swaps instantly. a fresh view still matters:
        // the old ring's arc used to slide 20 pt after the shrinking label
        // while its track cut, which showed two rings for a moment
        .id(LabelStage(phase))
        .transition(reduceMotion ? .opacity : AnyTransition(.blurReplace))
        // The status changes in place, as a system button's does. A fade
        // would show the old and new labels over each other at different
        // widths. The percent and the ring keep their own animations.
        .transaction { transaction in
            // only the removal animates; the item is leaving, so a snap read as a glitch
            if !transaction.removesDownload { transaction.animation = nil }
        }
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder
    private func text(_ phase: DownloadPhase, speed: String?) -> some View {
        switch phase {
        case .none:
            ViewThatFits(in: .horizontal) {
                Text(downloadTitle)
                Text("Download")
            }
        case let .transferring(fraction?):
            let percent = "Downloading \(DownloadPhase.transferring(fraction).percent ?? 0)%"
            // The speed follows the percent while it fits on one line.
            ViewThatFits(in: .horizontal) {
                if let speed {
                    Text("\(percent) · \(speed)")
                }
                Text(percent)
            }
            .monospacedDigit()
            .contentTransition(reduceMotion ? .identity : .numericText())
            .animation(reduceMotion ? nil : Motion.easeOut(0.2), value: phase.percent)
        case .paused:
            Text(phase.percent.map { "Paused · \($0)%" } ?? "Paused")
                .monospacedDigit()
        case .failed, .ready:
            Text(phase.label)
        case .preparing, .queued, .waiting, .transferring(nil):
            ShimmerText(text: statusText(phase), role: .action, color: Palette.mutedForeground, highlight: Palette.foreground)
        }
    }

    @ViewBuilder
    private func menu(_ record: DownloadRecord) -> some View {
        let action = DownloadRingAction(record, canResume: downloads.canResume(record.id))
        switch action {
        case .play:
            Button(action.title(for: record), systemImage: "play.fill") {
                if let message = DownloadPlayback.unavailableMessage(record, downloads: downloads) {
                    state.errorMessage = message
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
        guard !resuming else { return }
        resuming = true
        Task {
            defer { resuming = false }
            do {
                try await downloads.resume(record, service: app.service)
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

#endif
