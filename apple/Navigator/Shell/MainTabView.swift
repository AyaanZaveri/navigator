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
/// into a sidebar, as `sidebarAdaptable={false}` does on mobile.
struct MainTabView: View {
    @Environment(AppRouter.self) private var router
    #if os(iOS)
    @Environment(AppModel.self) private var app
    @Environment(DownloadManager.self) private var downloads
    #endif

    var body: some View {
        @Bindable var router = router
        TabView(selection: $router.tab) {
            Tab(value: AppTab.home) {
                TabStack(tab: .home) { HomeView() }
            } label: {
                TabLabel(tab: .home, selected: router.tab == .home)
            }
            .accessibilityIdentifier(AppTab.home.accessibilityIdentifier)

            Tab(value: AppTab.search) {
                TabStack(tab: .search) { SearchView() }
            } label: {
                TabLabel(tab: .search, selected: router.tab == .search)
            }
            .accessibilityIdentifier(AppTab.search.accessibilityIdentifier)

            #if os(iOS)
            Tab(value: AppTab.downloads) {
                TabStack(tab: .downloads) { DownloadsScreen() }
            } label: {
                TabLabel(tab: .downloads, selected: router.tab == .downloads)
            }
            // How many files are still on their way.
            .badge(downloads.records(for: app.downloadAccount).filter { $0.state != .ready }.count)
            .accessibilityIdentifier(AppTab.downloads.accessibilityIdentifier)
            #endif

            Tab(value: AppTab.settings) {
                TabStack(tab: .settings) { SettingsView() }
            } label: {
                TabLabel(tab: .settings, selected: router.tab == .settings)
            }
            .accessibilityIdentifier(AppTab.settings.accessibilityIdentifier)
        }
        .tabViewStyle(.tabBarOnly)
        .tint(Palette.foreground)
        #if os(iOS)
        .background { DownloadFinishHaptic() }
        #endif
        #if DEBUG
        .openingLaunchTitle(with: router)
        #endif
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
