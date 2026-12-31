package app.navigator.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * The neutral Navigator palette for one appearance. Values are the sRGB
 * conversions of `mobile/global.css`, as in `Palette.swift`. Read the
 * current set with `NavigatorTheme.palette`:
 *
 *     Text(title, color = NavigatorTheme.palette.mutedForeground)
 *
 * Teal (`primary`) is for the few places the Swift app uses it: links, the
 * focus ring, toggles and the primary badge. Surfaces stay neutral.
 */
@Immutable
data class Palette(
  val isDark: Boolean,
  val background: Color,
  val foreground: Color,
  val brand: Color,
  val card: Color,
  val cardForeground: Color,
  val popover: Color,
  val popoverForeground: Color,
  val primary: Color,
  val primaryForeground: Color,
  val secondary: Color,
  val secondaryForeground: Color,
  val muted: Color,
  val mutedForeground: Color,
  /**
   * Secondary text on a translucent sheet. The layered material shows 20%
   * of the blurred page's brightness, so the surface ranges from #CCCCCC to
   * white in light mode and from #121212 to #454545 in dark mode, and 50% of
   * its color; this stays at 4.5:1 over any page, vivid artwork included.
   */
  val glassMutedForeground: Color,
  /** Error text on a translucent sheet, at 4.5:1 across the same ranges. */
  val glassDestructive: Color,
  val accent: Color,
  val accentForeground: Color,
  val destructive: Color,
  val destructiveForeground: Color,
  val border: Color,
  val input: Color,
  val ring: Color,
  /** Behind a grouped list (Settings, licenses): pale gray in light mode, the page black in dark. */
  val groupedBackground: Color,
  /** The rows of a grouped list, raised from [groupedBackground]. */
  val groupedRow: Color,
  /** Loading skeletons: a step darker than [muted] in light mode so the shapes show on white. */
  val skeleton: Color,
  /** The inset edge drawn over artwork (DESIGN.md `--image-outline`). */
  val imageOutline: Color,
  /** Text and controls drawn over artwork (hero and title headers). */
  val onArtwork: OnArtwork,
  /** The View and Play pills, which invert the theme. */
  val action: Action,
  /**
   * The Android layered material tint (mobile DESIGN.md, "Native
   * navigation"): 80% of the theme surface over the blur. The layered
   * material lets more of the page's color through (`GlassSurface.kt`).
   */
  val materialTint: Color,
  /** The tab bar veil over its blur: near-opaque where there is no blur. */
  val tabBarTint: Color,
  val tabBarSolid: Color,
  val tabBarBorder: Color,
  val tabBarIndicator: Color,
  /** The veil over the tab bar's liquid glass. */
  val tabBarGlassTint: Color,
  /** Unselected tab labels and icons on the liquid glass bar. */
  val tabBarGlassLabel: Color,
) {
  /** Text and controls drawn over artwork. */
  @Immutable
  data class OnArtwork(
    val title: Color,
    val metadata: Color,
    val separator: Color,
    val description: Color,
    val dotActive: Color,
    val dotInactive: Color,
  )

  /**
   * The View and Play pills: a light pill with dark text in dark mode, a
   * dark pill with light text in light mode.
   */
  @Immutable
  data class Action(
    /** The solid fill. */
    val fill: Color,
    /** Label and icon color: the page background. */
    val label: Color,
    /** The quieter episode detail after Play's verb. */
    val detail: Color,
  )

  companion object {
    val light: Palette = Palette(
      isDark = false,
      background = Color(0xFFFFFFFF),
      foreground = Color(0xFF0A0A0A),
      brand = Color(0xFF27272A),
      card = Color(0xFFFFFFFF),
      cardForeground = Color(0xFF0A0A0A),
      popover = Color(0xFFFFFFFF),
      popoverForeground = Color(0xFF0A0A0A),
      primary = Color(0xFF1B9388),
      primaryForeground = Color(0xFFF2FBF9),
      secondary = Color(0xFFF4F4F5),
      secondaryForeground = Color(0xFF18181B),
      muted = Color(0xFFF5F5F5),
      mutedForeground = Color(0xFF636363),
      glassMutedForeground = Color(0xFF4D4D4D),
      // destructive's hue, darkened until it clears 4.5:1 on #CCCCCC and on the vivid colors of the same brightness.
      glassDestructive = Color(0xFFA80010),
      accent = Color(0xFFF5F5F5),
      accentForeground = Color(0xFF171717),
      destructive = Color(0xFFDF2225),
      destructiveForeground = Color(0xFFFAFAFA),
      border = Color(0xFFE5E5E5),
      input = Color(0xFFE5E5E5),
      ring = Color(0xFF1B9388),
      groupedBackground = Color(0xFFF2F2F2),
      groupedRow = Color(0xFFFFFFFF),
      skeleton = Color(0xFFDEDEDE),
      imageOutline = Color.Black.copy(alpha = 0.1f),
      onArtwork = OnArtwork(
        title = Color(0xFF0A0A0A),
        metadata = Color(0xFF333333),
        separator = Color(0xFF666666),
        description = Color(0xFF202020),
        dotActive = Color(0xFF202020),
        dotInactive = Color.Black.copy(alpha = 0.26f),
      ),
      action = Action(fill = Color(0xFF0A0A0A), label = Color(0xFFFFFFFF), detail = Color(0xFFD4D4D4)),
      materialTint = Color(0xCCFFFFFF),
      // expo-blur's chrome material at intensity 70: the tint is the only veil.
      tabBarTint = Color(0xB3F7F7F7),
      tabBarSolid = Color(0xF0FFFFFF),
      tabBarBorder = Color.Black.copy(alpha = 0.08f),
      tabBarIndicator = Color.Black.copy(alpha = 0.07f),
      // 70% white and #404040 labels keep 4.5:1 for the labels even over a black poster; at 40% with the
      // muted grey it fell to 1.1:1.
      tabBarGlassTint = Color(0xB3FAFAFA),
      tabBarGlassLabel = Color(0xFF404040),
    )

    val dark: Palette = Palette(
      isDark = true,
      background = Color(0xFF0A0A0A),
      foreground = Color(0xFFFAFAFA),
      brand = Color(0xFFFFFFFF),
      card = Color(0xFF171717),
      cardForeground = Color(0xFFFAFAFA),
      popover = Color(0xFF171717),
      popoverForeground = Color(0xFFFAFAFA),
      primary = Color(0xFF1DB6A5),
      primaryForeground = Color(0xFF0B2F2E),
      secondary = Color(0xFF27272A),
      secondaryForeground = Color(0xFFFAFAFA),
      muted = Color(0xFF262626),
      mutedForeground = Color(0xFFA1A1A1),
      // lighter than muted text: bright artwork under the blur lifts the glass to #454545, and vivid artwork a little past it.
      glassMutedForeground = Color(0xFFC2C2C2),
      // destructive's hue, lightened until it clears 4.5:1 on #454545 and on the vivid colors of the same brightness.
      glassDestructive = Color(0xFFFFA9A6),
      accent = Color(0xFF262626),
      accentForeground = Color(0xFFFAFAFA),
      destructive = Color(0xFFFF6467),
      destructiveForeground = Color(0xFFFB2C36),
      border = Color(0xFF232323),
      input = Color(0xFF2F2F2F),
      ring = Color(0xFF1DB6A5),
      groupedBackground = Color(0xFF0A0A0A),
      groupedRow = Color(0xFF1A1A1A),
      skeleton = Color(0xFF242424),
      imageOutline = Color.White.copy(alpha = 0.1f),
      onArtwork = OnArtwork(
        title = Color(0xFFFAFAFA),
        metadata = Color.White.copy(alpha = 0.85f),
        separator = Color.White.copy(alpha = 0.65f),
        description = Color.White.copy(alpha = 0.88f),
        dotActive = Color(0xFFFFFFFF),
        dotInactive = Color.White.copy(alpha = 0.44f),
      ),
      action = Action(fill = Color(0xFFFFFFFF), label = Color(0xFF0A0A0A), detail = Color(0xFF555555)),
      materialTint = Color(0xCC171717),
      // expo-blur's ultra-thin dark material at intensity 70.
      tabBarTint = Color(0x8C1C1C1C),
      tabBarSolid = Color(0xF0171717),
      tabBarBorder = Color.White.copy(alpha = 0.12f),
      tabBarIndicator = Color.White.copy(alpha = 0.14f),
      tabBarGlassTint = Color(0x66121212),
      tabBarGlassLabel = Color(0xFFA1A1A1),
    )
  }
}

/** Colors that do not change with the appearance. */
object FixedPalette {
  /** Continue Watching cards are always dark artwork cards. */
  object Resume {
    val surface: Color = Color(0xFF171717)
    val text: Color = Color(0xFFDEDEDE)
    val track: Color = Color.White.copy(alpha = 0.25f)
    val fill: Color = Color(0xFFDEDEDE)
    val outline: Color = Color.White.copy(alpha = 0.12f)

    /** The bar on a light picture, such as a white channel tile. */
    val trackOnLight: Color = Color.Black.copy(alpha = 0.14f)
    val fillOnLight: Color = Color.Black.copy(alpha = 0.62f)
  }

  /** The dark artwork scrim color, rgb(6, 10, 12). */
  val scrim: Color = Color(0xFF060A0C)

  /**
   * The static translucent tint behind controls on detail and stream pages
   * (mobile `BackControl`): #28282899 over #28282844, so the control reads
   * over artwork without blurring the scroll surface on every frame.
   */
  val detailControlTint: Color = Color(0xB4282828)

  /** The collapsed header fill behind a detail control in dark mode. */
  val detailControlCollapsedDark: Color = Color(0xFF303030)
}
