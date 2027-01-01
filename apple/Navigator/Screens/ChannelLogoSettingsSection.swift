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

// parity: settings.league-games
/// Whether a search for a sport or league shows its games first.
struct LeagueGamesSettingsSection: View {
    @Environment(AppSettings.self) private var settings

    var body: some View {
        @Bindable var settings = settings
        Section {
            Toggle("Show sports first in Search", isOn: $settings.showsLeagueGames)
                .accessibilityIdentifier("settings-league-games")
        } footer: {
            ListFooter("Search for a sport or league, such as cricket or the NBA, to see live and upcoming games")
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
        case .server: "Jellyfin"
        }
    }

    var logo: CreditLogo {
        switch self {
        case .automatic: .navigator
        case .server: .color("credit-jellyfin")
        }
    }

    var selectionMessage: String {
        switch self {
        case .automatic: "Names, logos and guide data come from iptv-epg.org first, then from public logo collections and your server. Every two days on Wi-Fi, Navigator downloads the guide for each country your channels are from. The US guide is about 100\u{00A0}MB. Others are 5 to 35\u{00A0}MB."
        case .server: "Live TV uses only the names, logos and guide from your server."
        }
    }
}
#endif
