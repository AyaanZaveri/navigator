#if os(iOS)
import NavigatorKit
import SwiftUI

// parity: settings.channel-logos
/// Where the channel logos in Live TV come from, as a list with a checkmark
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
            ListHeader("Channel logos")
        } footer: {
            ListFooter(settings.channelLogoSource.selectionMessage)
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
        case .automatic: .symbol(.wandSparkles)
        case .iptvEPG: .color("credit-iptv-epg")
        case .server: .color("credit-jellyfin")
        }
    }

    var selectionMessage: String {
        switch self {
        case .automatic: "Live TV uses your server's logos. Small or missing logos come from public collections."
        case .iptvEPG: "Live TV uses logos from iptv-epg.org first. This downloads a channel list for each country, up to about 1\u{00A0}MB, once a week."
        case .server: "Live TV uses only the logos from your server."
        }
    }
}
#endif
