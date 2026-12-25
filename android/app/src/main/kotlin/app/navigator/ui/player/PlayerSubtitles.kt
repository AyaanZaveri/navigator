package app.navigator.ui.player

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.Dp
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import app.navigator.core.SecondarySubtitleOpacity
import app.navigator.core.SubtitleBackground
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleOutline
import app.navigator.ui.player.components.PlayerSubtitleText
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
@Composable
internal fun PlayerTextSubtitles(
  player: Player?,
  fontSize: Dp,
  color: SubtitleColor,
  outline: SubtitleOutline,
  background: SubtitleBackground,
  maxTextWidth: Dp,
  modifier: Modifier = Modifier,
  // the second subtitle stacked above the main line, in one column so it follows the main block's height.
  above: (@Composable () -> Unit)? = null,
  isLive: Boolean = false,
) {
  val cues = rememberCues(player)
  val text = if (isLive) rememberCaptionText(player, cues) else plainSubtitleText(cues)
  Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    above?.invoke()
    if (text.isNotEmpty()) {
      PlayerSubtitleText(
        text = text,
        fontSize = fontSize,
        modifier = Modifier.widthIn(max = maxTextWidth),
        color = color,
        outline = outline,
        background = background,
      )
    }
  }
}

@OptIn(UnstableApi::class)
@Composable
private fun rememberCues(player: Player?): List<Cue> {
  var cues by remember(player) { mutableStateOf(emptyList<Cue>()) }
  DisposableEffect(player) {
    val listener = object : Player.Listener {
      override fun onCues(cueGroup: CueGroup) {
        cues = cueGroup.cues
      }
    }
    player?.addListener(listener)
    if (player?.isCommandAvailable(Player.COMMAND_GET_TEXT) == true) cues = player.currentCues.cues
    onDispose { player?.removeListener(listener) }
  }
  return cues
}

/** Captions that keep to the left may be typed a word at a time. Centered ones always come whole. */
@OptIn(UnstableApi::class)
private fun mayType(cues: List<Cue>): Boolean = cues.any { it.text != null && it.positionAnchor == Cue.ANCHOR_TYPE_START }

/** The caption lines to show: only finished ones, or everything once the typing rests. */
@OptIn(UnstableApi::class)
@Composable
private fun rememberCaptionText(player: Player?, cues: List<Cue>): String {
  val lines = remember(player) { LiveCaptionLines() }
  var text by remember(player) { mutableStateOf("") }
  LaunchedEffect(lines, cues) {
    text = lines.update(plainSubtitleText(cues), mayType(cues))
    delay(LiveCaptionLines.REST_MS)
    text = lines.rest()
  }
  return text
}

// parity: player.subtitle-secondary
/**
 * The second subtitle line, drawn like the main one at the second size
 * and opacity. The alpha sits on one layer, so the outline and the fill
 * fade together instead of showing the stroke through the fill.
 */
@Composable
internal fun PlayerSecondarySubtitle(
  text: String,
  fontSize: Dp,
  opacityPercent: Int,
  color: SubtitleColor,
  outline: SubtitleOutline,
  background: SubtitleBackground,
  maxTextWidth: Dp,
  modifier: Modifier = Modifier,
) {
  if (text.isEmpty()) return
  PlayerSubtitleText(
    text = text,
    fontSize = fontSize,
    modifier = modifier.widthIn(max = maxTextWidth).alpha(SecondarySubtitleOpacity.alpha(opacityPercent)),
    color = color,
    outline = outline,
    background = background,
  )
}

/** Use plain text from active cues as iOS does. Media3 draws the picture cues. */
@OptIn(UnstableApi::class)
internal fun plainSubtitleText(cues: List<Cue>): String = cues
  .mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
  .joinToString("\n")
