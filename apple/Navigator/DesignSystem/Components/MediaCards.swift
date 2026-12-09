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
    var catalog: CatalogEntry?
    var onOpen: (() -> Void)?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button(action: open) {
                VStack(alignment: .leading, spacing: 0) {
                    ArtworkImage(url: catalog?.title.poster ?? model.artworkURL(item.poster, points: width, scale: displayScale), identity: zoomID)
                        .frame(width: width, height: (width * 1.5).rounded())
                        .clipShape(RoundedRectangle(cornerRadius: Radius.large, style: .continuous))
                        .zoomSource(zoomID, cornerRadius: Radius.large)
                    #if !os(tvOS)
                    caption
                    #endif
                }
                .contentShape(Rectangle())
            }
            .cardButton(pressScale: !MediaZoom.isEnabled(namespace: zoomNamespace, reduceMotion: reduceMotion))
            .accessibilityLabel(accessibilityText)
            .accessibilityHint("Open title details")
            .accessibilityIdentifier(catalog.map { "media-card-\($0.id)" } ?? zoomID)
            #if os(tvOS)
            caption
            #endif
        }
        .frame(width: width, alignment: .leading)
    }

    private var zoomID: String { "poster-\(catalog?.id ?? item.id)" }

    private func open() {
        haptics.play(.selection)
        onOpen?()
        router.open(catalog.map(Route.catalogTitle) ?? .title(for: item), zoomSourceID: zoomID)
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
/// and the time left. Tapping resumes playback at once. It presses to 98.5%.
struct ContinueCard: View {
    @Environment(AppModel.self) private var model
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.displayScale) private var displayScale

    let item: MediaItem
    let width: CGFloat

    var body: some View {
        Button(action: resume) {
            face
                .environment(\.colorScheme, .dark)
        }
        .cardButton(pressScale: true, scale: Motion.episodePressScale)
        .accessibilityLabel(accessibilityText)
        .accessibilityIdentifier("continue-\(item.id)")
    }

    private var height: CGFloat { (width * 9 / 16).rounded() }
    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: Radius.card, style: .continuous) }
    private var title: String { item.seriesName ?? item.name }

    private var face: some View {
        ProgressiveArtwork(url: model.artworkURL(item.backdrop, points: width, scale: displayScale), quality: .resume, identity: item.id)
            .frame(width: width, height: height)
            .overlay { wordmark }
            .overlay(alignment: .bottom) { status }
            .clipShape(shape)
            .overlay { shape.strokeBorder(Palette.Resume.outline, lineWidth: 1) }
    }

    private var wordmark: some View {
        TitleWordmark(
            url: item.logo.flatMap { model.service?.imageURL($0, maxWidth: 960) },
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
                if let progress = item.progress {
                    Capsule()
                        .fill(Palette.Resume.track)
                        .frame(width: 36, height: 4)
                        .overlay(alignment: .leading) {
                            Capsule()
                                .fill(Palette.Resume.fill)
                                .frame(width: 36 * min(1, max(0, progress)), height: 4)
                        }
                }
                if let code = item.episodeCode {
                    Text(code)
                }
            }
            Spacer(minLength: 0)
            if let minutes = item.minutesLeft {
                Text(TimeLeft.format(minutes: minutes).label)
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
        var text = "\((item.progress ?? 0) > 0 ? "Resume" : "Play") \(title)"
        if let code = item.episodeCode { text += ", \(code)" }
        if let minutes = item.minutesLeft { text += ", \(TimeLeft.format(minutes: minutes).spoken)" }
        return text
    }

    private func resume() {
        haptics.play(.selection)
        router.open(.player(item))
    }
}
