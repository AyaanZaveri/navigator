import NavigatorKit
import SwiftUI

/// The shell: Home, Search, Downloads on iOS, and Settings, each with its own
/// navigation stack.
///
/// Why the system `TabView` and not a custom floating bar: the mobile app
/// draws its own floating pill only on Android, because the Material bottom
/// navigation view cannot float. On iOS it uses native tabs (`NativeTabs`),
/// which on iOS 26 is the floating Liquid Glass tab bar. SwiftUI's `TabView`
/// is that same bar: it floats and adopts Liquid Glass on iOS 26 with no
/// code, keeps the solid bar on iOS 18, becomes the top tab bar on iPad and
/// the focus-driven top bar on Apple TV, and brings keyboard, VoiceOver and
/// scroll-edge behavior for free. `.tabBarOnly` keeps iPad from turning it
/// into a sidebar, as `sidebarAdaptable={false}` does on mobile. On iPad the
/// bar is forced compact, so it matches the iPhone bar at the bottom instead
/// of the text-only bar at the top.
struct MainTabView: View {
    @Environment(AppRouter.self) private var router
    /// What the bar shows as selected. It follows the router's tab, and
    /// snaps back from the ship in the same update, so the ship's empty
    /// page never shows.
    @State private var selection = ShellTab.app(.home)
    #if os(iOS)
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(HapticsService.self) private var haptics
    @State private var askContexts = AskContextTracker()
    @State private var askShown = false
    /// The title Ask Navigator opened over, held while it is open.
    @State private var askContext = AskContext.none
    /// The window's real size class, handed back to each tab's pages.
    @Environment(\.horizontalSizeClass) private var windowSizeClass
    #endif

    var body: some View {
        TabView(selection: $selection) {
            Tab(value: ShellTab.app(.home)) {
                TabStack(tab: .home, sizeClass: pageSizeClass) { HomeView() }
            } label: {
                TabLabel(tab: .home, selected: router.tab == .home)
            }
            .accessibilityIdentifier(AppTab.home.accessibilityIdentifier)

            Tab(value: ShellTab.app(.search)) {
                TabStack(tab: .search, sizeClass: pageSizeClass) { SearchView() }
            } label: {
                TabLabel(tab: .search, selected: router.tab == .search)
            }
            .accessibilityIdentifier(AppTab.search.accessibilityIdentifier)

            #if os(iOS)
            Tab(value: ShellTab.app(.downloads)) {
                TabStack(tab: .downloads, sizeClass: pageSizeClass) { DownloadsScreen() }
            } label: {
                TabLabel(tab: .downloads, selected: router.tab == .downloads)
            }
            // How many files are still on their way.
            .badge(downloads.records(for: app.downloadAccount).filter { $0.state != .ready }.count)
            .accessibilityIdentifier(AppTab.downloads.accessibilityIdentifier)
            #endif

            Tab(value: ShellTab.app(.settings)) {
                TabStack(tab: .settings, sizeClass: pageSizeClass) { SettingsView() }
            } label: {
                TabLabel(tab: .settings, selected: router.tab == .settings)
            }
            .accessibilityIdentifier(AppTab.settings.accessibilityIdentifier)

            #if os(iOS)
            if AskAvailability.current != .unsupported {
                Tab(value: ShellTab.ask, role: AskNavigatorTabIcon.role) {
                    Color.clear
                } label: {
                    Label { Text("Ask Navigator") } icon: { Image(uiImage: AskNavigatorTabIcon.image) }
                }
                .accessibilityIdentifier("ask-navigator")
            }
            #endif
        }
        .tabViewStyle(.tabBarOnly)
        #if os(iOS)
        // compact makes ipad draw the iphone bar: icons with titles at the
        // bottom and the ship on its own. the top text-only bar looked messy
        // over the artwork. each tab gets the real size class back below.
        .environment(\.horizontalSizeClass, .compact)
        #endif
        .tint(Palette.foreground)
        .onChange(of: router.tab, initial: true) { _, tab in selection = .app(tab) }
        .onChange(of: selection) { _, tab in select(tab) }
        #if os(iOS)
        .background { DownloadFinishHaptic() }
        .environment(askContexts)
        .askNavigatorCover(isPresented: $askShown, context: askContext)
        #endif
        #if DEBUG
        .openingLaunchTitle(with: router)
        #endif
    }
}

extension MainTabView {
    /// The size class the tabs' pages see: the window's own on iOS, so
    /// iPad layouts, sheets and split lists stay regular under the compact
    /// bar. Other platforms keep the environment as it is.
    private var pageSizeClass: UserInterfaceSizeClass? {
        #if os(iOS)
        windowSizeClass
        #else
        nil
        #endif
    }

    /// Picking a tab moves the router there. Picking the ship opens Ask
    /// Navigator and leaves the current tab selected.
    private func select(_ tab: ShellTab) {
        switch tab {
        case let .app(tab):
            router.tab = tab
        case .ask:
            selection = .app(router.tab)
            #if os(iOS)
            haptics.play(.selection)
            askContext = askContexts.current
            // the overlay fades itself in instead of the system slide
            var transaction = Transaction()
            transaction.disablesAnimations = true
            withTransaction(transaction) { askShown = true }
            #endif
        }
    }
}

/// The tab's symbol and title. The symbol variant is set explicitly, because
/// the system would otherwise fill every tab icon.
private struct TabLabel: View {
    let tab: AppTab
    let selected: Bool

    var body: some View {
        Label(tab.title, systemImage: tab.systemImage(selected: selected))
            .environment(\.symbolVariants, .none)
    }
}

/// One tab's navigation stack. It owns the tab's zoom namespace and maps
/// every pushed `RoutePush` to its screen.
private struct TabStack<Root: View>: View {
    @Environment(AppRouter.self) private var router
    @Namespace private var zoom

    let tab: AppTab
    /// The window's size class, or nil to leave the environment alone.
    let sizeClass: UserInterfaceSizeClass?
    @ViewBuilder let root: Root

    var body: some View {
        NavigationStack(path: router.path(for: tab)) {
            root
                .navigationBackground()
                .navigationDestination(for: RoutePush.self) { push in
                    RouteDestination(push: push)
                }
        }
        .environment(\.zoomNamespace, zoom)
        .modifier(SizeClassRestore(sizeClass: sizeClass))
    }
}

/// Puts the window's size class back under the compact tab bar.
private struct SizeClassRestore: ViewModifier {
    let sizeClass: UserInterfaceSizeClass?

    func body(content: Content) -> some View {
        if let sizeClass {
            content.environment(\.horizontalSizeClass, sizeClass)
        } else {
            content
        }
    }
}
