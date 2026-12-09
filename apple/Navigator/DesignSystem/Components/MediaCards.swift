import NavigatorKit
import SwiftUI

// MARK: Poster card

/// A 2:3 poster with its title and year (`mobile/components/media/media-card.tsx`).
/// Tapping opens the title page; on iOS it zooms out of the poster. Without
/// the zoom (Reduce Motion, tvOS) the card presses to 97%. tvOS lifts the
/// poster on focus and keeps the caption still below it.
struct MediaCard: View {
    @Environment(AppModel.self) private var model
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.displayScale) private var displayScale
    @Environment(\.zoomNamespace) private var zoomNamespace
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let item: MediaItem
    let width: CGFloat
    /// Adds "Movie" or "TV Series" after the year.
    var showType = false
    var titleLines = 1
    var catalogPoster: URL?
    var preferPressScale = false
    var zoomSource: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button(action: open) {
                VStack(alignment: .leading, spacing: 0) {
                    ArtworkImage(sources: [catalogPoster, model.artworkURL(item.poster, points: width, scale: displayScale)].compactMap { $0 }, identity: item.id)
                        .frame(width: width, height: (width * 1.5).rounded())
                        .clipShape(RoundedRectangle(cornerRadius: Radius.large, style: .continuous))
                        .zoomSource(zoomID, cornerRadius: Radius.large)
                    #if !os(tvOS)
                    caption
                    #endif
                }
                .contentShape(Rectangle())
            }
            .cardButton(pressScale: preferPressScale || !MediaZoom.isEnabled(namespace: zoomNamespace, reduceMotion: reduceMotion))
            .accessibilityLabel(accessibilityText)
            .accessibilityHint("Open title details")
            .accessibilityIdentifier("poster-\(item.id)")
            #if os(tvOS)
            caption
            #endif
        }
        .frame(width: width, alignment: .leading)
    }

    private var zoomID: String { zoomSource ?? "poster-\(item.id)" }

    private func open() {
        haptics.play(.selection)
        router.open(.title(for: item), zoomSourceID: zoomID)
    }

    private var subtitle: String {
        [item.year.map(String.init), showType ? (item.kind == .series ? "TV Series" : "Movie") : nil]
            .compactMap { $0 }
            .joined(separator: " · ")
    }

    private var accessibilityText: String {
        subtitle.isEmpty ? item.name : "\(item.name), \(subtitle)"
    }

    private var caption: some View {
        VStack(alignment: .leading, spacing: Spacing.xxs) {
            Text(item.name)
                .navigatorFont(.cardTitle)
                .foregroundStyle(Palette.foreground)
                .lineLimit(titleLines)
            if !subtitle.isEmpty {
                Text(subtitle)
                    .navigatorFont(.cardSubtitle)
                    .foregroundStyle(Palette.mutedForeground)
                    .lineLimit(1)
            }
        }
        .padding(.top, Spacing.s)
        .frame(width: width, alignment: .leading)
        .accessibilityHidden(true)
    }
}

// MARK: Continue Watching card

