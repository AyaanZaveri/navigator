import SwiftUI

/// A horizontally scrolling row of cards that starts at the gutter, snaps to
/// cards, and lets lifted or zooming cards draw past its edges.
struct HorizontalRail<Item: Identifiable, Card: View>: View {
    let items: [Item]
    let metrics: LayoutMetrics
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
        .contentMargins(.horizontal, metrics.gutter, for: .scrollContent)
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
        .scrollTargetBehavior(.viewAligned)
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
    @ViewBuilder let card: (Item) -> Card

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.m) {
            SectionHeader(title: title, metrics: metrics)
                .padding(.horizontal, metrics.gutter)
            HorizontalRail(items: items, metrics: metrics, card: card)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("rail-\(id)")
        #if os(tvOS)
        .focusSection()
        #endif
    }
}
