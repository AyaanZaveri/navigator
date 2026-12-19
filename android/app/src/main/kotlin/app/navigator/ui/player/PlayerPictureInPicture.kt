package app.navigator.ui.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import app.navigator.R

// parity: player.pip
private const val ACTION_CONTROL = "app.navigator.player.PICTURE_IN_PICTURE_CONTROL"
private const val EXTRA_PLAY = "play"

/**
 * Picture in Picture for the player, ported from `PlayerPictureInPicture.swift`.
 * On Android 12 and later the window floats on its own when the person
 * leaves the app during playback; before that, leaving the app enters it.
 * The floating window carries a play or pause button.
 *
 * Returns whether the activity is in Picture in Picture now, so the screen
 * can hide its chrome, and a way to enter it from the chrome's button.
 */
@Composable
fun rememberPlayerPictureInPicture(
  activity: ComponentActivity?,
  isPlaying: Boolean,
  videoWidth: Int,
  videoHeight: Int,
  onPlay: () -> Unit,
  onPause: () -> Unit,
): PlayerPictureInPictureState {
  var active by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
  if (activity == null) return PlayerPictureInPictureState.unavailable
  val supported = remember(activity) { activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
  if (!supported) return PlayerPictureInPictureState.unavailable
  val currentPlay by rememberUpdatedState(onPlay)
  val currentPause by rememberUpdatedState(onPause)
  val playing by rememberUpdatedState(isPlaying)

  // the buttons in the floating window arrive as broadcasts to this app only.
  DisposableEffect(activity) {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_PLAY, true)) currentPlay() else currentPause()
      }
    }
    ContextCompat.registerReceiver(activity, receiver, IntentFilter(ACTION_CONTROL), ContextCompat.RECEIVER_NOT_EXPORTED)
    val modeListener = Consumer<PictureInPictureModeChangedInfo> { active = it.isInPictureInPictureMode }
    activity.addOnPictureInPictureModeChangedListener(modeListener)
    // before android 12 there is no auto-enter, so leaving the app during playback enters it.
    val leaveListener = Runnable {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && playing) {
        runCatching { activity.enterPictureInPictureMode(params(activity, playing, videoWidth, videoHeight, autoEnter = false)) }
      }
    }
    activity.addOnUserLeaveHintListener(leaveListener)
    onDispose {
      activity.unregisterReceiver(receiver)
      activity.removeOnPictureInPictureModeChangedListener(modeListener)
      activity.removeOnUserLeaveHintListener(leaveListener)
      // leaving the app after the player closed must not float an empty window.
      runCatching { activity.setPictureInPictureParams(params(activity, false, 0, 0, autoEnter = false)) }
    }
  }

  DisposableEffect(activity, isPlaying, videoWidth, videoHeight) {
    runCatching { activity.setPictureInPictureParams(params(activity, isPlaying, videoWidth, videoHeight, autoEnter = isPlaying)) }
    onDispose { }
  }
  val currentWidth by rememberUpdatedState(videoWidth)
  val currentHeight by rememberUpdatedState(videoHeight)
  return remember(activity, active) {
    PlayerPictureInPictureState(active = active, available = true) {
      runCatching { activity.enterPictureInPictureMode(params(activity, playing, currentWidth, currentHeight, autoEnter = playing)) }
    }
  }
}

/** Whether the floating window shows now, whether this device has one, and how to open it. */
@Stable
class PlayerPictureInPictureState(val active: Boolean, val available: Boolean, val enter: () -> Unit) {
  companion object {
    val unavailable = PlayerPictureInPictureState(active = false, available = false, enter = {})
  }
}

private fun params(context: Context, playing: Boolean, width: Int, height: Int, autoEnter: Boolean): PictureInPictureParams {
  val builder = PictureInPictureParams.Builder()
  aspectRatio(width, height)?.let(builder::setAspectRatio)
  val action = if (playing) {
    remoteAction(context, R.drawable.ic_player_pip_pause, context.getString(R.string.player_pause), play = false)
  } else {
    remoteAction(context, R.drawable.ic_player_pip_play, context.getString(R.string.player_play), play = true)
  }
  builder.setActions(listOf(action))
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    builder.setAutoEnterEnabled(autoEnter)
    // a video window resizes without the cross-fade the system adds for other content.
    builder.setSeamlessResizeEnabled(true)
  }
  return builder.build()
}

private fun remoteAction(context: Context, icon: Int, title: String, play: Boolean): RemoteAction {
  val intent = Intent(ACTION_CONTROL).setPackage(context.packageName).putExtra(EXTRA_PLAY, play)
  val pending = PendingIntent.getBroadcast(
    context, if (play) 1 else 2, intent,
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )
  return RemoteAction(Icon.createWithResource(context, icon), title, title, pending)
}

/** The video's shape, inside the range the system accepts (2.39:1 either way). */
internal fun aspectRatio(width: Int, height: Int): Rational? {
  if (width <= 0 || height <= 0) return null
  val ratio = width.toDouble() / height
  return when {
    ratio > 2.39 -> Rational(239, 100)
    ratio < 1 / 2.39 -> Rational(100, 239)
    else -> Rational(width, height)
  }
}
