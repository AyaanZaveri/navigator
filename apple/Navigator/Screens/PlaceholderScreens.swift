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

/// Third-party software bundled with the app. Each license text ships in
/// `DesignSystem/Licenses` as a `.txt` resource.
struct BundledLicense: Identifiable, Sendable {
    let id: String
    let name: String
    let summary: String
    let resource: String

    static let all = [
        BundledLicense(id: "sunghyun-sans", name: "Sunghyun Sans", summary: "SIL Open Font License 1.1", resource: "SunghyunSans-LICENSE"),
        BundledLicense(id: "lucide", name: "Lucide 1.82.0", summary: "ISC License", resource: "Lucide-LICENSE"),
    ]

    /// The full license text from the app bundle. Each paragraph is joined
    /// onto one line, so it wraps to the column instead of at the file's
    /// fixed line breaks.
    var text: String? {
        guard let url = Bundle.main.url(forResource: resource, withExtension: "txt"),
              let raw = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        return raw
            .replacingOccurrences(of: "\r\n", with: "\n")
            .components(separatedBy: "\n\n")
            .map { paragraph in
                paragraph.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.joined(separator: " ")
            }
            .filter { !$0.isEmpty }
            .joined(separator: "\n\n")
    }
}

/// The open-source list, as `mobile/app/licenses/index.tsx` draws it: an
/// intro line, then one row per item with its license name. Pushed with
/// `Route.licenses`.
struct LicensesView: View {
    @Environment(AppRouter.self) private var router

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                Text("Navigator uses the open source software below. Select an item to read its license.")
                    .navigatorFont(.body)
                    .foregroundStyle(Palette.foreground)
                    .padding(.horizontal, Spacing.l)
                    .padding(.top, Spacing.l)
                    .padding(.bottom, Spacing.s)
                ForEach(BundledLicense.all) { license in
                    Button {
                        router.open(.license(id: license.id))
                    } label: {
                        HStack(spacing: Spacing.m) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(license.name)
                                    .navigatorFont(.bodyMedium)
                                    .foregroundStyle(Palette.foreground)
                                Text(license.summary)
                                    .navigatorFont(.caption)
                                    .foregroundStyle(Palette.mutedForeground)
                            }
                            .lineLimit(1)
                            Spacer(minLength: 0)
                            LucideIcon(.chevronRight, size: 18)
                                .foregroundStyle(Palette.mutedForeground)
                        }
                        .padding(.horizontal, Spacing.l)
                        .padding(.vertical, 10)
                        .frame(minHeight: 56)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(license.name), \(license.summary)")
                    .accessibilityHint("Shows the license text")
                    .accessibilityIdentifier("license-\(license.id)")
                }
            }
            .frame(maxWidth: 680, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .background(Palette.background)
        .navigationTitle("Licenses")
        .accessibilityIdentifier("licenses")
    }
}

/// One license's full text, as `mobile/app/licenses/[id].tsx` draws it.
/// Pushed with `Route.license(id:)`.
struct LicenseView: View {
    let id: String

    var body: some View {
        let license = BundledLicense.all.first { $0.id == id }
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.l) {
                if let license {
                    VStack(alignment: .leading, spacing: Spacing.xs) {
                        Text(license.name)
                            .navigatorFont(.title)
                            .foregroundStyle(Palette.foreground)
                            .accessibilityAddTraits(.isHeader)
                        Text(license.summary)
                            .navigatorFont(.caption)
                            .foregroundStyle(Palette.mutedForeground)
                    }
                    Text(license.text ?? "This license is not available.")
                        .navigatorFont(.caption)
                        .foregroundStyle(Palette.foreground)
                        #if os(iOS)
                        .textSelection(.enabled)
                        #endif
                        .frame(maxWidth: 560, alignment: .leading)
                } else {
                    Text("This license is not available.")
                        .navigatorFont(.caption)
                        .foregroundStyle(Palette.mutedForeground)
                }
            }
            .padding(Spacing.l)
            .frame(maxWidth: 680, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .background(Palette.background)
        .navigationTitle(license?.name ?? "License")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .accessibilityIdentifier("license")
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
