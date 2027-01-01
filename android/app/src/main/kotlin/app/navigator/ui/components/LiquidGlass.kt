/*
 * Adapted from kushagrasinghx/BitChord's LiquidGlass.kt (GPL-3.0), which adapted
 * EchoMusicApp/Echo-Music's GlassEffectConfig and Modifier.liquidGlass (GPL-3.0).
 * The rendering is Kyant0/backdrop (Apache-2.0), vendored in
 * [app.navigator.ui.components.backdrop].
 */
package app.navigator.ui.components

import android.os.Build
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import app.navigator.ui.theme.NavigatorTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.core.LiquidGlassPolicy
import app.navigator.ui.components.backdrop.highlight.HighlightElement
import app.navigator.ui.components.backdrop.internal.ShapeProvider
import app.navigator.ui.components.backdrop.Backdrop
import app.navigator.ui.components.backdrop.backdrops.LayerBackdrop
import app.navigator.ui.components.backdrop.backdrops.rememberLayerBackdrop
import app.navigator.ui.components.backdrop.drawBackdrop
import app.navigator.ui.components.backdrop.effects.blur
import app.navigator.ui.components.backdrop.effects.colorControls
import app.navigator.ui.components.backdrop.effects.lens
import app.navigator.ui.components.backdrop.highlight.Highlight
import app.navigator.ui.components.backdrop.shadow.Shadow

/**
 * True where liquid glass can draw. The lens is a runtime shader, which
 * Android has from 13 (API 33). Below that, surfaces keep the Haze blur.
 */
val liquidGlassAvailable: Boolean
  get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/**
 * True when liquid glass should draw: Android 13 or later and the Liquid
 * glass setting on (`LiquidGlassPolicy`, as the swift app decides it).
 */
@Composable
fun rememberUsesLiquidGlass(): Boolean {
  if (!liquidGlassAvailable || LocalSolidControls.current) return false
  val enabled by LocalAppContainer.current.appSettings.liquidGlassEnabled.collectAsStateWithLifecycle()
  return LiquidGlassPolicy.usesNativeGlass(systemSupportsGlass = true, reduceTransparency = false, enabledInSettings = enabled)
}

/**
 * The page that liquid glass surfaces bend and blur, recorded with
 * `Modifier.layerBackdrop`. Null where glass is not available.
 */
val LocalGlassBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/**
 * A recording of the content it is set on, painted over [background].
 * The tab pages do not paint a background of their own; without it, the
 * recording is clear wherever a page shows no artwork, and the glass shows
 * the sharp page through it instead of a blur.
 */
@Composable
fun rememberGlassBackdrop(background: Color): LayerBackdrop {
  val onDraw: ContentDrawScope.() -> Unit = remember(background) {
    {
      drawRect(background)
      drawContent()
    }
  }
  return rememberLayerBackdrop(onDraw = onDraw)
}

// apple-matched values from echo's GlassEffectConfig: fixed, not settings.
private const val Saturation = 1.5f
private const val BlurRadiusDp = 8f

/**
 * The blur under glass that holds a list of text (the menus): heavy enough
 * that what is behind reads as color, not shapes, as iOS menus do.
 */
internal val MenuGlassBlur = 24.dp
private const val LensHeightDp = 24f
private const val LensAmountDp = 24f

/**
 * The fraction of the surface's size the glass records and processes at. A
 * third is nine times fewer pixels through the color matrix, the blur and the
 * lens shader, and the blur hides the upscale.
 */
private const val ResolutionScale = 0.33f

/**
 * Liquid glass, as iOS 26 draws it: the page under the surface is saturated,
 * blurred and bent at the rim like a lens, under a [tint] veil, with a light
 * rim and a soft shadow. [shape] must be a [CornerBasedShape], because the
 * lens shader only knows rounded rectangles. With [exported], the glass it
 * draws (without its rim or shadow) is also recorded there, so a lens above
 * it (the tab bar's selection pill) can bend the glass, not the page.
 * Pass [shadow] false for a surface that draws its own (the menus), and a
 * larger [blurRadius] where text sits on the glass (the menus again), so
 * the shapes behind it do not read through.
 *
 * Only call it where [liquidGlassAvailable] is true.
 */
