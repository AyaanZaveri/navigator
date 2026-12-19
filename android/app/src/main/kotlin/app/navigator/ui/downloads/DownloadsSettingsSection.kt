package app.navigator.ui.downloads

import android.content.res.Resources
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.downloadAccount
import app.navigator.ui.components.groupedSection
import app.navigator.ui.settings.valueRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// parity: downloads.storage
/** The storage figures the Downloads settings section shows, already formatted. */
data class DownloadsStorage(
  /** "5.74 GB", the space the signed-in account's files use. */
  val used: String,
  /** The space left on the device, or null before it is measured. */
  val available: String?,
)

/**
 * Measures the storage for the Downloads section: the bytes the visible
 * records hold and the free space on the volume that keeps them. Null in
 * previews and before the manager exists.
 */
@Composable
fun rememberDownloadsStorage(): DownloadsStorage? {
  if (LocalInspectionMode.current) return null
  val context = LocalContext.current
  val manager = rememberDownloadManager() ?: return null
  val service by LocalAppContainer.current.appModel.service.collectAsStateWithLifecycle()
  val records = manager.collectVisibleRecords(service?.downloadAccount)
  var available by remember { mutableStateOf<Long?>(null) }
  // measured again when the files change, as swift does with saved.count.
  LaunchedEffect(records.size) {
    available = withContext(Dispatchers.IO) {
      runCatching { context.noBackupFilesDir.usableSpace }.getOrNull()?.takeIf { it > 0 }
    }
  }
  return DownloadsStorage(
    used = DownloadDisplay.bytes(context, DownloadDisplay.receivedBytes(records)),
    available = available?.let { DownloadDisplay.bytes(context, it) },
  )
}

/**
 * Storage for downloads, ported from `DownloadsSettingsSection`: the space
 * the files use and the space left on the device, with the network rule
 * in the footer. Downloads always save the original file, so there is no
 * quality choice, as in Swift.
 */
fun LazyListScope.downloadsSettingsSection(resources: Resources, storage: DownloadsStorage?) {
  storage ?: return
  groupedSection(
    key = "downloads",
    header = resources.getString(R.string.downloads_title),
    footer = resources.getString(R.string.downloads_settings_footer),
  ) {
    valueRow(key = "downloads-used", label = resources.getString(R.string.downloads_settings_used), value = storage.used)
    storage.available?.let { available ->
      valueRow(
        key = "downloads-available",
        label = resources.getString(availableLabel(resources)),
        value = available,
      )
    }
  }
}

/** "Available on this phone" or "this tablet", where swift names `UIDevice.current.model`. */
private fun availableLabel(resources: Resources): Int =
  // android has no short device word; the smallest width tells a tablet from a phone.
  if (resources.configuration.smallestScreenWidthDp >= 600) R.string.downloads_settings_available_tablet else R.string.downloads_settings_available_phone
