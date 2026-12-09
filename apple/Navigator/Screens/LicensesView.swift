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

/// The groups of the Open source licenses list, in the order and with the
/// titles of `mobile/lib/open-source-licenses.ts`. Swift packages stand where
/// mobile lists its JavaScript packages.
enum LicenseGroup: String, CaseIterable, Sendable {
    case app
    case playback
    case images
    case design
    case packages

    var title: String {
        switch self {
        case .app: "Navigator"
        case .playback: "Playback"
        case .images: "Images"
        case .design: "Fonts and components"
        case .packages: "Swift packages"
        }
    }
}

/// Open source software in the native app, with its license text from
/// `DesignSystem/Licenses`. List only what the app target links or bundles,
/// and update versions with `Package.resolved`. The playback entries follow
/// `FFmpegBuild/LICENSES/README.md`; AetherEngine's line-art scaler is
/// generated from Anime4K. SMBClient, swift-system and LibTrueHD resolve
/// but are not linked.
struct BundledLicense: Identifiable, Sendable {
    let id: String
    let name: String
    var version: String?
    let license: String
    var url: URL?
    let group: LicenseGroup
    /// Text resources in display order, without the `.txt` extension.
    let resources: [String]

    static let all: [BundledLicense] = [
        BundledLicense(id: "navigator", name: "Navigator", license: "GPL-3.0-only", url: URL(string: "https://github.com/AyaanZaveri/navigator"), group: .app, resources: ["Navigator-LICENSE"]),
        BundledLicense(id: "aetherengine", name: "AetherEngine", version: "7.79.1", license: "LGPL-3.0 with App Store exception", url: URL(string: "https://github.com/superuser404notfound/AetherEngine/tree/7.79.1"), group: .playback, resources: ["AetherEngine-LICENSE", "Navigator-LICENSE"]),
        BundledLicense(id: "anime4k", name: "Anime4K", license: "MIT", url: URL(string: "https://github.com/bloc97/Anime4K"), group: .playback, resources: ["Anime4K-LICENSE"]),
        BundledLicense(id: "dav1d", name: "dav1d", version: "1.5.5", license: "BSD-2-Clause", url: URL(string: "https://github.com/superuser404notfound/FFmpegBuild/tree/4.0.1"), group: .playback, resources: ["dav1d-LICENSE"]),
        BundledLicense(id: "ffmpeg", name: "FFmpeg", version: "n9.1 (FFmpegBuild 4.0.1)", license: "LGPL-2.1-or-later", url: URL(string: "https://github.com/superuser404notfound/FFmpegBuild/tree/4.0.1"), group: .playback, resources: ["FFmpeg-LGPL-2.1"]),
        BundledLicense(id: "libdovi", name: "libdovi (dovi_tool)", version: "LibDovi 2.2.0", license: "MIT", url: URL(string: "https://github.com/quietvoid/dovi_tool"), group: .playback, resources: ["dovi_tool-LICENSE", "LibDovi-LICENSE"]),
        BundledLicense(id: "libzvbi", name: "libzvbi", version: "0.2.46", license: "LGPL-2.0-or-later and MIT", url: URL(string: "https://github.com/superuser404notfound/FFmpegBuild/tree/4.0.1"), group: .playback, resources: ["FFmpeg-LGPL-2.1", "libzvbi-ure-LICENSE"]),
        BundledLicense(id: "zimg", name: "zimg", version: "3.0.6", license: "WTFPL", url: URL(string: "https://github.com/superuser404notfound/FFmpegBuild/tree/4.0.1"), group: .playback, resources: ["zimg-LICENSE"]),
        BundledLicense(id: "lucide", name: "Lucide", version: "1.82.0", license: "ISC", url: URL(string: "https://github.com/lucide-icons/lucide"), group: .design, resources: ["Lucide-LICENSE"]),
        BundledLicense(id: "sunghyun-sans", name: "Sunghyun Sans", license: "OFL-1.1", url: URL(string: "https://github.com/anaclumos/sunghyun-sans"), group: .design, resources: ["SunghyunSans-LICENSE"]),
        BundledLicense(id: "get", name: "Get", version: "2.2.1", license: "MIT", url: URL(string: "https://github.com/kean/Get"), group: .packages, resources: ["Get-LICENSE"]),
        BundledLicense(id: "jellyfin-sdk-swift", name: "jellyfin-sdk-swift", version: "3.4.0", license: "MPL-2.0", url: URL(string: "https://github.com/jellyfin/jellyfin-sdk-swift"), group: .packages, resources: ["JellyfinSDKSwift-LICENSE"]),
        BundledLicense(id: "swift-atomics", name: "swift-atomics", version: "1.3.1", license: "Apache-2.0 WITH Swift-exception", url: URL(string: "https://github.com/apple/swift-atomics"), group: .packages, resources: ["SwiftAtomics-LICENSE"]),
        BundledLicense(id: "swift-collections", name: "swift-collections", version: "1.7.7", license: "Apache-2.0 WITH Swift-exception", url: URL(string: "https://github.com/apple/swift-collections"), group: .packages, resources: ["SwiftCollections-LICENSE"]),
        BundledLicense(id: "swift-nio", name: "swift-nio", version: "2.105.3", license: "Apache-2.0", url: URL(string: "https://github.com/apple/swift-nio"), group: .packages, resources: ["SwiftNIO-LICENSE", "SwiftNIO-NOTICE"]),
        BundledLicense(id: "swift-nio-transport-services", name: "swift-nio-transport-services", version: "1.28.0", license: "Apache-2.0", url: URL(string: "https://github.com/apple/swift-nio-transport-services"), group: .packages, resources: ["SwiftNIOTransportServices-LICENSE"]),
    ]

