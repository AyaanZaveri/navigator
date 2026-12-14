import NavigatorKit
import SwiftUI

// parity: streams.filters
/// The quality filter pane: one group per kind of fact the versions carry,
/// then "Show N streams" and Clear (`stream-results-screen.tsx`).
struct StreamFilterPane: View {
    let groups: [StreamFilterGroup]
    @Binding var selected: Set<String>
    let resultCount: Int
    let contentWidth: CGFloat
    let showsHeading: Bool
    /// The actions sit at the foot of this height when the groups are short.
    var minHeight: CGFloat = 0
    let apply: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.xl) {
            if showsHeading {
                Text("Filters")
                    .navigatorFont(.railTitle)
                    .foregroundStyle(Palette.foreground)
                    .accessibilityAddTraits(.isHeader)
            }
            if groups.isEmpty {
                Text("No quality filters available for these streams.")
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
            }
            ForEach(groups, id: \.label) { group in
                VStack(alignment: .leading, spacing: Spacing.s) {
                    Text(group.label)
                        .navigatorFont(TypeRole.bodyMedium.face(.semibold))
                        .foregroundStyle(Palette.foreground)
                        .accessibilityAddTraits(.isHeader)
                    FlowLayout(spacing: Spacing.s) {
                        ForEach(group.options) { option in
                            StreamFilterChip(option: option, selected: selected.contains(option.id)) {
                                if selected.contains(option.id) { selected.remove(option.id) } else { selected.insert(option.id) }
                            }
                        }
                    }
                }
            }
            Spacer(minLength: 0)
            StreamFilterActions(
                count: resultCount,
                active: !selected.isEmpty,
                contentWidth: contentWidth,
                fontScale: TypeRole.body.fontScale(at: dynamicTypeSize),
                apply: apply,
                clear: { selected = [] }
            )
            .padding(.top, Spacing.xs)
        }
        .frame(minHeight: max(0, minHeight), alignment: .top)
    }
}

/// A quality toggle (`stream-filter-chip.tsx`): a 48-point capsule whose
/// check slot opens to 22 points as it turns on, so the row reflows like
/// the web filter. Selected chips invert to the action glass.
///
/// Each part keeps its own timing, as on mobile: the slot opens on a
/// 0.35-second spring, the check fades in 200 ms (out in 150 ms, before the
/// label slides back over it) and the glass color cross-fades in 250 ms.
struct StreamFilterChip: View {
    let option: StreamFilterGroup.Option
    let selected: Bool
    let toggle: () -> Void

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.usesLiquidGlass) private var usesLiquidGlass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(HapticsService.self) private var haptics

    private static let slot = Animation.spring(duration: 0.35, bounce: 0)
    private static let color = Animation.easeInOut(duration: 0.25)

    var body: some View {
        let action = Palette.Action.colors(for: colorScheme)
        let ink = selected ? action.label : Palette.foreground
        Button {
            haptics.play(.selection)
            withAnimation(reduceMotion ? nil : Self.slot) { toggle() }
        } label: {
            HStack(spacing: 0) {
                LucideIcon(.check, size: 16, strokeWidth: 2.5)
                    .foregroundStyle(ink)
                    .opacity(selected ? 1 : 0)
                    .offset(x: selected || reduceMotion ? 0 : -4)
                    .animation(reduceMotion ? nil : .easeOut(duration: selected ? 0.2 : 0.15), value: selected)
                    .frame(width: selected ? 22 : 0, alignment: .leading)
                    .clipped()
                if StreamFormat.logoKey(option.id) != nil {
                    StreamFormatLogo(format: option.id, color: ink, lightInk: (colorScheme == .dark) != selected)
                } else {
                    Text(option.label)
                        .navigatorFont(TypeRole.control.face(.semibold))
                        .foregroundStyle(ink)
                        .lineLimit(1)
                }
            }
            .padding(.horizontal, Spacing.l)
            .padding(.vertical, Spacing.s)
            .frame(minWidth: ControlMetrics.minHeight, minHeight: ControlMetrics.minHeight)
            .contentShape(Capsule())
            // The label and slot keep the spring; only the glass takes the
            // slower color fade.
            .animation(reduceMotion ? nil : Self.slot, value: selected)
            .glassSurface(
                in: Capsule(),
                tint: selected ? action.fill : nil,
                interactive: true,
                appearance: selected ? action.glassScheme : nil,
                fallback: .fill(selected ? action.fill : Palette.muted)
            )
            .animation(reduceMotion ? nil : Self.color, value: selected)
        }
        .cardButton(pressScale: !usesLiquidGlass)
        .accessibilityLabel(option.label)
        .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
        .accessibilityIdentifier("stream-filter-\(option.id)")
    }
}

/// "Show N streams" with Clear beside it (or under it at large text). Clear
/// slides out of a collapsing slot only while a filter is on.
struct StreamFilterActions: View {
    let count: Int
    let active: Bool
    let contentWidth: CGFloat
    let fontScale: Double
    let apply: () -> Void
    let clear: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(HapticsService.self) private var haptics

    private static let ease = Animation.timingCurve(0.23, 1, 0.32, 1, duration: 0.24)

    var body: some View {
        let layout = StreamLayout.filterActions(contentWidth: Double(contentWidth), fontScale: fontScale)
        let layoutView = layout.inline ? AnyLayout(HStackLayout(spacing: active ? Spacing.s : 0)) : AnyLayout(VStackLayout(spacing: active ? Spacing.s : 0))
        layoutView {
            Button {
                haptics.play(.selection)
                apply()
            } label: {
                Text("Show \(count) stream\(count == 1 ? "" : "s")")
                    .frame(maxWidth: .infinity)
            }
            .pillButton(.action)
            .accessibilityIdentifier("stream-show-results")

            Button {
                haptics.play(.selection)
                withAnimation(reduceMotion ? nil : Self.ease) { clear() }
            } label: {
                Text("Clear")
                    .navigatorFont(TypeRole.notice.face(.semibold))
                    .frame(maxWidth: layout.inline ? nil : .infinity)
            }
            .pillButton(.secondary)
            .frame(width: layout.inline ? (active ? layout.clearWidth : 0) : nil, height: layout.inline ? nil : (active ? nil : 0))
            .opacity(active ? 1 : 0)
            .clipped()
            .allowsHitTesting(active)
            .accessibilityHidden(!active)
            .accessibilityLabel("Clear filters")
            .accessibilityIdentifier("stream-clear-filters")
        }
        .animation(reduceMotion ? nil : Self.ease, value: active)
    }
}
