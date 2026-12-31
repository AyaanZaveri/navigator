#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: platform.page-headers
/// The selected tab names the page on iPad. Page actions sit beside the
/// account pill when there is room on the trailing side of the tabs.
/// A phone has its tabs at the bottom, so it keeps a visible heading on its
/// first row, at the same size while the page scrolls.
struct TabRootTitleModifier: ViewModifier {
    let title: String
    /// The page's leading gutter, which the title lines up with.
    let gutter: CGFloat

    @Environment(\.horizontalSizeClass) private var sizeClass

    func body(content: Content) -> some View {
        content
            .navigationTitle(sizeClass == .regular ? title : "")
            .navigationBarTitleDisplayMode(.inline)
            // no system bar at all, and every page in the stack hides it too,
            // so it never toggles. on a phone, a title page being dragged away
            // brought this page's bar back at once, over the page in hand.
            // beside ipad's floating tab bar, a shown bar sometimes lays itself
            // out as a second row after a push or a dismiss. the page draws its
            // title and its buttons (`tabBarRowControls`) on that row itself.
            .toolbar(.hidden, for: .navigationBar)
            .overlay(alignment: .topLeading) {
                if sizeClass == .regular {
                    // Keep the page in the VoiceOver headings rotor even when
                    // the selected tab is an icon, as it is for Search.
                    Color.clear
                        .frame(height: 1)
                        .padding(.horizontal, gutter)
                        .accessibilityElement()
                        .accessibilityLabel(title)
                        .accessibilityAddTraits(.isHeader)
                        .allowsHitTesting(false)
                }
            }
    }

}

/// A phone's tab title at the leading edge of the row its buttons are on. It
/// keeps its size when the page scrolls: the buttons hold the row at 44
/// points, so a smaller title would give the page no more room.
private struct TabRootLabel: View {
    let title: String

    var body: some View {
        Text(title)
            .navigatorFont(.largeTitle)
            .lineLimit(1)
            .fixedSize(horizontal: true, vertical: false)
            .foregroundStyle(Palette.foreground)
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Where a tab root puts its buttons, which is where the system bar would.
/// Home draws the account pill over its artwork, and reads these to put it
/// in the same place as on Library and Downloads.
enum TabRootBar {
    /// The system bar's buttons sit on a 44-point row right under the status bar,
    /// as measured on iOS 27 on an iPhone 17 and a 13-inch iPad Pro, where
    /// the iPad's floating tab bar shares the row.
    static let rowHeight: CGFloat = 44
    /// Where the bar puts its leading and trailing items, from the safe
    /// area's edge, as measured on iOS 26 and 27.
    // fixed values, not a measurement: the item's window position moves with
    // every tab switch, push and pop, and measuring it under a pushed page fed
    // the padding back into the bar's layout until it never settled.
    static let compactMargin: CGFloat = 16
    static let regularMargin: CGFloat = 10

    /// 16 points on a phone, 10 on a full-screen iPad.
    static func margin(_ sizeClass: UserInterfaceSizeClass?) -> CGFloat {
        sizeClass == .regular ? regularMargin : compactMargin
    }

    /// The top tabs already reserve 20 points below the glass. Add four
    /// for a 24-point gap. A phone has its tabs at the bottom.
    static func contentGap(_ sizeClass: UserInterfaceSizeClass?, compact: CGFloat = Spacing.m) -> CGFloat {
        sizeClass == .regular ? Spacing.xs : compact
    }

    /// The air between the controls at the top (chips or a field) and the
    /// content they act on, on iPad.
    static let controlsGap: CGFloat = Spacing.xxxl
}

extension View {
    /// Puts controls on the page's top row: the tab bar's on iPad, the
    /// title's on a phone. A single group trails. On iPad TabBarRowSpacer
    /// moves the page action across when the tabs need room. The page's
    /// header draws them (`tabRootTitle` or `listPageHeader`), above its own
    /// layers, so they stay on top and take taps.
    func tabBarRowControls<Controls: View>(@ViewBuilder _ controls: () -> Controls) -> some View {
        modifier(TabBarRowControls(controls: controls()))
    }

    /// Draws the `tabBarRowControls` of the page inside, on a row whose top
    /// edge is `top` points from the top of the screen and `height` tall,
    /// `gutter` points in from both edges. Without `top` the row is right
    /// under the status bar.
    func tabBarRowControlsHost(top: CGFloat?, height: CGFloat, gutter: CGFloat, split: Bool = false) -> some View {
        overlayPreferenceValue(TabBarRowControlsKey.self, alignment: .topTrailing) { controls in
            if let controls {
                controls.view
                    .environment(\.splitTabBarControls, split)
                    .frame(height: height)
                    .padding(.horizontal, gutter)
                    .padding(.top, top ?? 0)
                    // measured from the top of the screen, as the tab bar is.
                    .ignoresSafeArea(edges: top == nil ? [] : .top)
            }
        }
    }
}

private extension EnvironmentValues {
    @Entry var splitTabBarControls = false
}

/// Leave the account pill anchored to the grid while the page menu changes sides.
struct TabBarRowSpacer: View {
    @Environment(\.splitTabBarControls) private var split

    var body: some View {
        if split { Spacer() }
    }
}

/// A page's tab bar row controls, on their way up to its header.
struct TabBarRowControlsBox {
    let view: AnyView
}

private struct TabBarRowControlsKey: PreferenceKey {
    static var defaultValue: TabBarRowControlsBox? { nil }
    static func reduce(value: inout TabBarRowControlsBox?, nextValue: () -> TabBarRowControlsBox?) {
        value = nextValue() ?? value
    }
}

private struct TabBarRowControls<Controls: View>: ViewModifier {
    let controls: Controls

    func body(content: Content) -> some View {
        content.preference(
            key: TabBarRowControlsKey.self,
            // the system bar's gap between its glass items.
            value: TabBarRowControlsBox(view: AnyView(HStack(spacing: Spacing.m) { controls }))
        )
    }
}

/// The soft scroll edge effect the hidden bar drew, so the grid fades under
/// the status bar and the page's top row instead of running into them. On a
/// phone the row holds the title. On iPad an empty bar is enough: the effect
/// covers the safe area above it, which the tab bar already makes.
private struct TabBarRowEdge: ViewModifier {
    let title: String
    let gutter: CGFloat

    @Environment(\.horizontalSizeClass) private var sizeClass

    func body(content: Content) -> some View {
        if sizeClass != .regular {
            content.modifier(PinnedOnTop {
                TabRootLabel(title: title)
                    .padding(.leading, max(gutter, TabRootBar.compactMargin))
                    .frame(maxWidth: .infinity, minHeight: TabRootBar.rowHeight, maxHeight: TabRootBar.rowHeight, alignment: .leading)
            })
        } else if #available(iOS 26, *) {
            content
                .safeAreaBar(edge: .top, spacing: 0) { Color.clear.frame(height: 0) }
                .scrollEdgeEffectStyle(.soft, for: .top)
        } else {
            content
        }
    }
}

/// Holds a view over a list, which scrolls under it and fades there.
struct PinnedOnTop<Bar: View>: ViewModifier {
    @ViewBuilder let bar: () -> Bar

