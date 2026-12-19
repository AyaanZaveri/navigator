package app.navigator.player

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import app.navigator.MainActivity
import com.google.common.util.concurrent.ListenableFuture

// parity: player.background-audio
/**
 * The media session for the player on screen: media keys, Bluetooth and
 * headset buttons, the system media controls and their notification. The
 * Swift app gets these from `MPNowPlayingInfoCenter`; Android needs a
 * `MediaSessionService` for the controls outside the app.
 *
 * The player itself stays in `PlayerModel`. [PlayerSessionBridge] hands
 * the current one to the service, which wraps it in a session.
 */
class PlaybackService : MediaSessionService() {
  private var session: MediaSession? = null

  override fun onCreate() {
    super.onCreate()
    PlayerSessionBridge.service = this
    PlayerSessionBridge.player?.let(::attach)
  }

  /** Puts `player` behind the session, making the session on first use. */
  internal fun attach(player: Player) {
    val current = session
    if (current == null) {
      // a tap on the media controls returns to the app, where the player is still presented.
      val activity = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
      session = MediaSession.Builder(this, player).setSessionActivity(activity).build()
    } else if (current.player !== player) {
      current.player = player
    }
  }

  /** The player closed: drop the session and its notification. */
  internal fun detach() {
    session?.release()
    session = null
    stopSelf()
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

  override fun onTaskRemoved(rootIntent: Intent?) {
    // swiping the app away stops the movie; there is no audio-only playback to keep.
    session?.player?.pause()
    detach()
  }

  override fun onDestroy() {
    session?.release()
    session = null
    if (PlayerSessionBridge.service === this) PlayerSessionBridge.service = null
    super.onDestroy()
  }
}

// parity: player.system-controls
/** Connects the screen's current player to [PlaybackService]. Main thread only. */
object PlayerSessionBridge {
  internal var player: Player? = null
  internal var service: PlaybackService? = null
  private var controller: ListenableFuture<MediaController>? = null

  /** Shows `player` in the system media controls, starting the service when needed. */
  fun attach(context: Context, player: Player) {
    this.player = player
    service?.attach(player)
    if (controller == null) {
      // a controller binds the service, which builds the session in onCreate.
      val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
      controller = MediaController.Builder(context.applicationContext, token).buildAsync()
    }
  }

  /** The player closed. Only the player that is attached can detach. */
  fun detach(player: Player) {
    if (this.player !== player) return
    this.player = null
    controller?.let(MediaController::releaseFuture)
    controller = null
    service?.detach()
  }
}