    /// The muted line under a name, for example "1.82.0 · ISC".
    var summary: String {
        version.map { "\($0) · \(license)" } ?? license
    }

    /// The license texts from the app bundle, as written, so line breaks
    /// match mobile.
    var texts: [String] {
        resources.compactMap { resource in
            guard let url = Bundle.main.url(forResource: resource, withExtension: "txt"),
                  let raw = try? String(contentsOf: url, encoding: .utf8) else { return nil }
            return raw.replacingOccurrences(of: "\r\n", with: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        }
    }

    /// The list sections: groups in order, entries sorted by name inside a group.
    static var sections: [(group: LicenseGroup, entries: [BundledLicense])] {
        LicenseGroup.allCases.compactMap { group in
            let entries = all.filter { $0.group == group }
                .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
            return entries.isEmpty ? nil : (group, entries)
        }
    }
}

/// The open source list, as `mobile/app/licenses/index.tsx` draws it: an
/// intro line, then a muted heading per group and one row per item with its
/// version and license. Pushed with `Route.licenses`.
struct LicensesView: View {
    @Environment(AppRouter.self) private var router

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                Text("Navigator uses the open source software below. Select an item to read its license.")
                    .navigatorFont(.body)
                    .foregroundStyle(Palette.foreground)
                    .padding(.horizontal, Spacing.l)
                    .padding(.top, Spacing.l)
                ForEach(BundledLicense.sections, id: \.group) { section in
                    Text(section.group.title)
                        .navigatorFont(.metadata)
                        .foregroundStyle(Palette.mutedForeground)
                        .accessibilityAddTraits(.isHeader)
                        .padding(.horizontal, Spacing.l)
                        .padding(.top, Spacing.xxl)
                        .padding(.bottom, Spacing.xs)
                        .accessibilityIdentifier("license-group-\(section.group.rawValue)")
                    ForEach(section.entries) { license in
                        LicenseRow(license: license) {
                            router.open(.license(id: license.id))
                        }
                    }
                }
            }
            .padding(.bottom, Spacing.xl)
            .frame(maxWidth: 680, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .background(Palette.background)
        .navigationTitle("Open source licenses")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .accessibilityIdentifier("licenses")
    }
}

private struct LicenseRow: View {
    let license: BundledLicense
    let open: () -> Void

    var body: some View {
        Button(action: open) {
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
        .buttonStyle(LicenseRowStyle())
        .accessibilityLabel("\(license.name), \(license.summary)")
        .accessibilityHint("Shows the license text")
        .accessibilityIdentifier("license-\(license.id)")
    }
}

/// Mobile's row press: a muted rounded fill inset 8 points from the sides.
private struct LicenseRowStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background {
                RoundedRectangle(cornerRadius: Radius.card, style: .continuous)
                    .fill(Palette.muted)
                    .padding(.horizontal, Spacing.s)
                    .padding(.vertical, 2)
                    .opacity(configuration.isPressed ? 1 : 0)
            }
    }
}

/// One license's full text, as `mobile/app/licenses/[id].tsx` draws it: the
/// name and summary, a View source code button, then each license file.
/// Pushed with `Route.license(id:)`.
struct LicenseView: View {
    @Environment(\.openURL) private var openURL
    @Environment(HapticsService.self) private var haptics
    @State private var openFailed = false

    let id: String

    var body: some View {
        let license = BundledLicense.all.first { $0.id == id }
        Group {
            if let license {
                content(license)
            } else {
                Text("This license is not available.")
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, Spacing.xl)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .background(Palette.background)
        .navigationTitle(license?.name ?? "License")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .alert("Could not open the link", isPresented: $openFailed) {}
        .accessibilityIdentifier("license")
    }

    private func content(_ license: BundledLicense) -> some View {
        let texts = license.texts
        return ScrollView {
            VStack(alignment: .leading, spacing: Spacing.l) {
                VStack(alignment: .leading, spacing: Spacing.xs) {
                    Text(license.name)
                        .navigatorFont(.title)
                        .foregroundStyle(Palette.foreground)
                        .accessibilityAddTraits(.isHeader)
                    Text(license.summary)
                        .navigatorFont(.caption)
                        .foregroundStyle(Palette.mutedForeground)
                }
                if let url = license.url {
                    Button {
                        haptics.play(.selection)
                        openURL(url) { accepted in openFailed = !accepted }
                    } label: {
                        HStack {
                            Text("View source code")
                            Spacer(minLength: Spacing.s)
                            LucideIcon(.externalLink, size: 18)
                        }
                    }
                    .navigatorButton(.outline)
                    .accessibilityHint("Opens the source code in your browser")
                    .accessibilityIdentifier("license-source")
                }
                if texts.isEmpty {
                    Text("This package does not include a license file. Its package details list the \(license.license) license.")
                        .navigatorFont(.caption)
                        .foregroundStyle(Palette.mutedForeground)
                } else {
                    // A 560-point column keeps lines near 75 characters on iPad.
                    ForEach(texts.indices, id: \.self) { index in
                        Text(verbatim: texts[index])
                            .navigatorFont(.caption)
                            .foregroundStyle(Palette.foreground)
                            #if os(iOS)
                            .textSelection(.enabled)
                            #endif
                            .frame(maxWidth: 560, alignment: .leading)
                    }
                }
            }
            .padding(Spacing.l)
            .padding(.bottom, Spacing.xl)
            .frame(maxWidth: 680, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
    }
}