@Composable
fun Modifier.liquidGlass(
  backdrop: Backdrop,
  shape: CornerBasedShape,
  tint: Color,
  exported: LayerBackdrop? = null,
  shadow: Boolean = true,
  blurRadius: Dp = BlurRadiusDp.dp,
): Modifier {
  val density = LocalDensity.current
  val blurPx = with(density) { blurRadius.toPx() } * ResolutionScale
  val lensHeightPx = with(density) { LensHeightDp.dp.toPx() } * ResolutionScale
  val lensAmountPx = with(density) { LensAmountDp.dp.toPx() } * ResolutionScale
  return drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
      colorControls(saturation = Saturation)
      blur(blurPx)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        lens(
          refractionHeight = lensHeightPx,
          refractionAmount = lensAmountPx,
          depthEffect = true,
          chromaticAberration = true,
        )
      }
    },
    highlight = { Highlight.Default },
    shadow = { if (shadow) Shadow.Default else null },
    onDrawSurface = { drawRect(color = tint, size = size) },
    exportedBackdrop = exported,
    backdropScale = ResolutionScale,
  )
}

/**
 * Only the rim of liquid glass (the light along its edge), for a control
 * that keeps its own fill over a plain page. There a lens would bend one
 * flat color and change nothing you could see; the rim is the part that
 * reads as glass, and it costs a stroke, not a page recording.
 */
fun Modifier.liquidGlassRim(shape: CornerBasedShape, alpha: Float = 1f): Modifier {
  val highlight = if (alpha >= 1f) Highlight.Default else Highlight(alpha = alpha)
  return then(HighlightElement(shapeProvider = ShapeProvider { shape }, highlight = { highlight }))
}

/**
 * The glass rim when the Liquid glass setting is on, for pills and round
 * buttons inside page content (Play, Download, Like, Watched). The swift
 * app draws all of them on glass. They scroll with the content, so a lens
 * would have to record the page around itself; and they sit on the page
 * fill or the artwork's fade to it, where a lens shows nothing. The rim is
 * the part that reads as glass there. Large surfaces pass a lower [alpha]:
 * at full strength the rim along a whole card reads as a bright outline.
 */
@Composable
internal fun Modifier.glassRim(shape: CornerBasedShape, alpha: Float = 1f): Modifier =
  if (rememberUsesLiquidGlass()) liquidGlassRim(shape, alpha) else this

/**
 * The page under a header's controls (Back, the account pill, the stream
 * controls), recorded for their liquid glass. A page provides it around its
 * toolbar only, never around the content it records, or the glass would
 * sample itself. Null where the controls sit on a plain page.
 */
val LocalControlGlass = compositionLocalOf<Backdrop?> { null }

/**
 * True inside a panel that is already glass, such as the filters sheet:
 * controls there draw solid, with no glass rim, as iOS turns
 * `usesLiquidGlass` off in its filters drawer. Glass on the glass panel
 * picked up the posters behind it, and a red one read as selected.
 */
val LocalSolidControls = compositionLocalOf { false }

/**
 * The surface of a round header control. With liquid glass off it is the
 * control material ([controlMaterial]: [fill], frosted over [blur]). With it
 * on and a [glass] recording (a control over artwork), it is liquid glass
 * under [veil]; with no recording (a plain page), the control keeps its
 * fill and gains the glass rim.
 *
 * Key the control on [rememberUsesLiquidGlass] where it passes a [blur]:
 * swapping the frosted blur into a live modifier chain hangs in Haze.
 */
@Composable
internal fun Modifier.controlGlass(
  shape: CornerBasedShape,
  blur: BlurTarget?,
  fill: Color,
  glass: Backdrop? = LocalControlGlass.current,
  veil: Color = fill,
  glassBlurRadius: Dp = BlurRadiusDp.dp,
): Modifier {
  val background = NavigatorTheme.palette.background
  if (!rememberUsesLiquidGlass()) return controlMaterial(shape, blur, fill, background)
  if (glass != null) return liquidGlass(glass, shape, tint = veil, blurRadius = glassBlurRadius)
  return controlMaterial(shape, blur, fill, background).liquidGlassRim(shape)
}
