package app.navigator.ui.player.components

import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.IconElement
import app.navigator.core.Lucide
import app.navigator.core.SVGPath
import app.navigator.core.player.PlayerDrawerSizes
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.toComposePath
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.TypeRole
import java.util.concurrent.ConcurrentHashMap

/**
 * Colour for the player chrome, from `PlayerStyle.swift` and the mobile
 * player components. The player is always dark, whatever the app's
 * appearance, so these are fixed values and not palette tokens.
 */
object PlayerColors {
  /** The timeline's empty track, and what is loaded on top of it. */
  val track = Color.White.copy(alpha = 0.26f)
  val trackLoaded = Color.White.copy(alpha = 0.22f)

  /** The top and bottom legibility gradient behind the chrome. */
  val scrim: Brush by lazy { scrim(0f, Float.POSITIVE_INFINITY) }

  /** [scrim] from [top] to [bottom], in px, for a surface that covers only a part of it. */
  fun scrim(top: Float, bottom: Float): Brush =
    Brush.verticalGradient(*scrimStops.map { (at, alpha) -> at to Color.Black.copy(alpha = alpha) }.toTypedArray(), startY = top, endY = bottom)

  private val scrimStops = listOf(0f to 0.49f, 0.22f to 0.22f, 0.56f to 0.22f, 0.78f to 0.56f, 1f to 0.88f)

  /** How dark [scrim] is [at] of the way down, 0 to 1. */
  fun scrimAlpha(at: Float): Float {
    val y = at.coerceIn(0f, 1f)
    val next = scrimStops.indexOfFirst { it.first >= y }.coerceAtLeast(1)
    val (from, a) = scrimStops[next - 1]
    val (to, b) = scrimStops[next]
    return a + (b - a) * (y - from) / (to - from)
  }

  val time: Color = Color.White.copy(alpha = 0.72f)
  val metadata: Color = Color.White.copy(alpha = 0.78f)

  // the *Fill colors are the fallbacks: what a surface draws where it cannot
  // blur the video (below android 12, before the first frame is copied, or a
  // protected stream). the *Glass values are the veils over the blurred video.

  /** The static translucent fill of round chrome controls, the expo android value. */
  val controlFill: Color = Color(28, 28, 32).copy(alpha = 0.72f)

  /** A control that is on: its panel is open or its setting moved off the default. */
  val controlActiveFill: Color = Color.White.copy(alpha = 0.24f)

  /** Status pills: "2× speed", "Buffering…", "+10s". */
  val statusFill: Color = Color(18, 18, 22).copy(alpha = 0.84f)

  /** The drawer and the Up Next card where the video cannot be blurred: fully opaque. */
  val drawerFill: Color = Color(20, 20, 24)

  /** The speed menu where the video cannot be blurred: the dark app popover, about #171717, opaque. */
  val menuFill: Color = Color(0xFF171717)

  // the veils adapt to the video under them (see [VideoVeil]): thin with a faint white lift on
  // dark scenes, so the blur reads as glass, and only as dark as white content needs on bright
  // ones. fixed veils dark enough for an all-white frame made every control look black on the
  // dark scenes most of a film is. the minimum contrast over any brightness is next to each value
  // (gamma-encoded mix, checked in PlayerVideoGlassTest).

  /** The veil on round controls: oklch(0.30 0.006 285). A white glyph keeps about 3.9:1 at worst (icons need 3:1). */
  val controlGlass: VideoVeil = VideoVeil(Color(45, 45, 49), minAlpha = 0.16f, maxAlpha = 0.7f, target = 0.5f, lift = 0.08f)

  /**
   * An on control over blurred video: a fixed lighter veil, so the on state
   * stays a steady cue. Clearly lighter than [controlGlass] on dark video;
   * a white glyph keeps about 2.6:1 on a white frame, where the old 24%
   * white fill over the raw video had none.
   */
  val controlActiveGlass: VideoVeil = VideoVeil.fixed(Color(91, 91, 94).copy(alpha = 0.58f))

  /** The veil on status pills and the time bubble, which hold 13sp text: about 4.9:1 at worst. */
  val statusGlass: VideoVeil = VideoVeil(Color(45, 45, 49), minAlpha = 0.28f, maxAlpha = 0.74f, target = 0.44f, lift = 0.06f)

  /** The veil on the drawer and Up Next card: oklch(0.24 0.006 285); their 58% white detail text keeps about 4.6:1 at worst. */
  val drawerGlass: VideoVeil = VideoVeil(Color(31, 31, 34), minAlpha = 0.5f, maxAlpha = 0.9f, target = 0.26f)

  /** The veil on the speed menu, which holds only white 15sp rows: about 4.9:1 at worst. */
  val menuGlass: VideoVeil = VideoVeil(Color(31, 31, 34), minAlpha = 0.4f, maxAlpha = 0.78f, target = 0.44f, lift = 0.05f)
  val menuSelectedFill: Color = Color.White.copy(alpha = 0.1f)

