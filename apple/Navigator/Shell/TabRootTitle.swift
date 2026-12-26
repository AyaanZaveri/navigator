#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: platform.page-headers
/// The title of a tab root (Library, Live TV, Downloads, Search) on the same line as its bar
/// buttons, as the App Store's tab roots do, instead of a large title on a
/// row of its own under them.
///
/// At rest the large title is the bar's leading item, so the bar centers it
/// on the buttons' line inside its own margins. Once the content scrolls,
/// it shrinks to the inline title's size where it stands, at the leading
/// edge as Android keeps its title, rather than moving to the middle of the
/// bar, where the wide trailing buttons crowd it. The buttons stay in the
/// bar, so sort and filters are a tap away anywhere in a long grid, and the
/// bar keeps the system's scroll edge effect.
///
/// No native placement does this: `ToolbarItemPlacement.largeTitle` (iOS
/// 26) replaces the large title's content but keeps it on its own row, and
/// UIKit's inline large title mode never collapses.
///
/// On iPad the title sits on the floating tab bar's row too, in the empty
/// space before the tabs, across from the buttons. A row of its own under
/// the tab bar pushed the content down and only repeated the tab's name.
/// The system bar is hidden there, so the page draws the title and its
/// buttons (`tabBarRowControls`) at the content's gutter, and the page has
/// one edge on both sides.
struct TabRootTitleModifier: ViewModifier {
    let title: String
    /// Whether the content has scrolled away from the top.
    let collapsed: Bool
    /// The page's leading gutter, which the title lines up with.
    let gutter: CGFloat
    /// The page's width, which the iPad title shares with the tab bar.
    let width: CGFloat

    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content
            // no system title: the leading item is the title at rest and once
            // scrolled, so it never jumps to the middle of the bar.
            .navigationTitle("")
            .navigationBarTitleDisplayMode(.inline)
            // ipad: no system bar at all. a shown bar beside the floating tab
            // bar sometimes lays itself out as a second row under it after a
            // push or a dismiss, which drops the buttons a row lower. every
            // page in the stack hides it on ipad, so it never toggles, and the
            // page draws its buttons on the tab bar's row (`tabBarRowControls`).
            .toolbar(sizeClass == .regular ? .hidden : .automatic, for: .navigationBar)
            .toolbar {
                if sizeClass != .regular {
                    if #available(iOS 26, *) {
                        ToolbarItem(placement: .topBarLeading) { barTitle }
                            .sharedBackgroundVisibility(.hidden)
                    } else {
                        ToolbarItem(placement: .topBarLeading) { barTitle }
                    }
                }
            }
            .overlay(alignment: .topLeading) {
                if sizeClass == .regular, room >= Self.minRoom {
                    label
                        .frame(maxWidth: room, alignment: .leading)
                        .frame(height: TabRootBar.rowHeight)
                        .padding(.leading, gutter)
                        // one line with the tabs and the buttons, large or small: a
                        // title a few points under it looks dropped, and it takes
                        // the air over the page's first controls.
                        .padding(.top, TabBarRow.top)
                        .allowsHitTesting(false)
                        // measured from the top of the screen, as the tab bar is.
                        .ignoresSafeArea(edges: .top)
                }
            }
            .animation(reduceMotion ? nil : Motion.easeOut(0.2), value: collapsed)
    }

    /// iPad: the space between the gutter and the centered tab bar.
    private var room: CGFloat { width / 2 - Self.tabBarHalfWidth - Spacing.m - gutter }
    /// Half the floating tab bar with all five tabs, as measured on iPadOS 27.
    // fixed, as the system does not report it. without Live TV the bar is
    // narrower, which only leaves the title more air.
    private static let tabBarHalfWidth: CGFloat = 216
    /// Under this the title would be too small to read. The selected tab
    /// names the page anyway, so a narrow window leaves it out.
    private static let minRoom: CGFloat = 104

    private var barTitle: some View {
        label
            .fixedSize(horizontal: true, vertical: false)
            // the bar's margin is narrower than the page gutter on wide windows; make up the rest, never more.
            .padding(.leading, min(gutter, max(0, gutter - TabRootBar.compactMargin)))
    }

    /// The title at the leading edge: large at rest, the inline title's size
    /// once scrolled. The two sizes cross-fade while each scales toward the
    /// other from the leading edge, so the title reads as one word shrinking
    /// in place.
    private var label: some View {
        ZStack(alignment: .leading) {
            Text(title)
                .navigatorFont(.largeTitle)
                .lineLimit(1)
                // the bar row does not grow, so the title shrinks rather than clips at large text sizes.
                .minimumScaleFactor(0.7)
                .opacity(collapsed ? 0 : 1)
                .scaleEffect(collapsed ? Self.inlineScale : 1, anchor: .leading)
                // a little blur on the size going away hides the moment both words show.
                .blur(radius: collapsed ? Self.fadeBlur : 0)
            Text(title)
                .navigatorFont(.navigationTitle)
                .lineLimit(1)
                .opacity(collapsed ? 1 : 0)
                .scaleEffect(collapsed ? 1 : 1 / Self.inlineScale, anchor: .leading)
                .blur(radius: collapsed ? 0 : Self.fadeBlur)
        }
        .foregroundStyle(Palette.foreground)
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
        // one heading, whichever size shows.
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityAddTraits(.isHeader)
    }

    /// The inline title's size over the large title's, so each size scales
    /// to the other's.
    private static let inlineScale = TypeRole.navigationTitle.size / TypeRole.largeTitle.size
    private static let fadeBlur: CGFloat = 2
}

