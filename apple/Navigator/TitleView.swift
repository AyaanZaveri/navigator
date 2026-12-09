import NavigatorKit
import SwiftUI

struct TitleView: View {
    @Environment(AppModel.self) private var model
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.displayScale) private var displayScale

    let item: MediaItem

    @State private var detail: MediaItem?
    @State private var resolving = false
    @State private var error: String?

    #if os(tvOS)
    @FocusState private var playFocused: Bool
    #endif

    private var shown: MediaItem { detail ?? item }

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(container: proxy)
            ScrollView(.vertical) {
                VStack(alignment: .leading, spacing: 0) {
                    header(metrics: metrics)
                    content(metrics: metrics)
                }
                .padding(.bottom, Spacing.huge)
            }
            .scrollIndicators(.hidden)
            .ignoresSafeArea(edges: .top)
        }
        .background(Palette.background)
        .task(id: item.id) {
            guard detail == nil, let service = model.service else { return }
            detail = try? await service.loadItem(id: item.id)
        }
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(.hidden, for: .navigationBar)
        #endif
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("title-\(item.id)")
    }

    /// The backdrop height, top safe area included.
    private func backdropHeight(_ metrics: LayoutMetrics) -> CGFloat {
        if LayoutMetrics.isTV { return metrics.height * 0.62 }
        if metrics.width < 600 { return min(metrics.width * 1.16, metrics.height * 0.6) }
        let target = metrics.isLandscape ? metrics.height * 0.66 : metrics.height * 0.52
        return min(max(target, 400), 780)
    }

    private func header(metrics: LayoutMetrics) -> some View {
        let height = backdropHeight(metrics)
        let analysis = shown.logo.flatMap { logoURL($0) }.flatMap { ImagePipeline.shared.cachedWordmark($0) }
        let slot = Wordmark.detailSize(
            availableWidth: Double(metrics.width - 2 * metrics.gutter),
            roomy: metrics.isRoomy,
            aspect: analysis?.aspect,
            bounds: analysis?.bounds
        )
        return ZStack(alignment: .bottom) {
            ProgressiveArtwork(
                url: model.artworkURL(shown.backdrop ?? shown.poster, points: max(metrics.width, height * 16 / 9), scale: displayScale),
                quality: .full,
                identity: shown.id
            )
            .overlay { DetailBlend() }
            .frame(height: height)
            .frame(maxWidth: .infinity)
            .clipped()

            TitleWordmark(
                url: shown.logo.flatMap { logoURL($0) },
                title: shown.name,
                slot: slot,
                alignment: metrics.isWide ? .bottomLeading : .bottom,
                canvasWidth: min(metrics.width * 0.96, metrics.isRoomy ? 520 : metrics.width)
            )
            .padding(.horizontal, metrics.gutter)
            .frame(maxWidth: .infinity, alignment: metrics.isWide ? .leading : .center)
        }
        .frame(height: height)
    }

    private func content(metrics: LayoutMetrics) -> some View {
        VStack(alignment: metrics.isWide ? .leading : .center, spacing: Spacing.xl) {
            MetadataLine(
                facts: facts,
                role: metrics.isWide ? .metadataWide : .metadata,
                color: Palette.mutedForeground,
                separatorColor: Palette.mutedForeground,
                alignment: metrics.isWide ? .leading : .center
            )

            Button {
                Task { await play() }
            } label: {
                PlayActionLabel(verb: playLabel, isLoading: resolving)
                    .frame(maxWidth: metrics.isWide ? nil : .infinity)
            }
            .pillButton(.action, minWidth: metrics.isWide ? 200 : nil)
            .disabled(resolving)
            .accessibilityIdentifier("title-play")
            #if os(tvOS)
            .focused($playFocused)
            #endif

            if let error {
                Text(error)
                    .textRole(.caption)
                    .foregroundStyle(Palette.destructive)
            }

            if let overview = shown.overview, !overview.isEmpty {
                Text(overview)
                    .textRole(LayoutMetrics.isTV ? .body.size(28) : .body)
                    .lineSpacing(6)
                    .foregroundStyle(Palette.foreground.opacity(0.88))
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: LayoutMetrics.isTV ? 1100 : 640, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("title-overview")
                    #if os(tvOS)
                    .focusable()
                    #endif
            }

            if !shown.genres.isEmpty {
                FlowChips(items: shown.genres)
            }
        }
        .padding(.horizontal, metrics.gutter)
        .padding(.top, Spacing.xl)
        .frame(maxWidth: .infinity, alignment: metrics.isWide ? .leading : .center)
        #if os(tvOS)
        .defaultFocus($playFocused, true)
        #endif
    }

    private func logoURL(_ ref: ImageRef) -> URL? {
        model.service?.imageURL(ref, maxWidth: 1280)
    }

    private var playLabel: String {
        if shown.kind == .series { return "Play" }
        if let progress = shown.progress, progress > 0 { return "Resume" }
        return "Play"
    }

    private var facts: [MetadataFact] {
        [
            shown.year.map(String.init),
            shown.kind == .series ? "TV show" : shown.runtimeMinutes.map { "\($0 / 60 > 0 ? "\($0 / 60)h " : "")\($0 % 60)m" },
            shown.officialRating,
        ].compactMap { $0 }.map { MetadataFact($0) }
            + (shown.communityRating.map { [MetadataFact(String(format: "%.1f", $0), icon: .star)] } ?? [])
    }

    private func play() async {
        guard let service = model.service else { return }
        haptics.play(.impact)
        resolving = true
        defer { resolving = false }
        do {
            let target = try await service.playTarget(for: shown)
            router.open(.player(target))
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// In dark mode the header fades into the page background at its bottom
/// edge; the light scrim already ends in white.
private struct DetailBlend: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        if colorScheme == .dark {
            LinearGradient(
                stops: [
                    .init(color: Palette.background.opacity(0), location: 0),
                    .init(color: Palette.background.opacity(0), location: 0.74),
                    .init(color: Palette.background.opacity(0.16), location: 0.89),
                    .init(color: Palette.background, location: 0.98),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            .allowsHitTesting(false)
        }
    }
}

/// Genre chips that wrap onto new lines.
private struct FlowChips: View {
    let items: [String]

    var body: some View {
        FlowLayout(spacing: Spacing.s) {
            ForEach(items, id: \.self) { genre in
                DetailChip(text: genre)
            }
        }
        .accessibilityElement(children: .combine)
    }
}