  val drawerSection: Color = Color.White.copy(alpha = 0.58f)
  val drawerDetail: Color = Color.White.copy(alpha = 0.58f)
  val drawerProgressTrack: Color = Color.White.copy(alpha = 0.2f)
  val drawerRow: Color = Color.White.copy(alpha = 0.92f)
  val drawerSelectedFill: Color = Color.White.copy(alpha = 0.14f)
  val drawerIcon: Color = Color.White.copy(alpha = 0.62f)

  /** Audio format logos in drawer rows: a little brighter than the detail text, as the thin atmos and truehd marks wash out at 58%. */
  val drawerFormat: Color = Color.White.copy(alpha = 0.72f)

  /** The dim behind an open drawer, over the video. */
  val drawerDim: Color = Color.Black.copy(alpha = 0.3f)
}

/**
 * Every text style in the player, one per style in `PlayerFont` in
 * `PlayerStyle.swift`. Sizes are sp, so they follow the system font size,
 * except subtitles, which are sized by the window.
 */
object PlayerType {
  // tabular figures, so a ticking clock never changes width.
  private const val tabular = "tnum"

  /** The show or movie name: 22 on phones, 28 on tablets, tracking -0.3. */
  fun title(size: Float, lineHeight: Float): TextStyle =
    TypeRole(NavigatorFace.semibold, size, lineHeight, -0.3f / size).style

  /** The year or episode line above the title. */
  val metadata: TextStyle = TypeRole(NavigatorFace.medium, 14f).style

  /** A live channel's name on that line, in the weight it has in the guide. */
  val channel: TextStyle = TypeRole(NavigatorFace.semibold, 14f).style
  val time: TextStyle = TypeRole(NavigatorFace.semibold, 13f).style.copy(fontFeatureSettings = tabular)
  val status: TextStyle = TypeRole(NavigatorFace.semibold, 13f).style.copy(fontFeatureSettings = tabular)
  val speedBadge: TextStyle = TypeRole(NavigatorFace.semibold, 12f).style.copy(fontFeatureSettings = tabular)
  val errorTitle: TextStyle = TypeRole(NavigatorFace.semibold, 18f).style
  val errorDetail: TextStyle = TypeRole(NavigatorFace.regular, 14f, 20f).style
  val retry: TextStyle = TypeRole(NavigatorFace.semibold, 15f).style
  val loadingTitle: TextStyle = TypeRole(NavigatorFace.semibold, 24f).style
  // drawer text is sized by the drawer: larger on a full-size tablet.
  fun drawerTitle(sizes: PlayerDrawerSizes): TextStyle = TypeRole(NavigatorFace.semibold, sizes.titleFont.toFloat()).style
  fun drawerSection(sizes: PlayerDrawerSizes): TextStyle = TypeRole(NavigatorFace.semibold, sizes.sectionFont.toFloat()).style
  fun drawerRow(sizes: PlayerDrawerSizes): TextStyle = TypeRole(NavigatorFace.medium, sizes.rowFont.toFloat()).style
  fun drawerDetail(sizes: PlayerDrawerSizes): TextStyle =
    TypeRole(NavigatorFace.regular, sizes.detailFont.toFloat()).style.copy(fontFeatureSettings = tabular)
  fun drawerEmpty(sizes: PlayerDrawerSizes): TextStyle =
    TypeRole(NavigatorFace.regular, sizes.emptyFont.toFloat(), sizes.emptyFont.toFloat() * 20f / 14f).style
  val speedRow: TextStyle = TypeRole(NavigatorFace.medium, 15f).style.copy(fontFeatureSettings = tabular)
  fun skipPill(size: Float): TextStyle = TypeRole(NavigatorFace.semibold, size).style
  val upNextCaption: TextStyle = TypeRole(NavigatorFace.medium, 12f).style
  val upNextTitle: TextStyle = TypeRole(NavigatorFace.semibold, 15f, 20f).style
  val upNextAction: TextStyle = TypeRole(NavigatorFace.semibold, 14f).style
  val upNextTimer: TextStyle = TypeRole(NavigatorFace.medium, 12f).style.copy(fontFeatureSettings = tabular)
}

/** Durations from the Swift chrome, on the app's ease-out curve. */
object PlayerMotion {
  /** cubic-bezier(0.23, 1, 0.32, 1), the overlay ease. */
  fun <T> ease(durationMillis: Int): TweenSpec<T> = tween(durationMillis, easing = Motion.easeOutCurve)

  /** Chrome fades in over 200ms and out over 160ms: exits run shorter than enters. */
  const val chromeIn: Int = 200
  const val chromeOut: Int = 160

  /** The title and utility row: a little quicker, so they leave first while scrubbing. */
  const val secondaryIn: Int = 180
  const val secondaryOut: Int = 120

