package app.navigator.ui.player

import android.content.Context
import android.graphics.Color
import android.view.accessibility.CaptioningManager
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import app.navigator.R
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleOutline
import app.navigator.ui.player.components.PlayerSubtitleText

@OptIn(UnstableApi::class)
@Composable
internal fun PlayerTextSubtitles(
  player: Player?,
  fontSize: Dp,
  color: SubtitleColor,
  outline: SubtitleOutline,
  maxTextWidth: Dp,
  modifier: Modifier = Modifier,
) {
  var text by remember(player) { mutableStateOf("") }
  DisposableEffect(player) {
    val listener = object : Player.Listener {
      override fun onCues(cueGroup: CueGroup) {
        text = plainSubtitleText(cueGroup.cues)
      }
    }
    player?.addListener(listener)
    if (player?.isCommandAvailable(Player.COMMAND_GET_TEXT) == true) {
      text = plainSubtitleText(player.currentCues.cues)
    }
    onDispose { player?.removeListener(listener) }
  }
  if (text.isNotEmpty()) {
    PlayerSubtitleText(
      text = text,
      fontSize = fontSize,
      modifier = modifier.widthIn(max = maxTextWidth),
      color = color,
      outline = outline,
    )
  }
}

/** Use plain text from active cues as iOS does. Media3 draws the picture cues. */
@OptIn(UnstableApi::class)
internal fun plainSubtitleText(cues: List<Cue>): String = cues
  .mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
  .joinToString("\n")

@OptIn(UnstableApi::class)
internal data class SystemCaptions(val style: CaptionStyleCompat? = null, val fontScale: Float = 1f)

@OptIn(UnstableApi::class)
@Composable
internal fun rememberSystemCaptions(): SystemCaptions {
  val context = LocalContext.current
  val captions = remember(context) { context.getSystemService(CaptioningManager::class.java) }
  var preferences by remember(captions, context) { mutableStateOf(captions.readPreferences(context)) }
  DisposableEffect(captions, context) {
    val listener = object : CaptioningManager.CaptioningChangeListener() {
      override fun onEnabledChanged(enabled: Boolean) = refresh()
      override fun onFontScaleChanged(fontScale: Float) = refresh()
      override fun onUserStyleChanged(userStyle: CaptioningManager.CaptionStyle) = refresh()

      private fun refresh() {
        preferences = captions.readPreferences(context)
      }
    }
    captions?.addCaptioningChangeListener(listener)
    onDispose { captions?.removeCaptioningChangeListener(listener) }
  }
  return preferences
}

@OptIn(UnstableApi::class)
private fun CaptioningManager?.readPreferences(context: Context): SystemCaptions {
  if (this == null || !isEnabled) return SystemCaptions()
  val style = userStyle
  val typeface = style.typeface
  // Android's "Use app default" supplies no overrides. Keep Navigator's look in that case.
  val overridesAppearance = style.hasForegroundColor() || style.hasBackgroundColor() || style.hasWindowColor() ||
    style.hasEdgeType() || style.hasEdgeColor() || typeface != null
  if (!overridesAppearance) return SystemCaptions(fontScale = fontScale)
  return SystemCaptions(
    style = CaptionStyleCompat(
      if (style.hasForegroundColor()) style.foregroundColor else Color.WHITE,
      if (style.hasBackgroundColor()) style.backgroundColor else Color.TRANSPARENT,
      if (style.hasWindowColor()) style.windowColor else Color.TRANSPARENT,
      if (style.hasEdgeType()) style.edgeType else CaptionStyleCompat.EDGE_TYPE_OUTLINE,
      if (style.hasEdgeColor()) style.edgeColor else Color.BLACK,
      typeface ?: ResourcesCompat.getFont(context, R.font.sunghyun_sans_medium),
    ),
    fontScale = fontScale,
  )
}
