package app.navigator.platform.downloads

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.core.content.ContextCompat

// parity: downloads.notifications
/**
 * Asks for `POST_NOTIFICATIONS` on Android 13 and later, from the tap that
 * starts a download. That is the moment the notification starts to matter:
 * without the permission the download still runs, but its progress, Pause
 * and Cancel stay out of the notification shade.
 *
 * The returned action asks at most once per launch, so a person who said
 * no is not asked on every Download tap. The system stops showing the
 * dialog after a second refusal anyway.
 */
@Composable
fun rememberNotificationPermissionRequest(): () -> Unit {
  if (LocalInspectionMode.current || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return remember { {} }
  val context = LocalContext.current
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
  return remember(launcher) {
    {
      val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
      if (!granted && !NotificationPermissionMemory.asked) {
        NotificationPermissionMemory.asked = true
        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    }
  }
}

private object NotificationPermissionMemory {
  @Volatile
  var asked = false
}
