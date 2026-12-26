package app.navigator.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeSourceSelection
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/**
 * The content a layered surface blurs, the Android `BlurTargetView` of the
 * mobile app. The tab shell provides one around the tab screens; a title
 * page that opens a drawer provides its own with [rememberBlurTarget] and
 * [blurTarget]. Null where nothing can be blurred.
 */
val LocalBlurTarget = staticCompositionLocalOf<BlurTarget?> { null }

/** A handle to content that layered surfaces can blur. Make one with [rememberBlurTarget]. */
@Immutable
class BlurTarget internal constructor(internal val state: HazeState)

/** A new blur target for a screen's content. */
@Composable
fun rememberBlurTarget(): BlurTarget {
  val state = rememberHazeState()
  return remember(state) { BlurTarget(state) }
}

/**
 * Marks this content as the [target] that layered surfaces blur. Keep the
 * surface itself outside the content it blurs.
 */
fun Modifier.blurTarget(target: BlurTarget): Modifier = hazeSource(target.state)

/** True where Android can blur live content with the public API (Android 12, API 31). */
val blurAvailable: Boolean
  get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** What a glass surface draws where it cannot blur. */
sealed interface GlassFallback {
  /** The card color with a hairline border, the mobile `GlassSurface` default. */
  data object Surface : GlassFallback

  /** A solid fill and no border, for buttons, chips and the dot rail. */
  data class Fill(val color: Color) : GlassFallback
}

/**
 * The shadow under dark glass: the player's drawer, its speed menu and Up
 * Next card, and every menu in dark mode.
 *
 * Measured on an iPad, where the system draws the same shadow under a dark
 * drawer and a dark menu. It is wide and faint: 9% black at the edge, gone
 * 40dp out. A stronger or a tighter one shows as a dark band beside the
 * panel when the picture is bright.
 */
internal object GlassShadow {
  /** How soft it is, as the sigma of its blur. A CSS blur is twice this. */
  val sigma: Dp = 17.dp
  val offsetY: Dp = 8.dp
  val color: Color = Color.Black.copy(alpha = 0.185f)

  /** For `Modifier.dropShadow`, which follows a shape with unequal corners. Its radius is the sigma over 0.57735. */
  val drop: Shadow = Shadow(radius = sigma / 0.57735f, color = color, offset = DpOffset(0.dp, offsetY))
}

/** Draws [GlassShadow] around a rounded surface. A surface that fades passes its opacity as [alpha]; see [outsetShadow]. */
internal fun Modifier.glassShadow(corner: Dp, alpha: () -> Float = { 1f }): Modifier =
  outsetShadow(corner, blur = GlassShadow.sigma * 2, offsetY = GlassShadow.offsetY, color = GlassShadow.color, alpha = alpha)

/** [glassSurface] with explicit colors, for code outside composition. */
internal fun Modifier.layeredMaterial(
  shape: Shape,
  target: BlurTarget?,
  materialTint: Color,
  tint: Color?,
  fallback: GlassFallback,
  fallbackSurface: Color,
  fallbackBorder: Color,
  blurRadius: Dp = MaterialBlurRadius,
): Modifier {
  val clipped = this.clip(shape)
  if (tint != null) return clipped.background(tint, shape)
  if (target != null && blurAvailable) {
    return clipped.hazeBlur(
      input = HazeInput.Sources(target.state),
      style = layeredStyle(materialTint, blurRadius),
    )
  }
  return when (fallback) {
    GlassFallback.Surface -> clipped.background(fallbackSurface, shape).border(HairlineWidth, fallbackBorder, shape)
    is GlassFallback.Fill -> clipped.background(fallback.color, shape)
  }
}

/**
 * Draws this content on Navigator's layered material, the Android
 * `AndroidBlurMaterial` from mobile DESIGN.md ("Native navigation"):
 *
 * - On Android 12 and later, with a [target] to sample, it blurs the content
 *   behind the surface under an 80% theme tint (`#171717cc` dark,
 *   `#ffffffcc` light), clipped to [shape]. Half of the page's color comes
 *   through that tint, as in the player's drawer, but only 20% of its
 *   brightness, so text stays readable over bright artwork.
 * - Below Android 12, or with no target, it draws [fallback].
 * - With a [tint] (the View and Play pills) it draws the tint solid, as the
 *   Swift fallback does; Android never shows actions on translucent glass.
 *
 * Do not change the tint or blur for one surface; change this shared
 * material. Do not use it over the player's video: Haze cannot sample the
 * player's `SurfaceView`. The player's controls and menus use
 * `Modifier.videoGlass` instead, which blurs a small live copy of the frame.
 *
 *     Box(Modifier.glassSurface(RoundedCornerShape(Radius.surface))) { ... }
 */
