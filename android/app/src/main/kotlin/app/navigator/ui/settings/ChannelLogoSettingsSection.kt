package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.ChannelLogoSource
import app.navigator.core.Lucide
import app.navigator.ui.components.CreditLogo
import app.navigator.ui.components.CreditLogoView
import app.navigator.ui.components.DrawnMark
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.groupedSection
import app.navigator.ui.theme.NavigatorTheme

// parity: settings.channel-logos
/**
 * Where the channel names, logos and guide in Live TV come from, as a list
 * with a check mark like the metadata source.
 */
internal fun LazyListScope.channelLogoSettingsSection(
  resources: Resources,
  source: ChannelLogoSource,
  onSelect: (ChannelLogoSource) -> Unit,
) {
  groupedSection(
    key = "channel-logos",
    header = resources.getString(R.string.settings_channel_logos),
    footer = resources.getString(source.message),
  ) {
    for (option in ChannelLogoSource.entries) {
      val isSelected = option == source
      row(key = option.rawValue, onClick = { if (!isSelected) onSelect(option) }, role = Role.RadioButton) {
        // Center the 20dp square in the wider column without stretching its background.
        CreditLogoView(option.logo, size = 20.dp, modifier = Modifier.width(LicenseLogoSize).wrapContentWidth())
        Text(option.title(resources), Modifier.weight(1f).semantics { selected = isSelected })
        if (isSelected) LucideIcon(Lucide.check, size = 20.dp, strokeWidth = 2.5f, tint = NavigatorTheme.palette.primary)
      }
    }
  }
}

// the two services keep their own names in every language.
private fun ChannelLogoSource.title(resources: Resources): String = when (this) {
  ChannelLogoSource.automatic -> resources.getString(R.string.settings_channel_logos_automatic)
  ChannelLogoSource.iptvEPG -> "IPTV-EPG"
  ChannelLogoSource.server -> "Jellyfin"
}

private val ChannelLogoSource.logo: CreditLogo
  get() = when (this) {
    ChannelLogoSource.automatic -> CreditLogo.Navigator
    ChannelLogoSource.iptvEPG -> CreditLogo.Color(R.drawable.credit_iptv_epg)
    ChannelLogoSource.server -> CreditLogo.Drawn(DrawnMark.jellyfin)
  }

private val ChannelLogoSource.message: Int
  get() = when (this) {
    ChannelLogoSource.automatic -> R.string.settings_channel_logos_automatic_message
    ChannelLogoSource.iptvEPG -> R.string.settings_channel_logos_epg_message
    ChannelLogoSource.server -> R.string.settings_channel_logos_server_message
  }
