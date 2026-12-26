package app.navigator.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.navigator.R

/**
 * Sunghyun Sans, the Navigator typeface. The four faces ship in `res/font`
 * and match the four `font-nav` families in `mobile/tailwind.config.js`.
 */
enum class NavigatorFace(val weight: FontWeight) {
  /** `font-nav` */
  regular(FontWeight.Normal),

  /** `font-nav-medium` */
  medium(FontWeight.Medium),

  /** `font-nav-semibold` */
  semibold(FontWeight.SemiBold),

  /** `font-nav-bold` */
  bold(FontWeight.Bold),
  ;

  companion object {
    /** All four faces share the same vertical metrics: 1.2 times the size. */
    const val naturalLineHeight: Float = 1.2f

    /** The height of a capital in all four faces, for artwork that lines up with text. */
    const val capHeight: Float = 0.707f
  }
}

/** The Sunghyun Sans family with its four weights. */
val SunghyunSans: FontFamily = FontFamily(
  Font(R.font.sunghyun_sans_regular, FontWeight.Normal),
  Font(R.font.sunghyun_sans_medium, FontWeight.Medium),
  Font(R.font.sunghyun_sans_semibold, FontWeight.SemiBold),
  Font(R.font.sunghyun_sans_bold, FontWeight.Bold),
)

/**
 * A named text style from the mobile app, ported from `Typography.swift`.
 * Each role keeps the mobile face, size, line height and letter spacing.
 * Sizes are in sp, so every role scales with the system font size, as the
 * Swift roles scale with Dynamic Type.
 *
 *     Text(item.name, style = TypeRole.cardTitle.style)
 *
 * The line height works like CSS and React Native: half the extra leading
 * sits above the first line and half below the last, so a one-line label is
 * as tall as on mobile.
 */
