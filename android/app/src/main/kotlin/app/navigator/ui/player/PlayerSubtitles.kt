package app.navigator.ui.player

import android.content.Context
import android.graphics.Color
import android.text.Layout
import android.util.TypedValue
import android.view.accessibility.CaptioningManager
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import app.navigator.R
import app.navigator.core.SecondarySubtitleOpacity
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
  // the second subtitle stacked above the main line, in one column so it follows the main block's height.
  above: (@Composable () -> Unit)? = null,
  isLive: Boolean = false,
) {
  val cues = rememberCues(player)
  val text = plainSubtitleText(cues)
  val typed = isLive && isTyped(cues)
  Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    above?.invoke()
    if (text.isNotEmpty()) {
      PlayerSubtitleText(
        text = text,
        fontSize = fontSize,
        modifier = if (typed) Modifier.width(typedWidth(fontSize, maxTextWidth)) else Modifier.widthIn(max = maxTextWidth),
        color = color,
        outline = outline,
        leading = typed,
      )
    }
  }
}

/**
 * A channel's captions in the viewer's Android caption style. Media3 would
 * draw them where the broadcaster put them, which is over the player's
 * controls and at one side of the picture.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun PlayerSystemCaptions(player: Player?, style: CaptionStyleCompat, fontSize: Dp, bottomFraction: Float, maxTextWidth: Dp, modifier: Modifier = Modifier) {
  val cues = rememberCues(player)
  val text = plainSubtitleText(cues)
  val typed = isTyped(cues)
  BoxWithConstraints(modifier) {
    val edge = ((maxWidth - typedWidth(fontSize, maxTextWidth)) / 2 / maxWidth).coerceAtLeast(0f)
    AndroidView(
      factory = { SubtitleView(it) },
      update = { view ->
        view.setStyle(style)
        view.setFixedTextSize(TypedValue.COMPLEX_UNIT_DIP, fontSize.value)
        view.setBottomPaddingFraction(bottomFraction)
        val cue = Cue.Builder().setText(text)
        if (typed) cue.setPosition(edge).setPositionAnchor(Cue.ANCHOR_TYPE_START).setTextAlignment(Layout.Alignment.ALIGN_NORMAL)
        view.setCues(if (text.isEmpty()) emptyList() else listOf(cue.build()))
      },
      modifier = Modifier.fillMaxSize(),
    )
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

/** Live captions grow a word at a time from the left. Centered, each new word would move the line. */
@OptIn(UnstableApi::class)
internal fun isTyped(cues: List<Cue>): Boolean = cues.any { it.text != null && it.positionAnchor == Cue.ANCHOR_TYPE_START }

/** About the 32 letters a caption line can hold, so the block sits in the middle of the picture. */
private fun typedWidth(fontSize: Dp, max: Dp): Dp = minOf(fontSize * 16, max)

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
  )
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
