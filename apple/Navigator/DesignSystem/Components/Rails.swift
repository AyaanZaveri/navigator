import SwiftUI

/// A horizontally scrolling row of cards that starts at the gutter, snaps to
/// cards (unless `snaps` is off, as on Home, whose mobile rails scroll
/// freely), and lets lifted or zooming cards draw past its edges.
struct HorizontalRail<Item: Identifiable, Card: View>: View {
    let items: [Item]
    let metrics: LayoutMetrics
    var gutter: CGFloat? = nil
    var snaps = true
    @ViewBuilder let card: (Item) -> Card

    var body: some View {
        ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: metrics.railSpacing) {
                ForEach(items) { item in
                    card(item)
                }
            }
            .scrollTargetLayout()
        }
        .contentMargins(.horizontal, gutter ?? metrics.gutter, for: .scrollContent)
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
        .modifier(CardSnapping(enabled: snaps))
    }
}

private struct CardSnapping: ViewModifier {
    let enabled: Bool

    func body(content: Content) -> some View {
        if enabled {
            content.scrollTargetBehavior(.viewAligned)
        } else {
            content
        }
    }
}

/// A titled rail (`mobile/components/media/media-section.tsx`): the section
/// header at the gutter, 12 points above its cards. Identified as
/// `rail-<id>`; the cards keep their own identifiers.
struct MediaSection<Item: Identifiable, Card: View>: View {
    let title: String
    let id: String
    let metrics: LayoutMetrics
    let items: [Item]
    var gutter: CGFloat? = nil
    var snaps = true
    @ViewBuilder let card: (Item) -> Card

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.m) {
            SectionHeader(title: title, metrics: metrics)
                .padding(.horizontal, gutter ?? metrics.gutter)
            HorizontalRail(items: items, metrics: metrics, gutter: gutter, snaps: snaps, card: card)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("rail-\(id)")
        #if os(tvOS)
        .focusSection()
        #endif
    }
}
