#if os(iOS)
import SwiftUI

/// The title of a tab root (Library, Downloads) on the same line as its bar
/// buttons, as the App Store's tab roots do, instead of a large title on a
/// row of its own under them.
///
/// At rest the large title is the bar's leading item, so the bar centers it
/// on the buttons' line inside its own margins. Once the content scrolls,
/// it gives way to the standard inline title in the middle of the bar. The
/// buttons stay in the bar, so sort and filters are a tap away anywhere in
/// a long grid, and the bar keeps the system's scroll edge effect.
///
/// No native placement does this: `ToolbarItemPlacement.largeTitle` (iOS
/// 26) replaces the large title's content but keeps it on its own row, and
/// UIKit's inline large title mode never collapses.
struct TabRootTitleModifier: ViewModifier {
    let title: String
    /// Whether the content has scrolled away from the top.
    let collapsed: Bool
    /// The page's leading gutter, which the title lines up with.
    let gutter: CGFloat

    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Where the bar puts its leading item, from the window's edge.
    @State private var barMargin: CGFloat = 0

    func body(content: Content) -> some View {
        content
            // the title still names the screen for VoiceOver and the back button of pushed pages.
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if #available(iOS 26, *) {
                    ToolbarItem(placement: .topBarLeading) { large }
                        .sharedBackgroundVisibility(.hidden)
                    ToolbarItem(placement: .principal) { inline }
                        .sharedBackgroundVisibility(.hidden)
                } else {
                    ToolbarItem(placement: .topBarLeading) { large }
                    ToolbarItem(placement: .principal) { inline }
                }
            }
            .animation(reduceMotion ? nil : Motion.easeOut(0.2), value: showsInline)
    }

    /// iPad keeps the large title: its tab bar fills the middle of the bar,
    /// where the inline title would go.
    private var showsInline: Bool { collapsed && sizeClass != .regular }

    private var large: some View {
        Text(title)
            .navigatorFont(.largeTitle)
            .foregroundStyle(Palette.foreground)
            .lineLimit(1)
            // the bar row does not grow, so the title shrinks rather than clips at large text sizes.
            .minimumScaleFactor(0.7)
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            .fixedSize(horizontal: true, vertical: false)
            // the bar's margin is narrower than the page gutter on wide windows; make up the rest.
            .padding(.leading, max(0, gutter - barMargin))
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minX } action: { barMargin = $0 }
            .opacity(showsInline ? 0 : 1)
            .accessibilityAddTraits(.isHeader)
            .accessibilityHidden(showsInline)
    }

    private var inline: some View {
        Text(title)
            .navigatorFont(.navigationTitle)
            .foregroundStyle(Palette.foreground)
            .lineLimit(1)
            .opacity(showsInline ? 1 : 0)
            .accessibilityAddTraits(.isHeader)
            .accessibilityHidden(!showsInline)
    }
}

/// Reports from a tab root's scroll view whether it has left the top, for
/// `TabRootTitleModifier` higher up.
struct TabRootCollapsedKey: PreferenceKey {
    static let defaultValue = false
    static func reduce(value: inout Bool, nextValue: () -> Bool) {
        value = value || nextValue()
    }
}

extension View {
    /// Puts `title` on the bar's line, collapsing to the inline title once
    /// a scroll view inside reports `tabRootCollapses(_:)`.
    func tabRootTitle(_ title: String) -> some View {
        modifier(TabRootTitleHost(title: title))
    }

    /// Tells the tab root title whether this scroll view has left the top.
    func tabRootCollapses(_ collapsed: Bool) -> some View {
        preference(key: TabRootCollapsedKey.self, value: collapsed)
    }
}

private struct TabRootTitleHost: ViewModifier {
    let title: String
    @State private var collapsed = false
    @State private var width: CGFloat = 0

    func body(content: Content) -> some View {
        // Library and Downloads both lay out with the poster grid's gutter.
        let gutter = PosterGridLayout(metrics: LayoutMetrics(size: CGSize(width: width, height: 0)), textScale: 1).gutter
        content
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .onPreferenceChange(TabRootCollapsedKey.self) { collapsed = $0 }
            .modifier(TabRootTitleModifier(title: title, collapsed: collapsed, gutter: gutter))
    }
}
#endif