/// A dark 16:9 resume card (`mobile/components/home/continue-watching.tsx`):
/// the backdrop with a lower blur, the title's logo centered (or its name
/// when there is none), and a row with the progress track, the episode code
/// and the time left. Tapping opens the saved title or episode. It presses to 98.5%.
struct ContinueCard: View {
    @Environment(AppModel.self) private var model
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.displayScale) private var displayScale

    let entry: ContinueWatchingEntry
    let width: CGFloat
    let store: HomeStore
    @State private var detail: CatalogTitle?
    @State private var actionError: String?
    @State private var mutating = false

    private var item: MediaItem { entry.playableItem }
    private var catalog: CatalogTitle {
        CatalogTitle.merge(entry.entry.title, detail) ?? entry.entry.title
    }

    var body: some View {
        Button(action: open) {
            face
                .environment(\.colorScheme, .dark)
                .zoomSource(zoomID, cornerRadius: Radius.card)
        }
        .cardButton(pressScale: true, scale: Motion.episodePressScale)
        .accessibilityLabel(accessibilityText)
        .accessibilityIdentifier("continue-\(item.id)")
        .contentShape(.contextMenuPreview, shape)
        .task(id: entry.id) {
            let updated = await entry.entry.homeDetail()
            if !Task.isCancelled { detail = updated }
        }
        #if os(iOS)
        .contextMenu {
            menu
        } preview: {
            face
                .environment(\.colorScheme, .dark)
                .padding(14)
                .background(Palette.card, in: RoundedRectangle(cornerRadius: Radius.plate))
        }
        #else
        .contextMenu { menu }
        #endif
        .alert("Could not update Continue Watching", isPresented: Binding(
            get: { actionError != nil },
            set: { if !$0 { actionError = nil } }
        )) {
            Button("OK") { actionError = nil }
        } message: {
            Text(actionError ?? "")
        }
    }

    @ViewBuilder private var menu: some View {
        Button { play(fromStart: false) } label: {
            Text("Resume")
            if let subtitle = entry.resumeMenuSubtitle { Text(subtitle) }
            Image(systemName: "play.fill")
        }
        .accessibilityIdentifier("continue-resume")

        Button { play(fromStart: true) } label: {
            Label("Play from start", systemImage: "arrow.counterclockwise")
        }
        .accessibilityIdentifier("continue-play-from-start")

        Button {
            open()
        } label: {
            Label(item.kind == .episode ? "Go to Series" : "Go to Movie", systemImage: "info.circle")
        }
        .accessibilityIdentifier("continue-view-details")

        Button {
            update { try await store.markPlayed(entry) }
        } label: {
            Label("Mark as played", systemImage: "checkmark")
        }
        .disabled(mutating)
        .accessibilityIdentifier("continue-mark-played")

        Button(role: .destructive) {
            update { try await store.removeFromContinueWatching(entry) }
        } label: {
            Label("Remove from Continue Watching", systemImage: "minus.circle")
        }
        .disabled(mutating)
        .accessibilityIdentifier("continue-remove")
    }

    private var height: CGFloat { (width * 9 / 16).rounded() }
    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: Radius.card, style: .continuous) }
    private var title: String { catalog.name }
    private var zoomID: String { "continue-\(item.id)" }
    private var artwork: [URL] {
        [catalog.textlessBackdrop, catalog.backdrop,
         model.artworkURL(item.backdrop, points: width, scale: displayScale), catalog.poster].compactMap { $0 }
    }
    private var logo: URL? {
        catalog.logo ?? URL(string: "https://images.metahub.space/logo/medium/\(catalog.id)/img")
            ?? item.logo.flatMap { model.service?.imageURL($0, maxWidth: 960) }
    }

    private var face: some View {
        ProgressiveArtwork(sources: artwork, quality: .resume, identity: item.id)
            .frame(width: width, height: height)
            .overlay { wordmark }
            .overlay(alignment: .bottom) { status }
            .clipShape(shape)
            .overlay { shape.strokeBorder(Palette.Resume.outline, lineWidth: 1) }
    }

    private var wordmark: some View {
        TitleWordmark(
            url: logo,
            title: title,
            slot: CGSize(width: (width * 0.78).rounded(), height: (width * 0.2025).rounded()),
            alignment: .center,
            fallbackRole: .resumeWordmarkFallback,
            fallbackColor: .white
        )
        .shadow(color: .black.opacity(0.45), radius: 4, y: 1)
        .padding(.horizontal, Spacing.l)
    }

    private var status: some View {
        HStack(spacing: Spacing.s) {
            HStack(spacing: 6) {
                LucideIcon(.play, size: 12, filled: true)
                if let progress = entry.progress {
                    Capsule()
                        .fill(Palette.Resume.track)
                        .frame(width: 36, height: 4)
                        .overlay(alignment: .leading) {
                            Capsule()
                                .fill(Palette.Resume.fill)
                                .frame(width: 36 * min(1, max(0, progress)), height: 4)
                        }
                }
                if let code = entry.caption {
                    Text(code)
                }
            }
            Spacer(minLength: 0)
            if let remaining = entry.timeLeft {
                Text(remaining.label)
                    .monospacedDigit()
            }
        }
        .navigatorFont(.footnote)
        .foregroundStyle(Palette.Resume.text)
        .lineLimit(1)
        .padding(.horizontal, Spacing.m)
        .padding(.top, 6)
        .padding(.bottom, Spacing.m)
    }

    private var accessibilityText: String {
        var text = "\((entry.progress ?? 0) > 0 ? "Resume" : "Play") \(title)"
        if let code = entry.caption { text += ", \(code)" }
        if let remaining = entry.timeLeft { text += ", \(remaining.spoken)" }
        return text
    }

    private func open() {
        haptics.play(.selection)
        router.open(.title(for: item), zoomSourceID: zoomID)
    }

    private func play(fromStart: Bool) {
        haptics.play(.selection)
        var target = item
        if fromStart {
            target.playbackPositionTicks = 0
            target.progress = nil
        }
        router.open(.player(target))
    }

    private func update(_ action: @escaping () async throws -> Void) {
        guard !mutating else { return }
        mutating = true
        Task {
            defer { mutating = false }
            do {
                try await action()
            } catch {
                actionError = error.localizedDescription
            }
        }
    }
}