@Immutable
data class TypeRole(
  val face: NavigatorFace,
  /** The size in sp at the default font scale. */
  val size: Float,
  /** The line box height in sp. Null keeps the face's natural height (1.2 times the size). */
  val lineHeight: Float? = null,
  /** Letter spacing as a fraction of the size. Tailwind `tracking-tight` is -0.025. */
  val tracking: Float = 0f,
) {
  /** The Compose text style for this role. */
  val style: TextStyle by lazy {
    TextStyle(
      fontFamily = SunghyunSans,
      fontWeight = face.weight,
      fontSize = size.sp,
      lineHeight = (lineHeight ?: (size * NavigatorFace.naturalLineHeight)).sp,
      letterSpacing = tracking.em,
      // css half-leading: the extra line height splits evenly above and below.
      lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
      ),
    )
  }

  /** The same role in another face, such as a bold separator in a medium line. */
  fun face(face: NavigatorFace): TypeRole = copy(face = face)

  /** The same role at another size. The line height keeps its ratio. */
  fun size(newSize: Float): TypeRole = copy(size = newSize, lineHeight = lineHeight?.let { it * newSize / size })

  companion object {
    /** Screen titles: Settings, Search. `text-3xl font-nav-semibold tracking-tight`. */
    val largeTitle = TypeRole(NavigatorFace.semibold, 30f, 36f, -0.025f)

    /** Page headings such as "Sign in to Jellyfin". `text-[28px] leading-[34px] font-nav-semibold`. */
    val pageHeading = TypeRole(NavigatorFace.semibold, 28f, 34f)

    /** The sign-in drawer and dialog heading. `text-[22px] leading-7 font-nav-semibold`. */
    val sheetHeading = TypeRole(NavigatorFace.semibold, 22f, 28f)

    /** A Quick Connect code: large, widely spaced digits. Use tabular figures (`fontFeatureSettings = "tnum"`). */
    val code = TypeRole(NavigatorFace.semibold, 44f, 52f, 0.12f)

    /** Section headings on roomy windows (720dp and wider). `text-2xl font-nav-semibold tracking-tight`. */
    val title = TypeRole(NavigatorFace.semibold, 24f, 32f, -0.025f)

    /** Section headings on compact windows. `text-xl font-nav-semibold tracking-tight`. */
    val sectionTitle = TypeRole(NavigatorFace.semibold, 20f, 28f, -0.025f)

    /** Group headings inside a screen, such as Appearance in Settings. `text-lg font-nav-medium`. */
    val headline = TypeRole(NavigatorFace.medium, 18f, 28f)

    /** Running text, the mobile `Text` default. `text-base font-nav`. */
    val body = TypeRole(NavigatorFace.regular, 16f, 24f)

    /** Emphasized running text and list labels. `text-base font-nav-medium`. */
    val bodyMedium = TypeRole(NavigatorFace.medium, 16f, 24f)

    /** The hero overview on wide windows. `text-[16px] leading-[22px]`. */
    val heroDescription = TypeRole(NavigatorFace.regular, 16f, 22f)

    /** Title page overviews. `text-[15px] leading-[23px]`. */
    val synopsis = TypeRole(NavigatorFace.regular, 15f, 23f)

    /** Inline errors and notices. `text-[15px] leading-5`. */
    val notice = TypeRole(NavigatorFace.regular, 15f, 20f)

    /** View and Play pills. `text-[17px] font-nav-semibold`. */
    val action = TypeRole(NavigatorFace.semibold, 17f)

    /** The quieter detail after the verb in a Play pill, such as "S1 E3". `text-[17px] font-nav-medium`. */
    val actionDetail = TypeRole(NavigatorFace.medium, 17f)

    /** Ordinary buttons. `text-sm font-nav-medium`. */
    val control = TypeRole(NavigatorFace.medium, 14f, 20f)

    /** Poster card titles. `text-sm font-nav-medium`. */
    val cardTitle = TypeRole(NavigatorFace.medium, 14f, 20f)

    /** Poster card year and type. `text-xs`. Use with `mutedForeground`. */
    val cardSubtitle = TypeRole(NavigatorFace.regular, 12f, 16f)

    /** Hero facts on compact windows. 14/20 `font-nav-medium`. */
    val metadata = TypeRole(NavigatorFace.medium, 14f, 20f)

    /** Hero facts on wide windows. 15/20 `font-nav-medium`. */
    val metadataWide = TypeRole(NavigatorFace.medium, 15f, 20f)

    /** Continue Watching captions and other small facts. 13/18 `font-nav`. */
    val footnote = TypeRole(NavigatorFace.regular, 13f, 18f)

    /** Facts in one line: the episode facts, and a library cell's year and progress. Medium at 13sp. */
    val fact = TypeRole(NavigatorFace.medium, 13f, 18f)

    /** Muted helper text. `variant="muted"`: `text-sm`. */
    val caption = TypeRole(NavigatorFace.regular, 14f, 20f)

    /** The "EPISODE 3" eyebrow on episode cards. 12/15 `font-nav-medium`, 0.4 letter spacing. */
    val episodeEyebrow = TypeRole(NavigatorFace.medium, 12f, 15f, 0.4f / 12f)

    /** Episode card titles and Library list row titles. 16/20 `font-nav-medium`. */
    val episodeTitle = TypeRole(NavigatorFace.medium, 16f, 20f)

    /** Episode card synopses. 14/18 `font-nav`. */
    val episodeSynopsis = TypeRole(NavigatorFace.regular, 14f, 18f)

    /** Season menu labels and title page rail headings. `text-xl font-nav-semibold`. */
    val railTitle = TypeRole(NavigatorFace.semibold, 20f, 28f)

    /** Cast names. 15/19 `font-nav-semibold`. */
    val castName = TypeRole(NavigatorFace.semibold, 15f, 19f)

    /** Cast roles. 14/19 `font-nav`, muted. */
    val castRole = TypeRole(NavigatorFace.regular, 14f, 19f)

    /** Stream card headings ("2160p"). `text-[15px] font-nav-semibold`. */
    val streamHeading = TypeRole(NavigatorFace.semibold, 15f, 20f)

    /** The episode title beside the tablet stream list. 36/42 `font-nav-semibold tracking-tight`. */
    val streamEpisodeTitle = TypeRole(NavigatorFace.semibold, 36f, 42f, -0.025f)

    /** Chips and badges. `text-xs font-nav-medium`. */
    val chip = TypeRole(NavigatorFace.medium, 12f, 16f)

    /** Hero wordmark fallback when a title has no logo. `text-3xl font-nav-bold tracking-tight`. */
    val wordmarkFallback = TypeRole(NavigatorFace.bold, 30f, 36f, -0.025f)

    /** Title page wordmark fallback. `text-[32px] font-nav-semibold tracking-tight leading-[37px]`. */
    val detailWordmarkFallback = TypeRole(NavigatorFace.semibold, 32f, 37f, -0.025f)

    /** Continue Watching wordmark fallback. 20/24 `font-nav-semibold`. */
    val resumeWordmarkFallback = TypeRole(NavigatorFace.semibold, 20f, 24f)

    /** Grouped list rows: a 17sp body, as the system list rows the Swift app uses. */
    val row = TypeRole(NavigatorFace.regular, 17f)

    /** A second line or trailing value in a grouped list row. */
    val rowDetail = TypeRole(NavigatorFace.regular, 15f)

    /** Grouped list section headers and footers: 13sp. */
    val listNote = TypeRole(NavigatorFace.regular, 13f)

    /** Inline navigation bar titles: 17sp semibold. */
    val navigationTitle = TypeRole(NavigatorFace.semibold, 17f)

    /**
     * Floating tab bar labels. Android draws them in Sunghyun Sans Medium
     * at 12/16 (mobile `floating-tab-bar.tsx`); the Swift role is the
     * 10-point iOS tab label.
     */
    val tabLabel = TypeRole(NavigatorFace.medium, 12f, 16f)
  }
}

