import NavigatorKit
import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(AppSettings.self) private var settings
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        @Bindable var settings = settings
        ScrollViewReader { proxy in
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.m) {
                ScreenHeader(title: "Settings")
                SettingsHeading(title: "Appearance")
                    .padding(.top, Spacing.m)
                appearanceOptions
                SettingsHeading(title: "Interaction")
                    .padding(.top, Spacing.l)
                SettingsToggleRow(
                    title: "Haptic feedback",
                    detail: settings.hapticsEnabled ? "Small selection ticks and button feedback." : "Feedback is off.",
                    identifier: "settings-haptics",
                    value: $settings.hapticsEnabled
                )
                JellyfinSettingsSection()
                    .padding(.top, Spacing.l)
                MetadataSettingsSection(settings: model.metadataSettings)
                    .padding(.top, Spacing.l)
                about
            }
            .foregroundStyle(Palette.foreground)
            .padding(.horizontal, Spacing.l)
            .padding(.top, Spacing.m)
            .padding(.bottom, Spacing.xxl)
            .frame(maxWidth: LayoutMetrics.isTV ? 960 : 680)
            .frame(maxWidth: .infinity)
        }
        .environment(\.formScrollProxy, proxy)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Palette.background)
        #if os(iOS)
        .toolbar(.hidden, for: .navigationBar)
        #endif
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("settings")
    }

    private var appearanceOptions: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: Spacing.s))
            : AnyLayout(HStackLayout(spacing: Spacing.s))
        return layout {
            ForEach(AppearancePreference.allCases, id: \.self) { mode in
                let selected = settings.appearance == mode
                Button {
                    guard !selected else { return }
                    haptics.play(.selection)
                    settings.appearance = mode
                } label: {
                    Text(mode.title)
                        .frame(maxWidth: .infinity)
                }
                .navigatorButton(selected ? .secondary : .outline)
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityIdentifier("setting-appearance-\(mode.rawValue)")
            }
        }
    }

    private var about: some View {
        Group {
            SettingsHeading(title: "About")
                .padding(.top, Spacing.l)
            Button {
                haptics.play(.selection)
                router.open(.licenses)
            } label: {
                HStack {
                    Text("Open source licenses")
                    Spacer(minLength: Spacing.s)
                    LucideIcon(.chevronRight, size: 18)
                }
            }
            .navigatorButton(.outline)
            .accessibilityIdentifier("open-licenses")
            SettingsNote(text: "Navigator Mobile")
                .accessibilityIdentifier("settings-app-info")
            VStack(alignment: .leading, spacing: Spacing.s) {
                Image("TMDBLogo")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 68, height: 20, alignment: .leading)
                    .accessibilityLabel("TMDB")
                SettingsNote(text: "Movie and TV data by TMDB. Streaming availability by JustWatch (US).")
                SettingsNote(text: "This product uses the TMDB API but is not endorsed or certified by TMDB.")
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("settings-attribution")
        }
    }
}

private struct SettingsToggleRow: View {
    let title: String
    let detail: String
    let identifier: String
    @Binding var value: Bool

    var body: some View {
        HStack(spacing: Spacing.l) {
            VStack(alignment: .leading, spacing: Spacing.xs) {
                Text(title)
                    .navigatorFont(.bodyMedium)
                    .accessibilityHidden(true)
                SettingsNote(text: detail)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Toggle(title, isOn: $value)
                .labelsHidden()
                #if os(iOS)
                .toggleStyle(.switch)
                #endif
                .tint(Palette.primary)
                .accessibilityIdentifier(identifier)
        }
        .padding(.vertical, Spacing.s)
    }
}

private struct JellyfinSettingsSection: View {
    @Environment(AppModel.self) private var model
    @Environment(HapticsService.self) private var haptics
    @State private var working = false
    @State private var error: String?

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.m) {
            SettingsHeading(title: "Jellyfin server")
            if let session = model.service?.session {
                account(session)
            } else if working {
                ProgressView()
                    .accessibilityLabel("Signing out")
            } else {
                SettingsNote(text: "Sign in to play movies and shows from your own Jellyfin server.")
                SignInForm(inline: true)
            }
            if let error {
                SettingsNote(text: error, isError: true)
                    .accessibilityIdentifier("jellyfin-sign-out-error")
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("jellyfin-settings")
    }

    private func account(_ session: StoredSession) -> some View {
        let server = session.serverName ?? session.server.host() ?? "Jellyfin"
        return Group {
            VStack(alignment: .leading, spacing: Spacing.xs) {
                Text(server)
                    .navigatorFont(.bodyMedium)
                    .lineLimit(1)
                    .accessibilityIdentifier("jellyfin-server-name")
                SettingsNote(text: "Signed in as \(session.userName) at \(session.server.absoluteString)")
                    .lineLimit(2)
                    #if os(iOS)
                    .textSelection(.enabled)
                    #endif
                    .accessibilityIdentifier("jellyfin-account")
            }
            SettingsToggleRow(
                title: "Only library titles on Home",
                detail: model.homeLibraryOnly
                    ? "Home catalogs show only titles in your library."
                    : "Home shows full catalogs. Titles not in your library open their details.",
                identifier: "settings-home-library-only",
                value: Binding(get: { model.homeLibraryOnly }, set: { model.homeLibraryOnly = $0 })
            )
            Button {
                guard !working else { return }
                haptics.play(.selection)
                working = true
                error = nil
                Task {
                    defer { working = false }
                    do {
                        try await model.signOutReportingFailure()
                    } catch {
                        self.error = "Could not sign out on this device. Try again."
                    }
                }
            } label: {
                Text("Sign out")
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .navigatorButton(.outline)
            .disabled(working)
            .accessibilityLabel("Sign out of \(server)")
            .accessibilityIdentifier("jellyfin-sign-out")
        }
    }
}

struct SettingsHeading: View {
    let title: String

    var body: some View {
        Text(title)
            .navigatorFont(.headline)
            .accessibilityAddTraits(.isHeader)
    }
}

struct SettingsNote: View {
    let text: String
    var isError = false

    var body: some View {
        Text(text)
            .navigatorFont(.caption)
            .foregroundStyle(isError ? Palette.destructive : Palette.mutedForeground)
    }
}
