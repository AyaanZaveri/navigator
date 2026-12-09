import NavigatorKit
import SwiftUI

/// A tab's own large heading: 30-point semibold with tight tracking, as the
/// mobile Search and Settings screens draw it. The system navigation bar
/// stays hidden on these roots.
struct ScreenHeader: View {
    let title: String

    var body: some View {
        Text(title)
            .navigatorFont(.largeTitle)
            .foregroundStyle(Palette.foreground)
            .accessibilityAddTraits(.isHeader)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// The Search tab. Its contents are built separately; this keeps the title,
/// layout rules and the `search` identifier in place.
struct SearchView: View {
    var body: some View {
        TabRootScreen(title: "Search", identifier: "search") {
            Text("Search movies and shows on your server.")
                .navigatorFont(.caption)
                .foregroundStyle(Palette.mutedForeground)
        }
    }
}

/// The Settings tab. Its contents are built separately; `AppSettings` in
/// the environment already holds appearance, haptics and Liquid Glass.
struct SettingsView: View {
    var body: some View {
        TabRootScreen(title: "Settings", identifier: "settings") {
            Text("Appearance, playback and account settings.")
                .navigatorFont(.caption)
                .foregroundStyle(Palette.mutedForeground)
        }
    }
}

/// Open-source licenses. Pushed with `Route.licenses` or
/// `Route.license(id:)`.
struct LicensesView: View {
    var highlight: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.l) {
                Text("Sunghyun Sans")
                    .navigatorFont(.headline)
                    .foregroundStyle(Palette.foreground)
                Text("SIL Open Font License 1.1")
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
            }
            .padding(Spacing.l)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(Palette.background)
        .navigationTitle("Licenses")
        .accessibilityIdentifier("licenses")
    }
}

/// The scroll view, gutter and heading shared by tab roots.
private struct TabRootScreen<Content: View>: View {
    let title: String
    let identifier: String
    @ViewBuilder let content: Content

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(size: proxy.size)
            ScrollView {
                VStack(alignment: .leading, spacing: Spacing.l) {
                    ScreenHeader(title: title)
                    content
                }
                .padding(.horizontal, metrics.gutter)
                .padding(.top, Spacing.l)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .background(Palette.background)
        #if os(iOS)
        .toolbar(.hidden, for: .navigationBar)
        #endif
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }
}
