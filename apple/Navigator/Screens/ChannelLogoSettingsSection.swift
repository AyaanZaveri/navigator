#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: settings.channel-logos
/// Where the channel names, logos and guide in Live TV come from, as a list with a checkmark
/// like the metadata source.
struct ChannelLogoSettingsSection: View {
    @Environment(AppSettings.self) private var settings
    @Environment(HapticsService.self) private var haptics

    var body: some View {
        Section {
            ForEach(ChannelLogoSource.allCases, id: \.self) { source in
                let selected = settings.channelLogoSource == source
                Button {
                    guard !selected else { return }
                    haptics.play(.selection)
                    settings.channelLogoSource = source
                } label: {
                    HStack(spacing: Spacing.m) {
                        CreditLogoView(logo: source.logo, size: 20)
                            .frame(width: LicensesView.logoSize)
                        Text(source.title)
                            .foregroundStyle(Palette.foreground)
                        Spacer(minLength: Spacing.s)
                        if selected {
                            LucideIcon(.check, size: 20, strokeWidth: 2.5)
                                .foregroundStyle(Palette.primary)
                        }
                    }
                    .contentShape(Rectangle())
                }
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityIdentifier("channel-logos-\(source.rawValue)")
            }
        } header: {
            ListHeader("Channel names, logos and guide")
        } footer: {
            ListFooter(settings.channelLogoSource.selectionMessage)
        }
        .groupedRows()
    }
}

// parity: settings.version-checks
/// Whether Live TV looks at a channel's other versions by itself.
struct LiveVersionSettingsSection: View {
    @Environment(AppSettings.self) private var settings

    var body: some View {
        @Bindable var settings = settings
        Section {
            Toggle("Check channel versions", isOn: $settings.checksLiveVersions)
                .accessibilityIdentifier("settings-version-checks")
        } footer: {
            ListFooter("Opens each version of a channel you watch once, for a few seconds, to find its resolution and frame rate. If your provider allows one stream, this can briefly interrupt another device.")
        }
        .groupedRows()
    }
}

private extension ChannelLogoSource {
    var title: String {
        switch self {
        case .automatic: "Automatic"
        case .iptvEPG: "IPTV-EPG"
        case .server: "Jellyfin"
        }
    }

    var logo: CreditLogo {
        switch self {
        case .automatic: .navigator
        case .iptvEPG: .color("credit-iptv-epg")
        case .server: .color("credit-jellyfin")
        }
    }

    var selectionMessage: String {
        switch self {
        case .automatic: "Navigator uses the guide on your server and shortens its channel names. Logos come from public collections first, then from your server."
        case .iptvEPG: "Choose this if your server has little guide data. Live TV uses names, logos and guide data from iptv-epg.org first, then from your server. Every two days on Wi-Fi, it downloads the guide for each country your channels are from. The US guide is about 100\u{00A0}MB. Others are 5 to 35\u{00A0}MB."
        case .server: "Live TV uses only the names, logos and guide from your server."
        }
    }
}
#endif
