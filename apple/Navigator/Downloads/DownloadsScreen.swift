#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: downloads.screen
/// Downloads as a shelf of poster cards, one per movie or show, with the
/// most recently added first. A card opens the title's offline page,
/// which plays the files and manages them. The page reads only what is on
/// the device and never asks Jellyfin.
struct DownloadsScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(PlaybackController.self) private var playback
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var showsSignIn = false
    @State private var errorMessage: String?

    var body: some View {
        let saved = downloads.records(for: app.downloadAccount)
        Group {
            if saved.isEmpty {
                empty
            } else {
                GeometryReader { proxy in
                    shelf(DownloadTitle.titles(saved), layout: ShelfLayout(
                        metrics: LayoutMetrics(container: proxy),
                        textScale: dynamicTypeSize.isAccessibilitySize ? 1.5 : 1
                    ))
                }
            }
        }
        .navigationTitle("Downloads")
        .navigationBarTitleDisplayMode(.large)
        .toolbar { AccountToolbarItem() }
        .sheet(isPresented: $showsSignIn) {
            SignInView(presentation: sizeClass == .regular ? .dialog : .sheet)
        }
        .onChange(of: app.service != nil) { _, signedIn in
            if signedIn { showsSignIn = false }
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

    private var empty: some View {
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
    }

    // MARK: Shelf

    /// Only the posters. Storage and the Wi-Fi rule are in Settings, so the
    /// shelf holds nothing but the titles.
    private func shelf(_ titles: [DownloadTitle], layout: ShelfLayout) -> some View {
        ScrollView(.vertical) {
            LazyVGrid(
                columns: Array(repeating: GridItem(.fixed(layout.cardWidth), spacing: layout.gap, alignment: .topLeading),
                               count: layout.columns),
                alignment: .leading,
                spacing: Spacing.xxl
            ) {
                ForEach(titles) { title in
                    DownloadShelfCard(
                        title: title,
                        width: layout.cardWidth,
                        open: { open(title) },
                        play: play,
                        pause: { pause(title) },
                        resume: { resume(title) },
                        remove: { remove(title) }
                    )
                    .transition(DownloadMotion.exit(reduceMotion: reduceMotion))
                }
            }
            .padding(.horizontal, layout.gutter)
            .padding(.top, Spacing.s)
            .padding(.bottom, Spacing.xxl)
        }
        .scrollIndicators(.hidden)
        .background(Palette.background)
    }

    // MARK: Actions

    private func open(_ title: DownloadTitle) {
        haptics.play(.selection)
        router.open(.downloadedTitle(id: title.id), zoomSourceID: "download-\(title.id)")
    }

    private func play(_ record: DownloadRecord) {
        if let message = DownloadPlayback.unavailableMessage(record, downloads: downloads) {
            errorMessage = message
            return
        }
        haptics.play(.impact)
        playback.playDownload(record)
    }

    private func pause(_ title: DownloadTitle) {
        haptics.play(.selection)
        for record in title.pending where DownloadRingAction(record, canResume: downloads.canResume(record.id)) == .pause {
            downloads.pause(record.id)
        }
    }

    private func resume(_ title: DownloadTitle) {
        haptics.play(.selection)
        let stopped = title.pending.filter { DownloadRingAction($0, canResume: downloads.canResume($0.id)) == .resume }
        Task {
            for record in stopped {
                do {
                    try await downloads.resume(record, service: app.service)
                } catch {
                    errorMessage = error.localizedDescription
                    return
                }
            }
        }
    }

    private func remove(_ title: DownloadTitle) {
        let ids = Set(title.records.map(\.id))
        // the card fades out and the shelf closes the gap in one move, not a jump cut
        DownloadMotion.remove(ids, from: downloads, reduceMotion: reduceMotion, haptics: haptics)
        if downloads.records.contains(where: { ids.contains($0.id) }) {
            errorMessage = "Could not remove every file. Try again."
        }
    }
}

/// The poster grid: the Search grid's columns, so a card is the size it
/// is everywhere else. Three columns on a phone.
private struct ShelfLayout {
    let metrics: LayoutMetrics
    let textScale: CGFloat

    var gutter: CGFloat {
        if metrics.width >= 1024 { return Spacing.xxxl }
        if metrics.width >= 640 { return Spacing.xxl }
        return Spacing.l
    }

    var gap: CGFloat { metrics.width >= 640 ? Spacing.l : Spacing.m }
    var width: CGFloat { max(1, metrics.width - gutter * 2) }

    var columns: Int {
        let minimum: CGFloat = metrics.width >= 1024 ? 144 : metrics.width >= 640 ? 136 : 100
        let fit = Int((width + gap) / (minimum * min(max(textScale, 1), 1.5) + gap))
        return max(1, metrics.width < 640 ? min(3, fit) : fit)
    }

    var cardWidth: CGFloat { (width - CGFloat(columns - 1) * gap) / CGFloat(columns) }
}

/// The words for removing a title's files, shared by the shelf and the
/// offline title page.
enum DownloadRemoval {
    /// Nothing is saved yet, so removing it cancels the transfer.
    static func cancels(_ title: DownloadTitle) -> Bool {
        title.ready.isEmpty
    }

    /// An X stops a transfer; the bin deletes a saved file.
    static func symbol(cancels: Bool) -> String {
        cancels ? "xmark" : "trash"
    }

    static func title(_ title: DownloadTitle) -> String {
        // the same words as the episode and Download pill dialogs
        cancels(title) ? (title.records.count == 1 ? "Cancel download?" : "Cancel downloads?") : "Remove \(title.name)?"
    }

    static func action(_ title: DownloadTitle) -> String {
        if cancels(title) {
            return title.records.count == 1 ? "Cancel download" : "Cancel \(DownloadDisplay.episodes(title.records.count))"
        }
        return title.isSeries ? "Remove \(DownloadDisplay.episodes(title.records.count))" : "Remove download"
    }

    static func keep(_ title: DownloadTitle) -> String {
        if cancels(title) { return "Keep downloading" }
        return title.records.count == 1 ? "Keep download" : "Keep downloads"
    }

    static func message(_ title: DownloadTitle) -> String {
        if cancels(title) {
            return title.records.count == 1
                ? "Stop downloading \(title.lead.item.name) and delete the partial file?"
                : "Stop downloading \(DownloadDisplay.episodes(title.records.count)) of \(title.name) and delete the partial files?"
        }
        return title.isSeries
            ? "Deletes \(DownloadDisplay.episodes(title.records.count)) from this device. You can download them again later."
            : "Deletes the file from this device. You can download it again later."
    }
}

enum DownloadPlayback {
    /// Why a file cannot play, or nil when it can.
    @MainActor
    static func unavailableMessage(_ record: DownloadRecord, downloads: DownloadManager) -> String? {
        if downloads.isPreviewing { return "Sample downloads have no video file." }
        guard downloads.localURL(for: record.id) == nil else { return nil }
        return "This file is no longer available. Remove it and download it again."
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

    /// "1 episode" or "3 episodes", with the locale's plural rules.
    static func episodes(_ count: Int) -> String {
        String(AttributedString(localized: "^[\(count) episode](inflect: true)").characters)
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

    /// "25.6 MB/s" while bytes are arriving, otherwise nil.
    static func speed(_ record: DownloadRecord?) -> String? {
        guard let record, record.state == .transferring else { return nil }
        let speed = record.bytesPerSecond
        guard speed.isFinite, speed > 0, speed < Double(Int64.max) else { return nil }
        return "\(bytes(Int64(speed)))/s"
    }
}
#endif
