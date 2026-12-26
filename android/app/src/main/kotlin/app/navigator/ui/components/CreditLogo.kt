package app.navigator.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.Lucide
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * How the licenses screen draws an entry's logo, ported from
 * `CreditLogo.swift`. Logo drawables are named `credit_<id>`; their sources
 * are listed in the credit logos notice.
 */
sealed interface CreditLogo {
  /**
   * A logo drawable in its own colors. A one-color logo needs a
   * `drawable-night` variant so it stays visible in dark mode.
   */
  data class Color(@param:DrawableRes val drawable: Int) : CreditLogo

  /** A square, full-bleed app icon drawable, clipped to rounded corners. */
  data class AppIcon(@param:DrawableRes val drawable: Int) : CreditLogo

  /** A Lucide icon on a muted tile, for an entry with no logo of its own. */
  data class Symbol(val icon: Lucide) : CreditLogo

  /** Short text on a muted tile, for an entry with no logo of its own. */
  data class Monogram(val text: String) : CreditLogo

  /** The Navigator mark on a teal tile, for a choice that Navigator makes. */
  data object Navigator : CreditLogo

  /**
   * A mark the app draws in code. Android only: the Swift app ships these
   * as images, and drawing them needs no extra drawables.
   */
  data class Drawn(val mark: DrawnMark) : CreditLogo
}

/** Marks [CreditLogo.Drawn] can draw. */
enum class DrawnMark {
  /** The Spindle mark on a dark tile, like the app icon. */
  navigator,

  /** The one-color Jellyfin icon. */
  jellyfin,
}

/**
 * An entry's logo, fitted inside a square of [size] so names line up in
 * the list. Decorative: the row's label names the entry.
 */
@Composable
fun CreditLogoView(logo: CreditLogo, size: Dp, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  // the corner radius of an app icon or tile, as a share of its size.
  val shape = RoundedCornerShape(size * CORNER_RATIO)
  Box(modifier.size(size).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
    when (logo) {
      is CreditLogo.Color -> Image(
        painterResource(logo.drawable),
        contentDescription = null,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Fit,
      )
      is CreditLogo.AppIcon -> Image(
        painterResource(logo.drawable),
        contentDescription = null,
        modifier = Modifier
          .fillMaxSize()
          .clip(shape),
        contentScale = ContentScale.Fit,
      )
      is CreditLogo.Symbol -> Tile(shape) {
        LucideIcon(logo.icon, size = size * 0.6f, tint = palette.mutedForeground)
      }
      is CreditLogo.Monogram -> Tile(shape) {
        // a fixed size: the tile does not grow with the font scale.
        val fontSize = with(LocalDensity.current) { (size * 0.46f).toSp() }
        Text(
          logo.text,
          style = TypeRole.body.face(NavigatorFace.semibold).style.copy(fontSize = fontSize, lineHeight = fontSize),
          color = palette.mutedForeground,
          maxLines = 1,
          overflow = TextOverflow.Clip,
        )
      }
      CreditLogo.Navigator -> Box(
        Modifier
          .fillMaxSize()
          .clip(shape)
          .background(NavigatorTileFill),
        contentAlignment = Alignment.Center,
      ) {
        NavigatorMark(size = size * 0.75f, color = androidx.compose.ui.graphics.Color.White)
      }
      is CreditLogo.Drawn -> when (logo.mark) {
        DrawnMark.navigator -> Box(
          Modifier
            .fillMaxSize()
            .clip(shape)
            .background(NavigatorAppIconFill),
          contentAlignment = Alignment.Center,
        ) {
          NavigatorMark(size = size * 0.7f)
        }
        DrawnMark.jellyfin -> JellyfinMark(size = size * 0.92f)
      }
    }
  }
}

@Composable
private fun Tile(shape: RoundedCornerShape, content: @Composable () -> Unit) {
  val palette = NavigatorTheme.palette
  Box(
    Modifier
      .fillMaxSize()
      .clip(shape)
      .background(palette.muted, shape)
      .border(HairlineWidth, palette.border, shape),
    contentAlignment = Alignment.Center,
  ) { content() }
}

private const val CORNER_RATIO = 0.225f

// the app icon's dark plate, so the drawn navigator credit reads as the icon in both themes.
private val NavigatorAppIconFill = androidx.compose.ui.graphics.Color(0xFF0B1013)

// that plate would be lost on a dark card, so the tile of a choice has one teal in both themes.
private val NavigatorTileFill = androidx.compose.ui.graphics.Color(0xFF1B9388)

@Preview(showBackground = true)
@Composable
private fun CreditLogoPreview() {
  NavigatorTheme(darkTheme = false) {
    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.s)) {
      CreditLogoView(CreditLogo.Drawn(DrawnMark.navigator), size = 24.dp)
      CreditLogoView(CreditLogo.Drawn(DrawnMark.jellyfin), size = 24.dp)
      CreditLogoView(CreditLogo.Navigator, size = 24.dp)
      CreditLogoView(CreditLogo.Symbol(Lucide.tv), size = 24.dp)
      CreditLogoView(CreditLogo.Monogram("Aa"), size = 24.dp)
      CreditLogoView(CreditLogo.Monogram("K"), size = 56.dp)
    }
  }
}