  /** Status pills. */
  const val pillIn: Int = 140
  const val pillOut: Int = 120

  /** The brightness and volume level: a short fade both ways, since it comes and goes with every swipe. */
  const val adjustFade: Int = 150
}

/** The speaker shared by Lucide `volume-2`, `volume-1` and `volume-x`. */
private object PlayerIconSpeaker {
  const val body = "M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z"
}

/**
 * The one place the player draws icons: Lucide icons from the shared set,
 * plus the ones the shared set lacks (picture in picture, skip forward,
 * minus, plus and the three volume levels), drawn from their Lucide path data. Mapping and sizes
 * follow `PlayerIcons.swift`.
 */
enum class PlayerIcon(internal val lucide: Lucide?, internal val paths: List<String> = emptyList()) {
  close(Lucide.x),
  play(Lucide.play),
  pause(Lucide.pause),
  replay(Lucide.rotateCcw),
  chevronsLeft(Lucide.chevronsLeft),
  chevronsRight(Lucide.chevronsRight),
  fastForward(Lucide.fastForward),
  captions(Lucide.captions),
  captionsOff(Lucide.captionsOff),
  listVideo(Lucide.listVideo),
  layers(Lucide.layers),
  check(Lucide.check),
  chevronDown(Lucide.chevronDown),
  circleHelp(Lucide.circleHelp),
  clapperboard(Lucide.clapperboard),
  earth(Lucide.globe2),
  gauge(Lucide.gauge),
  fitScan(Lucide.scan),
  fitCrop(Lucide.crop),
  fitStretch(Lucide.moveHorizontal),
  seekBack(Lucide.seek10Backward),
  seekForward(Lucide.seek10Forward),
  pip(null, listOf("M21 9V6a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2v10c0 1.1.9 2 2 2h4", "M14 13h6a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-6a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2z")),
  skipForward(null, listOf("M21 4v16", "M6.029 4.285A2 2 0 0 0 3 6v12a2 2 0 0 0 3.029 1.715l9.997-5.998a2 2 0 0 0 .01-3.437z")),
  minus(null, listOf("M5 12h14")),
  plus(null, listOf("M5 12h14", "M12 5v14")),
  brightness(Lucide.sun),
  volume(null, listOf(PlayerIconSpeaker.body, "M16 9a5 5 0 0 1 0 6", "M19.364 18.364a9 9 0 0 0 0-12.728")),
  volumeLow(null, listOf(PlayerIconSpeaker.body, "M16 9a5 5 0 0 1 0 6")),
  volumeMuted(null, listOf(PlayerIconSpeaker.body, "m22 9-6 6", "m16 9 6 6")),
  ;

  /** Mobile fills these with the icon colour. */
  val filled: Boolean get() = this == play || this == pause || this == fastForward

  /** The stroke width on the 24-point grid: the custom seek glyphs use 1.75. */
  val strokeWidth: Float get() = if (this == seekBack || this == seekForward) 1.75f else 2f
}

/** Draws a [PlayerIcon] at [size]. Decorative: label the control that holds it. */
@Composable
fun PlayerIconView(
  icon: PlayerIcon,
  modifier: Modifier = Modifier,
  size: Dp = 20.dp,
  color: Color = Color.White,
  strokeWidth: Float? = null,
) {
  val lucide = icon.lucide
  if (lucide != null) {
    LucideIcon(lucide, modifier, size = size, strokeWidth = strokeWidth ?: icon.strokeWidth, filled = icon.filled, tint = color)
    return
  }
  val path = PlayerIconPaths.path(icon)
  val width = strokeWidth ?: icon.strokeWidth
  Canvas(modifier.size(size).clearAndSetSemantics { }) {
    val scale = minOf(this.size.width, this.size.height) / 24f
    translate(left = (this.size.width - 24f * scale) / 2f, top = (this.size.height - 24f * scale) / 2f) {
      scale(scale, pivot = Offset.Zero) {
        if (icon.filled) drawPath(path, color, style = Fill)
        drawPath(path, color, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
      }
    }
  }
}

private object PlayerIconPaths {
  private val cache = ConcurrentHashMap<PlayerIcon, Path>()

  fun path(icon: PlayerIcon): Path = cache.getOrPut(icon) {
    SVGPath.path(icon.paths.map { IconElement.Path(it) }).toComposePath()
  }
}

/** The framing modes the fit button cycles, mapped from the engine's `PlayerVideoFit`. */
@Immutable
enum class PlayerFraming {
  fit,
  fill,
  stretch,
  ;

  val next: PlayerFraming get() = entries[(ordinal + 1) % entries.size]

  internal val icon: PlayerIcon
    get() = when (this) {
      fit -> PlayerIcon.fitScan
      fill -> PlayerIcon.fitCrop
      stretch -> PlayerIcon.fitStretch
    }
}
