import NavigatorKit
import SwiftUI

struct TitleView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlaybackController.self) private var playback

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
            let metrics = LayoutMetrics(size: proxy.size)
            ScrollView(.vertical) {
                VStack(alignment: .leading, spacing: 0) {
                    header(metrics: metrics, topInset: proxy.safeAreaInsets.top)
                    body(metrics: metrics)
                }
                .padding(.bottom, 48)
            }
            .scrollIndicators(.hidden)
            .ignoresSafeArea(edges: .top)
        }
        .background(Color.black)
        .task(id: item.id) {
            guard detail == nil, let service = model.service else { return }
            detail = try? await service.loadItem(id: item.id)
        }
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(.hidden, for: .navigationBar)
        #endif
        .accessibilityIdentifier("title-\(item.id)")
    }

    private func backdropHeight(_ metrics: LayoutMetrics, topInset: CGFloat) -> CGFloat {
        if LayoutMetrics.isTV { return metrics.height * 0.62 }
        if metrics.width < 600 { return min(metrics.width * 1.16, metrics.height * 0.54) + topInset }
        let target = metrics.isLandscape ? metrics.height * 0.62 : metrics.height * 0.48
        return min(max(target, 360), 720) + topInset
    }

    private func header(metrics: LayoutMetrics, topInset: CGFloat) -> some View {
        let height = backdropHeight(metrics, topInset: topInset)
        return ZStack(alignment: .bottom) {
            ArtworkImage(url: (shown.backdrop ?? shown.poster).flatMap { model.service?.imageURL($0, maxWidth: 1920) })
                .frame(height: height)
                .frame(maxWidth: .infinity)
                .clipped()
            LinearGradient(
                stops: [
                    .init(color: .black.opacity(0.4), location: 0),
                    .init(color: .clear, location: 0.25),
                    .init(color: .clear, location: 0.5),
                    .init(color: .black, location: 1),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            TitleWordmark(
                url: shown.logo.flatMap { model.service?.imageURL($0, maxWidth: 800) },
                title: shown.name,
                maxSize: metrics.logoSize,
                alignment: metrics.isWide ? .leading : .center
            )
            .frame(height: metrics.logoSize.height, alignment: .bottom)
            .padding(.horizontal, metrics.gutter)
            .frame(maxWidth: .infinity, alignment: metrics.isWide ? .leading : .center)
        }
        .frame(height: height)
    }

    private func body(metrics: LayoutMetrics) -> some View {
        VStack(alignment: metrics.isWide ? .leading : .center, spacing: 20) {
            facts
            HStack(spacing: 12) {
                Button {
                    Task { await play() }
                } label: {
                    HStack(spacing: 8) {
                        if resolving { ProgressView().tint(.black) } else { Image(systemName: "play.fill") }
                        Text(playLabel)
                    }
                    .frame(maxWidth: metrics.isWide ? 280 : .infinity)
                }
                .pillButton()
                .disabled(resolving)
                .accessibilityIdentifier("title-play")
                #if os(tvOS)
                .focused($playFocused)
                #endif
            }
            .frame(maxWidth: metrics.isWide ? 460 : .infinity, alignment: metrics.isWide ? .leading : .center)

            if let error {
                Text(error).font(.callout).foregroundStyle(.red)
            }

            if let overview = shown.overview, !overview.isEmpty {
                Text(overview)
                    .font(.system(size: LayoutMetrics.isTV ? 28 : 16))
                    .foregroundStyle(.white.opacity(0.85))
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: LayoutMetrics.isTV ? 1100 : 640, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("title-overview")
                    #if os(tvOS)
                    .focusable()
                    #endif
            }

            if !shown.genres.isEmpty {
                Text(shown.genres.joined(separator: ", "))
                    .font(.system(size: LayoutMetrics.isTV ? 22 : 14))
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, metrics.gutter)
        .padding(.top, 20)
        .frame(maxWidth: .infinity, alignment: metrics.isWide ? .leading : .center)
        #if os(tvOS)
        .defaultFocus($playFocused, true)
        #endif
    }

    private var playLabel: String {
        if shown.kind == .series { return "Play" }
        if let progress = shown.progress, progress > 0 { return "Resume" }
        return "Play"
    }

    private var facts: some View {
        let parts: [String] = [
            shown.year.map(String.init),
            shown.kind == .series ? "Series" : shown.runtimeMinutes.map { "\($0 / 60 > 0 ? "\($0 / 60) hr " : "")\($0 % 60) min" },
            shown.officialRating,
            shown.communityRating.map { String(format: "★ %.1f", $0) },
        ].compactMap { $0 }
        return Text(parts.joined(separator: "  ·  "))
            .font(.system(size: LayoutMetrics.isTV ? 24 : 15, weight: .medium))
            .foregroundStyle(.white.opacity(0.75))
    }

    private func play() async {
        guard let service = model.service else { return }
        resolving = true
        defer { resolving = false }
        do {
            let target = try await service.playTarget(for: shown)
            playback.play(target)
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
    }
}
