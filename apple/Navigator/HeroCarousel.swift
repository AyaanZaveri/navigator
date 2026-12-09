import NavigatorKit
import SwiftUI

/// Full-bleed featured titles. A paging scroll view on every platform: touch
/// swipes on iPhone and iPad, focus moves between slides on Apple TV. Each
/// slide is exactly one container width, so a resize keeps the selected
/// slide whole. The dot rail sits over the slides, as on mobile.
struct HeroCarousel: View {
    @Environment(HapticsService.self) private var haptics
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    let items: [MediaItem]
    let metrics: LayoutMetrics

    @State private var selection: String?

    /// Room the slides leave under their copy for the dot rail.
    private var controlsHeight: CGFloat {
        items.count > 1 ? 12 + ControlMetrics.railHeight : 0
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            ScrollView(.horizontal) {
                LazyHStack(spacing: 0) {
                    ForEach(items) { item in
                        HeroSlide(item: item, metrics: metrics, controlsHeight: controlsHeight, onFocus: { selection = item.id })
                            .containerRelativeFrame(.horizontal)
                            .id(item.id)
                    }
                }
                .scrollTargetLayout()
            }
            .scrollTargetBehavior(.paging)
            .scrollPosition(id: $selection, anchor: .leading)
            .scrollIndicators(.hidden)
            .accessibilityIdentifier("home-hero")

            if items.count > 1 {
                PageDots(count: items.count, index: selectedIndex) { index in
                    withAnimation(reduceMotion ? nil : Motion.select) { selection = items[index].id }
                }
                .padding(.bottom, metrics.heroBottomGap)
            }
        }
        .frame(height: metrics.heroHeight)
        .onAppear { if selection == nil { selection = items.first?.id } }
        .onChange(of: selection) { old, new in
            if old != nil, new != nil { haptics.play(.carousel) }
        }
    }

    private var selectedIndex: Int {
        items.firstIndex { $0.id == selection } ?? 0
    }
}

private struct HeroSlide: View {
    @Environment(AppModel.self) private var model
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.displayScale) private var displayScale

    let item: MediaItem
    let metrics: LayoutMetrics
    let controlsHeight: CGFloat
    let onFocus: () -> Void

    @State private var resolving = false

    #if os(tvOS)
    @FocusState private var focused: Bool
    #endif

    var body: some View {
        ZStack(alignment: .bottom) {
            artwork
            copy
                .padding(.horizontal, metrics.heroPadding)
                .padding(.bottom, metrics.heroBottomGap + controlsHeight)
                .frame(maxWidth: .infinity, alignment: metrics.isWide ? .leading : .center)
        }
        .frame(height: metrics.heroHeight)
    }

    private var zoomID: String { "hero-\(item.id)" }

    private var artwork: some View {
        ProgressiveArtwork(
            url: model.artworkURL(item.backdrop, points: max(metrics.width, metrics.heroHeight * 16 / 9), scale: displayScale),
            quality: .carousel,
            identity: item.id
        )
        .overlay { HeroBlend(wide: metrics.isWide, light: colorScheme == .light) }
        .frame(height: metrics.heroHeight)
        .frame(maxWidth: .infinity)
        .clipped()
        .zoomSource(zoomID, cornerRadius: 0)
    }

    private var copy: some View {
        VStack(alignment: metrics.isWide ? .leading : .center, spacing: 0) {
            TitleWordmark(
                url: item.logo.flatMap { model.service?.imageURL($0, maxWidth: 1280) },
                title: item.name,
                slot: CGSize(width: metrics.logoSize.width, height: (metrics.logoSize.height * 0.92).rounded()),
                alignment: metrics.isWide ? .bottomLeading : .bottom,
                canvasWidth: metrics.heroCopyWidth
            )
            .frame(height: metrics.logoSize.height, alignment: .bottom)

            MetadataLine(
                parts: HeroPresentation.metadata(for: item),
                role: metrics.isWide ? .metadataWide : .metadata,
                alignment: metrics.isWide ? .leading : .center
            )
            .padding(.top, metrics.heroIdentityGap)

            if metrics.isWide {
                Text(item.overview ?? "")
                    .textRole(LayoutMetrics.isTV ? .body.size(26) : .body)
                    .lineSpacing(6)
                    .foregroundStyle(Palette.OnArtwork.description)
                    .lineLimit(2)
                    .frame(maxWidth: metrics.heroCopyWidth, minHeight: 44, alignment: .topLeading)
                    .padding(.top, Spacing.m)
            }

            HStack(spacing: Spacing.m) {
                Button(action: open) {
                    ViewActionLabel()
                }
                .pillButton(.action, minWidth: ControlMetrics.pillMinWidth)
                .accessibilityLabel("View \(item.name)")
                .accessibilityIdentifier("hero-view-\(item.id)")
                #if os(tvOS)
                .focused($focused)
                #endif

                Button {
                    Task { await play() }
                } label: {
                    PlayActionLabel(isLoading: resolving)
                }
                .pillButton(.secondary)
                .disabled(resolving)
                .accessibilityLabel("Play \(item.name)")
                .accessibilityIdentifier("hero-play-\(item.id)")
            }
            .padding(.top, 18)
        }
        #if os(tvOS)
        .onChange(of: focused) { _, isFocused in if isFocused { onFocus() } }
        #endif
    }

    private func open() {
        haptics.play(.impact)
        router.open(.title(for: item), zoomSourceID: zoomID)
    }

    private func play() async {
        guard let service = model.service else { return }
        haptics.play(.impact)
        resolving = true
        defer { resolving = false }
        guard let target = try? await service.playTarget(for: item) else { return }
        router.open(.player(target))
    }
}

/// The hero's extra washes from `mobile/components/home/home-hero.tsx`: a
/// diagonal shade behind leading copy on wide windows, and in dark mode a
/// fade into the page background at the bottom edge.
private struct HeroBlend: View {
    let wide: Bool
    let light: Bool

    var body: some View {
        ZStack {
            if wide {
                let base = light ? Color.white : Color(hex: 0x0A0A0A)
                LinearGradient(
                    stops: [
                        .init(color: base.opacity(light ? 0.38 : 0.44), location: 0),
                        .init(color: base.opacity(light ? 0.14 : 0.16), location: 0.42),
                        .init(color: base.opacity(0), location: 1),
                    ],
                    startPoint: UnitPoint(x: 0, y: 0.7),
                    endPoint: UnitPoint(x: 0.8, y: 0.15)
                )
            }
            if !light {
                LinearGradient(
                    stops: [
                        .init(color: Palette.background.opacity(0), location: 0),
                        .init(color: Palette.background.opacity(0), location: 0.74),
                        .init(color: Palette.background.opacity(0.16), location: 0.89),
                        .init(color: Palette.background, location: 0.96),
                        .init(color: Palette.background, location: 1),
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
            }
        }
        .allowsHitTesting(false)
    }
}