    func body(content: Content) -> some View {
        if #available(iOS 26, *) {
            content.safeAreaBar(edge: .top, spacing: 0, content: bar)
                .scrollEdgeEffectStyle(.soft, for: .top)
        } else {
            content.safeAreaInset(edge: .top, spacing: 0) { bar().background(.bar) }
        }
    }
}

enum TabBarRow {
    /// The row's top edge: the tab bar's, under the status bar.
    @MainActor
    static var top: CGFloat {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        let window = scene?.keyWindow?.safeAreaInsets.top ?? 32
        return CGFloat(ArtworkToolbar.tabBarTop(windowTopInset: Double(window)))
    }
}

extension View {
    /// Names a tab root. A phone also shows the title. `buttons`
    /// is how many of its own the page puts beside the account pill on iPad.
    func tabRootTitle(_ title: String, buttons: Int = 1) -> some View {
        modifier(TabRootTitleHost(title: title, buttons: buttons))
    }
}

private struct TabRootTitleHost: ViewModifier {
    let title: String
    let buttons: Int
    @State private var width: CGFloat = 0
    @Environment(\.horizontalSizeClass) private var sizeClass
    // The five tabs measure 432 points at the default text size on iPadOS 27.
    // Reserve the full set even while the app checks for Live TV.
    @ScaledMetric(relativeTo: .body) private var tabScale: CGFloat = 1

    func body(content: Content) -> some View {
        // every tab root lays out with the poster grid's gutter.
        let gutter = PosterGridLayout(metrics: LayoutMetrics(size: CGSize(width: width, height: 0)), textScale: 1).gutter
        // Allow for the page's buttons, Ask and Account, with a gap between
        // the glass shapes and another next to the tabs.
        let tabWidth = 432 * max(1, tabScale)
        let room = (width - tabWidth) / 2 - gutter
        let split = room < CGFloat(buttons + 2) * TabRootBar.rowHeight + CGFloat(buttons + 1) * Spacing.m
        let regular = sizeClass == .regular
        content
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .modifier(TabRootTitleModifier(title: title, gutter: gutter))
            .modifier(TabBarRowEdge(title: title, gutter: gutter))
            // ipad: on the tab bar's row and the grid's gutter, so the page has one edge.
            // a phone: beside the title, at the margin home's pill has.
            .tabBarRowControlsHost(top: regular ? TabBarRow.top : nil, height: TabRootBar.rowHeight,
                                   gutter: regular ? gutter : TabRootBar.compactMargin, split: regular && split)
    }
}
#endif
