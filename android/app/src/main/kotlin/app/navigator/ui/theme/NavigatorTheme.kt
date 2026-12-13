package app.navigator.ui.theme

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import app.navigator.core.AppearancePreference
import app.navigator.ui.components.rememberElasticOverscrollFactory

/**
 * The design system entry point. Wrap content in [NavigatorTheme] (the app
 * root already does) and read tokens through this object:
 *
 *     val palette = NavigatorTheme.palette
 *     Text(title, style = TypeRole.largeTitle.style, color = palette.foreground)
 *
 * Spacing, radii and control sizes are plain objects ([Spacing], [Radius],
 * [ControlMetrics]); window-based sizes come from [rememberLayoutMetrics];
 * curves and springs from [Motion].
 */
object NavigatorTheme {
  /** The palette for the current appearance, with the Swift token names. */
  val palette: Palette
    @Composable @ReadOnlyComposable
    get() = LocalPalette.current

  /** True in dark appearance. */
  val isDark: Boolean
    @Composable @ReadOnlyComposable
    get() = LocalPalette.current.isDark

  /**
   * True when the person turned animations off. Drop movement (scale,
   * slide, parallax) and keep fades, as the Swift views do for Reduce
   * Motion.
   */
  val reduceMotion: Boolean
    @Composable @ReadOnlyComposable
    get() = LocalReduceMotion.current
}

/** The current [Palette]. Prefer `NavigatorTheme.palette`. */
val LocalPalette = staticCompositionLocalOf { Palette.dark }

/** Prefer `NavigatorTheme.reduceMotion`. Tests and previews may provide it. */
val LocalReduceMotion = staticCompositionLocalOf { false }

/** True when [appearance] resolves to dark, given the system appearance. */
fun AppearancePreference.isDark(systemDark: Boolean): Boolean =
  when (this) {
    AppearancePreference.system -> systemDark
    AppearancePreference.light -> false
    AppearancePreference.dark -> true
  }

/**
 * Applies the Navigator palette, Sunghyun Sans and the matching Material 3
 * theme. [appearance] is the person's System, Light or Dark choice.
 */
@Composable
fun NavigatorTheme(
  appearance: AppearancePreference = AppearancePreference.system,
  content: @Composable () -> Unit,
) {
  NavigatorTheme(darkTheme = appearance.isDark(isSystemInDarkTheme()), content = content)
}

/** Applies the theme in a fixed appearance, for previews and forced-dark surfaces. */
@Composable
fun NavigatorTheme(
  darkTheme: Boolean,
  content: @Composable () -> Unit,
) {
  val palette = if (darkTheme) Palette.dark else Palette.light
  CompositionLocalProvider(
    LocalPalette provides palette,
    LocalReduceMotion provides rememberReduceMotion(),
  ) {
    MaterialTheme(
      colorScheme = palette.toColorScheme(),
      typography = NavigatorMaterialTypography,
    ) {
      CompositionLocalProvider(
        LocalContentColor provides palette.foreground,
        LocalOverscrollFactory provides rememberElasticOverscrollFactory(),
      ) {
        ProvideTextStyle(TypeRole.body.style, content)
      }
    }
  }
}

/**
 * The palette mapped onto Material 3 roles, so M3 components (switches,
 * dialogs, menus, progress) look right under the custom theme. Teal stays
 * on `primary` only; containers and surfaces stay neutral, and the tonal
 * surface tint is off so elevated surfaces do not turn teal.
 */
internal fun Palette.toColorScheme(): ColorScheme {
  val base = if (isDark) darkColorScheme() else lightColorScheme()
  return base.copy(
    primary = primary,
    onPrimary = primaryForeground,
    primaryContainer = secondary,
    onPrimaryContainer = secondaryForeground,
    inversePrimary = primary,
    secondary = secondary,
    onSecondary = secondaryForeground,
    secondaryContainer = secondary,
    onSecondaryContainer = secondaryForeground,
    tertiary = primary,
    onTertiary = primaryForeground,
    tertiaryContainer = muted,
    onTertiaryContainer = foreground,
    background = background,
    onBackground = foreground,
    surface = background,
    onSurface = foreground,
    surfaceVariant = muted,
    onSurfaceVariant = mutedForeground,
    surfaceTint = Color.Transparent,
    inverseSurface = foreground,
    inverseOnSurface = background,
    error = destructive,
    onError = if (isDark) Color(0xFF0A0A0A) else Color(0xFFFAFAFA),
    errorContainer = destructive.copy(alpha = 0.2f),
    onErrorContainer = destructive,
    outline = input,
    outlineVariant = border,
    scrim = Color.Black,
    surfaceBright = card,
    surfaceDim = background,
    surfaceContainerLowest = background,
    surfaceContainerLow = card,
    surfaceContainer = card,
    surfaceContainerHigh = popover,
    surfaceContainerHighest = secondary,
  )
}
