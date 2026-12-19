package app.navigator.ui.player.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/**
 * What a vertical swipe on the video changes: brightness on the leading
 * half, volume on the trailing half, as in most mobile players.
 */
enum class PlayerAdjustKind {
  brightness,
  volume,
  ;

  companion object {
    fun of(zone: PlayerSwipeZone): PlayerAdjustKind = when (zone) {
      PlayerSwipeZone.leading -> brightness
      PlayerSwipeZone.trailing -> volume
    }
  }
}

/** The value a swipe is changing and its [level], 0 to 1. */
@Immutable
data class PlayerAdjustLevel(val kind: PlayerAdjustKind, val level: Float) {
  /** Sun for brightness; the speaker loses waves below half and shows a cross at 0. */
  val icon: PlayerIcon
    get() = when (kind) {
      PlayerAdjustKind.brightness -> PlayerIcon.brightness
      PlayerAdjustKind.volume -> when {
        level <= 0f -> PlayerIcon.volumeMuted
        level < 0.5f -> PlayerIcon.volumeLow
        else -> PlayerIcon.volume
      }
    }

  companion object {
    /** The bar is 96dp by 4dp, as `PlayerAdjustLevel.barWidth` in Swift. */
    const val barWidthDp: Float = 96f
  }
}

/**
 * The level in the top status pill while a swipe changes it: the icon, then
 * a white capsule bar on a 28% white track. Decorative: TalkBack users
 * change brightness and volume with the system controls.
 */
@Composable
fun PlayerAdjustLevelPill(level: PlayerAdjustLevel, modifier: Modifier = Modifier) {
  PlayerStatusPill(modifier.clearAndSetSemantics { }) {
    Row(
      // 4dp more above and below, as the swift pill: the bar has no text line to give it height.
      Modifier.padding(vertical = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      PlayerIconView(level.icon, size = 15.dp)
      Box(
        Modifier
          .size(width = PlayerAdjustLevel.barWidthDp.dp, height = 4.dp)
          .clip(CircleShape)
          .background(Color.White.copy(alpha = 0.28f)),
      ) {
        if (level.level > 0f) {
          // at least the bar's height, so a low level still reads as a round dot.
          val fill = (PlayerAdjustLevel.barWidthDp * level.level.coerceAtMost(1f)).coerceAtLeast(4f)
          Box(
            Modifier
              .width(fill.dp)
              .fillMaxHeight()
              .clip(CircleShape)
              .background(Color.White),
          )
        }
      }
    }
  }
}
