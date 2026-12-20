package app.navigator.ui.settings

import android.content.res.Resources
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import app.navigator.R
import app.navigator.core.SeerrMethod
import app.navigator.core.SeerrSession
import app.navigator.ui.components.DisclosureChevron
import app.navigator.ui.components.SeerrMark
import app.navigator.ui.components.SubtitleRow
import app.navigator.ui.components.groupedSection
import app.navigator.ui.theme.NavigatorTheme
import androidx.compose.ui.unit.dp

// parity: settings.seerr-requests
/**
 * The Requests section: connect a Seerr (Jellyseerr, Overseerr) server so
 * title pages can request what the library lacks. Not connected, one row
 * with the Seerr mark opens the connect sheet. Connected, the row names the
 * Seerr user and server, and Disconnect sits under it in red like Sign out.
 */
internal fun LazyListScope.seerrSettingsSection(
  resources: Resources,
  session: SeerrSession?,
  onConnect: () -> Unit,
  onDisconnect: () -> Unit,
) {
  val header = resources.getString(R.string.seerr_settings_header)
  if (session == null) {
    groupedSection(key = "seerr", header = header) {
      row(key = "connect", onClick = onConnect) {
        SeerrMark(size = 30.dp)
        SubtitleRow(
          resources.getString(R.string.seerr_connect),
          resources.getString(R.string.seerr_connect_note),
          Modifier.weight(1f),
        )
        DisclosureChevron()
      }
    }
    return
  }
  val host = hostOf(session.server) ?: session.server
  groupedSection(key = "seerr", header = header) {
    row(key = "account") {
      SeerrMark(size = 30.dp)
      SubtitleRow(
        session.userName,
        resources.getString(if (session.method == SeerrMethod.key) R.string.seerr_api_key_at else R.string.seerr_signed_in_at, host),
        Modifier.weight(1f),
      )
    }
    buttonRow(
      key = "disconnect",
      label = resources.getString(R.string.seerr_disconnect),
      color = { NavigatorTheme.palette.destructive },
      onClick = onDisconnect,
    )
  }
}