/// Where a tab root's bar puts its buttons. Home hides its bar and draws
/// the account pill itself, so it reads these to put the pill in the same
/// place as on Library and Downloads.
enum TabRootBar {
    /// The bar's buttons sit on a 44-point row right under the status bar,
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

    /// The air over a tab root's first row. The iPad's tab bar keeps 20
    /// points clear under it, so there this makes 32, the same as
    /// `controlsGap` leaves under the controls.
    static let contentGap: CGFloat = Spacing.m

    /// The air between the controls at the top (chips or a field) and the
    /// content they act on, on iPad.
    static let controlsGap: CGFloat = Spacing.xxxl
}

extension View {
    /// Puts `controls` on the iPad floating tab bar's row, at the trailing
    /// edge, where the hidden navigation bar would put its trailing items.
    /// The page's header draws them (`tabRootTitle` or `listPageHeader`),
    /// above its own layers, so they stay on top and take taps. Nothing on
    /// a phone, whose pages keep their buttons in the system bar.
    func tabBarRowControls<Controls: View>(@ViewBuilder _ controls: () -> Controls) -> some View {
        modifier(TabBarRowControls(controls: controls()))
    }

    /// Draws the `tabBarRowControls` of the page inside, on a row whose top
    /// edge is `top` points from the top of the screen and `height` tall,
    /// `trailing` points in from the trailing edge.
    func tabBarRowControlsHost(top: CGFloat, height: CGFloat, trailing: CGFloat) -> some View {
        overlayPreferenceValue(TabBarRowControlsKey.self, alignment: .topTrailing) { controls in
            if let controls {
                controls.view
                    .frame(height: height)
                    .padding(.trailing, trailing)
                    .padding(.top, top)
                    // measured from the top of the screen, as the tab bar is.
                    .ignoresSafeArea(edges: .top)
            }
        }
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

    @Environment(\.horizontalSizeClass) private var sizeClass

    func body(content: Content) -> some View {
        content.preference(
            key: TabBarRowControlsKey.self,
            // the bar's gap between its glass items.
            value: sizeClass == .regular ? TabBarRowControlsBox(view: AnyView(HStack(spacing: Spacing.m) { controls })) : nil
        )
    }
}

/// iPad: the soft scroll edge effect the hidden bar drew, so the grid
/// fades under the status bar, the tab bar and the page's buttons instead
/// of running into them. An empty bar is enough: the effect covers the
/// safe area above it, which the tab bar already makes.
private struct TabBarRowEdge: ViewModifier {
    @Environment(\.horizontalSizeClass) private var sizeClass

    func body(content: Content) -> some View {
        if #available(iOS 26, *), sizeClass == .regular {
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
        // every tab root lays out with the poster grid's gutter.
        let gutter = PosterGridLayout(metrics: LayoutMetrics(size: CGSize(width: width, height: 0)), textScale: 1).gutter
        content
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .onPreferenceChange(TabRootCollapsedKey.self) { collapsed = $0 }
            .modifier(TabRootTitleModifier(title: title, collapsed: collapsed, gutter: gutter, width: width))
            .modifier(TabBarRowEdge())
            // ipad: the page's buttons on the tab bar's row, on the grid's gutter, so the page has one edge.
            .tabBarRowControlsHost(top: TabBarRow.top, height: TabRootBar.rowHeight, trailing: gutter)
    }
}
#endif
