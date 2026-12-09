import NavigatorKit
import SwiftUI

/// Full-bleed featured titles. A paging scroll view on every platform: touch
/// swipes on iPad, focus moves between slides on Apple TV. Each slide is
/// exactly one container width, so a resize keeps the selected slide whole.
struct HeroCarousel: View {
    let items: [MediaItem]
    let metrics: LayoutMetrics
    let topInset: CGFloat

    @State private var selection: String?

    var body: some View {
        VStack(spacing: 16) {
            ScrollView(.horizontal) {
                LazyHStack(spacing: 0) {
                    ForEach(items) { item in
                        HeroSlide(item: item, metrics: metrics, height: metrics.heroHeight + topInset, onFocus: { selection = item.id })
                            .containerRelativeFrame(.horizontal)
                            .id(item.id)
                    }
                }
                .scrollTargetLayout()
            }
            .scrollTargetBehavior(.paging)
            .scrollPosition(id: $selection, anchor: .leading)
            .scrollIndicators(.hidden)
            .frame(height: metrics.heroHeight + topInset)
            .accessibilityIdentifier("home-hero")

            if items.count > 1 {
                PageDots(count: items.count, index: items.firstIndex { $0.id == selection } ?? 0) { index in
                    withAnimation(.timingCurve(0.23, 1, 0.32, 1, duration: 0.22)) { selection = items[index].id }
                }
            }
        }
        .onAppear { if selection == nil { selection = items.first?.id } }
    }
}

private struct HeroSlide: View {
    @Environment(AppModel.self) private var model
    @Environment(PlaybackController.self) private var playback
    let item: MediaItem
    let metrics: LayoutMetrics
    let height: CGFloat
    let onFocus: () -> Void

    #if os(tvOS)
    @FocusState private var focused: Bool
    #endif

    var body: some View {
        ZStack(alignment: .bottom) {
            ArtworkImage(url: item.backdrop.flatMap { model.service?.imageURL($0, maxWidth: 1920) })
                .frame(height: height)
                .frame(maxWidth: .infinity)
                .clipped()
            LinearGradient(
                stops: [
                    .init(color: .black.opacity(0.45), location: 0),
                    .init(color: .clear, location: 0.22),
                    .init(color: .clear, location: 0.45),
                    .init(color: .black.opacity(0.7), location: 0.78),
                    .init(color: .black, location: 1),
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            copy
                .padding(.horizontal, metrics.gutter)
                .padding(.bottom, LayoutMetrics.isTV ? 40 : 8)
                .frame(maxWidth: .infinity, alignment: metrics.isWide ? .leading : .center)
        }
        .frame(height: height)
    }

    private var copy: some View {
        VStack(alignment: metrics.isWide ? .leading : .center, spacing: metrics.isWide ? 16 : 12) {
            TitleWordmark(
                url: item.logo.flatMap { model.service?.imageURL($0, maxWidth: 800) },
                title: item.name,
                maxSize: metrics.logoSize,
                alignment: metrics.isWide ? .leading : .center
            )
            .frame(height: metrics.logoSize.height, alignment: .bottom)

            Text(metadataLine)
                .font(.system(size: LayoutMetrics.isTV ? 24 : 15, weight: .medium))
                .foregroundStyle(.white.opacity(0.75))

            if metrics.isWide, let overview = item.overview {
                Text(overview)
                    .font(.system(size: LayoutMetrics.isTV ? 26 : 15))
                    .foregroundStyle(.white.opacity(0.85))
                    .lineLimit(3)
                    .frame(maxWidth: LayoutMetrics.isTV ? 900 : 520, alignment: .leading)
            }

            HStack(spacing: 12) {
                NavigationLink(value: item) {
                    HStack(spacing: 6) {
                        Text("View")
                        Image(systemName: "arrow.right").font(.system(size: 17, weight: .semibold))
                    }
                }
                .pillButton()
                .accessibilityIdentifier("hero-view-\(item.id)")
                #if os(tvOS)
                .focused($focused)
                #endif

                Button {
                    Task { await play() }
                } label: {
                    Label("Play", systemImage: "play.fill")
                }
                .pillButton(prominent: false)
                .accessibilityIdentifier("hero-play-\(item.id)")
            }
            .padding(.vertical, 6)
        }
        #if os(tvOS)
        .onChange(of: focused) { _, isFocused in if isFocused { onFocus() } }
        #endif
    }

    private var metadataLine: String {
        var parts = [item.kind == .series ? "Series" : "Movie"]
        parts += item.genres.prefix(2)
        if let rating = item.officialRating { parts.append(rating) }
        return parts.joined(separator: "  ·  ")
    }

    private func play() async {
        guard let service = model.service, let target = try? await service.playTarget(for: item) else { return }
        playback.play(target)
    }
}

private struct PageDots: View {
    let count: Int
    let index: Int
    let select: (Int) -> Void

    var body: some View {
        HStack(spacing: 8) {
            ForEach(0..<count, id: \.self) { dot in
                Capsule()
                    .fill(Color.white.opacity(dot == index ? 1 : 0.35))
                    .frame(width: dot == index ? 20 : 6, height: 6)
                    #if os(iOS)
                    .onTapGesture { select(dot) }
                    #endif
            }
        }
        .animation(.timingCurve(0.23, 1, 0.32, 1, duration: 0.22), value: index)
        .frame(height: 44)
        .padding(.horizontal, 12)
        .frame(maxWidth: .infinity)
        .accessibilityElement()
        .accessibilityLabel("Featured title \(index + 1) of \(count)")
        .accessibilityIdentifier("hero-dots")
    }
}