@Composable
fun Modifier.glassSurface(
  shape: Shape,
  tint: Color? = null,
  fallback: GlassFallback = GlassFallback.Surface,
  target: BlurTarget? = LocalBlurTarget.current,
): Modifier {
  val palette = NavigatorTheme.palette
  return layeredMaterial(
    shape = shape,
    target = target,
    materialTint = palette.materialTint,
    tint = tint,
    fallback = fallback,
    fallbackSurface = palette.card,
    fallbackBorder = palette.border,
  )
}

/**
 * The blur behind the floating tab bar: a lighter veil than the drawer
 * material, so the page reads through (mobile `FloatingTabBlur`).
 */
internal fun Modifier.tabBarMaterial(shape: Shape, target: BlurTarget?, tint: Color, solid: Color): Modifier {
  val clipped = this.clip(shape)
  return if (target != null && blurAvailable) {
    clipped.hazeBlur(
      input = HazeInput.Sources(target.state),
      style = materialStyle(tint, TabBarBlurRadius),
      // the bar redraws its blur on every scroll frame; a half-size input
      // costs the gpu a quarter of the pixels and looks the same under this radius.
      performanceMode = HazePerformanceMode.Performance,
    )
  } else {
    // no blur below android 12: a near-opaque plate keeps labels legible.
    clipped.background(solid, shape)
  }
}

/**
 * The backdrop behind a floating sheet: on Android 12 and later, with a
 * [target], the page blurs under a [dim] veil; elsewhere the veil alone,
 * the mobile drawer backdrop.
 */
internal fun Modifier.scrimMaterial(target: BlurTarget?, dim: Color): Modifier =
  if (target != null && blurAvailable) {
    hazeBlur(
      input = HazeInput.Sources(target.state),
      style = HazeBlurStyle {
        blurRadius(SheetScrimBlurRadius)
        colorEffects(listOf(HazeColorEffect.tint(dim)))
        // where the renderer cannot blur, the plain dim stands in; the page stays visible.
        fallbackColorEffect(HazeColorEffect.tint(dim))
        noiseFactor(0f)
      },
    )
  } else {
    background(dim)
  }

/**
 * The full-page blur behind a held card menu (mobile `card-menu.tsx`): one
 * heavy blur with an ultra-thin material tint, faded with one opacity
 * rather than an animated radius. Draw it only where [blurAvailable].
 */
internal fun Modifier.backdropMaterial(target: BlurTarget, tint: Color): Modifier =
  this.hazeBlur(input = HazeInput.Sources(target.state), style = materialStyle(tint, BackdropBlurRadius))

/**
 * The blur behind a page header, the Android form of the iOS scroll edge
 * effect: one even blur of the page under the header, over [background],
 * the opaque page color the content sits on. [HeaderSurface] fades its foot
 * with a mask and draws its own veil, so this adds no tint and no gradient.
 * Draw it only where [blurAvailable].
 */
internal fun Modifier.headerMaterial(target: BlurTarget, background: Color): Modifier =
  hazeBlur(
    // the header usually sits inside another blur target (a sheet's, the tab shell's), and the
    // default selection then skips same-level sources. its own target only holds the page under it.
    input = HazeInput.Sources(target.state, selection = HazeSourceSelection.All),
    style = HazeBlurStyle {
      blurRadius(HeaderBlurRadius)
      // scroll content often has no fill of its own (the page color sits on a parent), so text
      // blurred over nothing came out faint and the sharp text under it showed through.
      backgroundColor(background)
      colorEffects(emptyList())
      // where the renderer cannot blur, the veil on top still keeps the header legible.
      noiseFactor(0f)
      // no haze progressive here: its api 33+ shader left text sharp under the header on a
      // pixel 10 (android 17), while the plain blur the tab bar uses works there.
    },
    // the header redraws its blur on every scroll frame, as the tab bar does; half-size input keeps it cheap.
    performanceMode = HazePerformanceMode.Performance,
  )

/**
 * Glass controls over a page (Back, the stream controls, round icon
 * buttons), the Android stand-in for the Liquid Glass the Swift app gives
 * them: on Android 12 and later, with a [target] to sample, the page under
 * the control blurs under [fill], over [background] where the page has no
 * fill of its own. Elsewhere [fill] draws solid. Keep [fill] translucent
 * where it should blur, or the blur cannot show through.
 */