/**
 * The type roles mapped onto Material 3 slots, so M3 components (dialogs,
 * menus, snackbars) draw in Sunghyun Sans at Navigator sizes.
 */
internal val NavigatorMaterialTypography: Typography = Typography(
  displayLarge = TypeRole.code.style,
  displayMedium = TypeRole.streamEpisodeTitle.style,
  displaySmall = TypeRole.detailWordmarkFallback.style,
  headlineLarge = TypeRole.largeTitle.style,
  headlineMedium = TypeRole.pageHeading.style,
  headlineSmall = TypeRole.sheetHeading.style,
  titleLarge = TypeRole.sectionTitle.style,
  titleMedium = TypeRole.headline.style,
  titleSmall = TypeRole.bodyMedium.style,
  bodyLarge = TypeRole.body.style,
  bodyMedium = TypeRole.caption.style,
  bodySmall = TypeRole.cardSubtitle.style,
  labelLarge = TypeRole.control.style,
  labelMedium = TypeRole.chip.style,
  labelSmall = TypeRole.chip.style,
)

/**
 * The soft black shadow behind text that sits on artwork or video, in SwiftUI's numbers: [radius] is the sigma of its
 * blur. Android takes a radius in px, about 1.7 times the sigma, so a number copied from iOS drew the shadow half as
 * soft and the text looked outlined.
 */
@Composable
@ReadOnlyComposable
fun textShadow(alpha: Float, radius: Dp, offsetY: Dp = 0.dp): Shadow = with(LocalDensity.current) {
  // skia draws 0.57735 of the radius and half a px more.
  Shadow(Color.Black.copy(alpha = alpha), Offset(0f, offsetY.toPx()), blurRadius = ((radius.toPx() - 0.5f) / 0.57735f).coerceAtLeast(0f))
}
