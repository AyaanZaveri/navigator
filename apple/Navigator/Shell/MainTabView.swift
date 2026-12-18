import NavigatorKit
import SwiftUI

// parity: platform.tab-shell
/// The shell: Home, Library, Downloads and Search on iOS (Home, Search and
/// Settings on Apple TV), each with its own navigation stack. Settings opens
/// from the account button on iOS.
///
/// Why the system `TabView` and not a custom floating bar: the mobile app
/// draws its own floating pill only on Android, because the Material bottom
/// navigation view cannot float. On iOS it uses native tabs (`NativeTabs`),
/// which on iOS 26 is the floating Liquid Glass tab bar. SwiftUI's `TabView`
/// is that same bar: it floats and adopts Liquid Glass on iOS 26 with no
/// code, keeps the solid bar on iOS 18, becomes the top tab bar on iPad and
/// the focus-driven top bar on Apple TV, and brings keyboard, VoiceOver and
/// scroll-edge behavior for free. `.tabBarOnly` keeps iPad from turning it
/// into a sidebar, as `sidebarAdaptable={false}` does on mobile.
struct MainTabView: View {
    @Environment(AppRouter.self) private var router
    /// Restore the router's tab in the same update that opens Ask Navigator.
    /// This keeps the empty page behind the action off screen.
    @State private var selection = ShellTab.app(.home)
    #if os(iOS)
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    @Environment(HapticsService.self) private var haptics
    @Environment(AppSettings.self) private var settings
    @State private var askContexts = AskContextTracker()
    @State private var askShown = false
    /// The title Ask Navigator opened over, held while it is open.
    @State private var askContext = AskContext.none
    /// The Ask button sits at the bottom on iPhone and in the top bar on iPad.
    @Environment(\.horizontalSizeClass) private var sizeClass
    #endif

    var body: some View {
        TabView(selection: $selection) {
            Tab(value: ShellTab.app(.home)) {
                TabStack(tab: .home) { HomeView() }
            } label: {
                TabLabel(tab: .home, selected: router.tab == .home)
            }
            .accessibilityIdentifier(AppTab.home.accessibilityIdentifier)

            #if os(iOS)
            Tab(value: ShellTab.app(.library)) {
                TabStack(tab: .library) { LibraryScreen() }
            } label: {
                TabLabel(tab: .library, selected: router.tab == .library)
            }
            .accessibilityIdentifier(AppTab.library.accessibilityIdentifier)

            Tab(value: ShellTab.app(.downloads)) {
                TabStack(tab: .downloads) { DownloadsScreen() }
            } label: {
                TabLabel(tab: .downloads, selected: router.tab == .downloads)
            }
            // How many files are still on their way.
            .badge(downloads.records(for: app.downloadAccount).filter { $0.state != .ready }.count)
            .accessibilityIdentifier(AppTab.downloads.accessibilityIdentifier)
            #endif

            Tab(value: ShellTab.app(.search)) {
                TabStack(tab: .search) { SearchView() }
            } label: {
                TabLabel(tab: .search, selected: router.tab == .search)
            }
            .accessibilityIdentifier(AppTab.search.accessibilityIdentifier)

            #if os(tvOS)
            // apple tv has no account button, so settings keeps its tab there.
            Tab(value: ShellTab.app(.settings)) {
                TabStack(tab: .settings) { SettingsView() }
            } label: {
                TabLabel(tab: .settings, selected: router.tab == .settings)
            }
            .accessibilityIdentifier(AppTab.settings.accessibilityIdentifier)
            #endif

            #if os(iOS)
            if settings.askNavigatorEnabled && AskAvailability.current != .unsupported {
                Tab(value: ShellTab.ask, role: AskNavigatorTabIcon.role(regularWidth: sizeClass == .regular)) {
                    Color.clear
                } label: {
                    Label { Text("Ask Navigator") } icon: { Image(uiImage: AskNavigatorTabIcon.image(regularWidth: sizeClass == .regular)) }
                }
                .accessibilityIdentifier("ask-navigator")
            }
            #endif
        }
        .tabViewStyle(.tabBarOnly)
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
    /// Opening Ask Navigator leaves the current tab selected.
    private func select(_ tab: ShellTab) {
        switch tab {
        case let .app(tab):
            router.tab = tab
        case .ask:
            selection = .app(router.tab)
            #if os(iOS)
            haptics.play(.summon)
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
    }
}