internal fun Modifier.controlMaterial(shape: Shape, target: BlurTarget?, fill: Color, background: Color): Modifier {
  val clipped = this.clip(shape)
  if (target == null || !blurAvailable) return clipped.background(fill, shape)
  return clipped.hazeBlur(
    // controls sit inside the sheet's and tab shell's targets too; only their own page is under them.
    input = HazeInput.Sources(target.state, selection = HazeSourceSelection.All),
    style = HazeBlurStyle {
      blurRadius(ControlBlurRadius)
      backgroundColor(background)
      colorEffects(listOf(HazeColorEffect.tint(fill)))
      // where the renderer cannot blur, the tint at near full strength keeps the glyph legible.
      fallbackColorEffect(HazeColorEffect.tint(fill.copy(alpha = maxOf(fill.alpha, 0.9f))))
      noiseFactor(0f)
    },
    // small surfaces, but they redraw on every scroll frame like the header.
    performanceMode = HazePerformanceMode.Performance,
  )
}

/**
 * The layered material's blur. A plain tint fades the page's color as much as
 * its brightness, which left the sheets a flat gray. This keeps the brightness
 * share the [tint] leaves ([Color.alpha]) and lets [MaterialPageColor] of the
 * color through, so artwork glows in the glass and text keeps its contrast.
 */
private fun layeredStyle(tint: Color, radius: Dp): HazeBlurStyle {
  val matrix = layeredMatrix(tint)
  return HazeBlurStyle {
    blurRadius(radius)
    colorEffects(listOf(HazeColorEffect.colorFilter(ColorFilter.colorMatrix(matrix))))
    // where the renderer cannot blur, the tint alone stands in, at full strength.
    fallbackColorEffect(HazeColorEffect.tint(tint.copy(alpha = 0.94f)))
    noiseFactor(0f)
  }
}

/** What the layered material does to each blurred pixel. */
internal fun layeredMatrix(tint: Color): ColorMatrix {
  val brightness = 1f - tint.alpha
  val color = MaterialPageColor
  // each channel is the tint, plus the page's luma at one share and its distance from luma at another.
  val luma = brightness - color
  val red = luma * 0.2126f
  val green = luma * 0.7152f
  val blue = luma * 0.0722f
  val veil = 255f * tint.alpha
  return ColorMatrix(
    floatArrayOf(
      color + red, green, blue, 0f, veil * tint.red,
      red, color + green, blue, 0f, veil * tint.green,
      red, green, color + blue, 0f, veil * tint.blue,
      0f, 0f, 0f, 1f, 0f,
    ),
  )
}

private fun materialStyle(tint: Color, radius: Dp): HazeBlurStyle =
  HazeBlurStyle {
    blurRadius(radius)
    colorEffects(listOf(HazeColorEffect.tint(tint)))
    // where the renderer cannot blur, the tint alone stands in, at full strength.
    fallbackColorEffect(HazeColorEffect.tint(tint.copy(alpha = 0.94f)))
    noiseFactor(0f)
  }

/** Wide enough that a poster reads as color behind the rows: at 24dp its shapes showed between them. */
internal val MaterialBlurRadius: Dp = 36.dp

/** How much of the page's color the layered material shows. The text colors in `Palette` are measured against it. */
private const val MaterialPageColor = 0.5f

/** expo-blur intensity 70 on the tab bar. */
internal val TabBarBlurRadius: Dp = 28.dp

/** The page behind a floating sheet softens, lighter than the material so its shape still reads. */
internal val SheetScrimBlurRadius: Dp = 16.dp

/** expo-blur intensity 100 behind a held card menu, the heaviest blur in the app. */
internal val BackdropBlurRadius: Dp = 32.dp

/** The scroll edge blur under a page header: text under it reads as frost, not as words. */
internal val HeaderBlurRadius: Dp = 24.dp

/** Glass controls: the artwork under Back reads as color, not as shapes. */
internal val ControlBlurRadius: Dp = 16.dp

/** A one-pixel-class hairline. */
internal val HairlineWidth: Dp = 0.5.dp

@Preview
@Composable
private fun GlassSurfacePreview() {
  NavigatorTheme(darkTheme = true) {
    Column(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      Box(
        Modifier
          .fillMaxWidth()
          .glassSurface(RoundedCornerShape(Radius.surface))
          .padding(Spacing.l),
      ) {
        Text("Surface")
      }
      Box(
        Modifier
          .padding(top = Spacing.l)
          .size(48.dp)
          .glassSurface(CircleShape, fallback = GlassFallback.Fill(NavigatorTheme.palette.secondary)),
      )
    }
  }
}
