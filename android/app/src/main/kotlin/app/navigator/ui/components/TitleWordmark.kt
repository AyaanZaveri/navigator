package app.navigator.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.core.ArtworkRetry
import app.navigator.core.Point
import app.navigator.core.Size
import app.navigator.core.Wordmark
import app.navigator.core.WordmarkAnalysis
import app.navigator.core.WordmarkBounds
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A title's logo, fitted to a reserved slot by its visible ink rather than
 * its transparent canvas (`mobile/components/media/title-wordmark.tsx`),
 * ported from `TitleWordmark.swift`.
 *
 * - The slot keeps its size while the logo loads, so nothing below it moves.
 * - A logo that was not in memory when the view appeared fades in over
 *   300ms, even on a disk hit. Reduce motion skips the fade.
 * - In light mode, over the white wash, a pale colorless logo (white, gray,
 *   cream) draws inverted in near-black ink. A colored logo gives way to the
 *   title's plain (all white or all black) TMDB logo when [plainTitle] is set
 *   and one exists ([PlainLogos]), so every logo reads as the same ink. With
 *   no plain logo, the colored one draws as it is.
 * - In dark mode, or on an always-dark card, a near-black colorless logo
 *   draws inverted in white, so it does not vanish into the dark. See
 *   `Wordmark.treatment` and `Wordmark.wantsPlainVariant`.
 * - The title text shows only when there is no logo or every load failed.
 *   With [waitsForLogo], a missing URL or a logo that does not load shows
 *   nothing until the caller knows no other logo is coming. Text first and
 *   then a logo reads as a sudden jump, so the text never comes before one.
 * - [urgent] is for an open page's logo, which loads ahead of other artwork.
 * - TalkBack reads it as one heading with the title's name.
 *
 * [alignment] places the visible ink in the slot: `Alignment.BottomStart` on
 * wide layouts, `Alignment.BottomCenter` when centered. [canvasWidth] is the
 * widest the whole image may draw, usually the copy column, so thin edge
 * details past the slot stay on screen. [opticalSize] gives the ink size in
 * dp for a logo's aspect and bounds; null fits every logo to the whole slot.
 */
@Composable
fun TitleWordmark(
  url: String?,
  title: String,
  slot: DpSize,
  modifier: Modifier = Modifier,
  plainTitle: PlainLogoTitle? = null,
  waitsForPlainTitle: Boolean = false,
  waitsForLogo: Boolean = false,
  urgent: Boolean = false,
  alignment: Alignment = Alignment.BottomCenter,
  canvasWidth: Dp? = null,
  fallbackRole: TypeRole = TypeRole.wordmarkFallback,
  fallbackColor: Color = NavigatorTheme.palette.onArtwork.title,
  opticalSize: ((Double?, WordmarkBounds?) -> Size)? = null,
) {
  val light = !NavigatorTheme.palette.isDark
  val reduceMotion = NavigatorTheme.reduceMotion
  val pipeline = ImagePipeline.shared
  val plainLogos = PlainLogos.shared
  val tmdbToken = if (LocalInspectionMode.current) {
    null
  } else {
    LocalAppContainer.current.metadataSettings.preferences.collectAsStateWithLifecycle().value.tmdbToken
  }

  // state lives for this view, as swift @State: a new url keeps the current
  // mark until its replacement is ready.
  val seed = remember {
    val seeded = url?.let { cachedLogo(pipeline, it) }
    val seededPlain = plainTitle?.let { plainLogos?.cached(it) }?.let { cachedLogo(pipeline, it) }
    val lookupPossible = waitsForPlainTitle || (plainTitle != null && plainLogos?.isKnown(plainTitle) == false)
    val seededShows = seeded?.let { !lookupPossible || !wantsPlain(it) } ?: false
    WordmarkSeed(
      loaded = seeded,
      plain = seededPlain,
      failed = url == null && !waitsForLogo && !lookupPossible && seededPlain == null,
      visible = seededShows || seededPlain != null || (url == null && !waitsForLogo && !lookupPossible),
    )
  }
  var loaded by remember { mutableStateOf(seed.loaded) }
  var plain by remember { mutableStateOf(seed.plain) }
  var failed by remember { mutableStateOf(seed.failed) }
  // the logo that did not load.
  var missingURL by remember { mutableStateOf<String?>(null) }
  var visible by remember { mutableStateOf(seed.visible) }
  val alpha = remember { Animatable(if (seed.visible) 1f else 0f) }
  val scope = rememberCoroutineScope()

  /** Shows the slot. A logo that was already in memory appears at once. */
  fun reveal(animated: Boolean = true) {
    if (visible) return
    visible = true
    scope.launch { if (reduceMotion || !animated) alpha.snapTo(1f) else alpha.animateTo(1f, Motion.reveal()) }
  }

  LaunchedEffect(url, light, plainTitle?.key, waitsForPlainTitle) {
    // in light mode, the plain logo is looked up at the same time as the
    // primary one, so waiting for it costs little.
    val lookup: Deferred<String?>? =
      if (light && plain == null && plainTitle != null && tmdbToken != null && plainLogos != null && pipeline != null &&
        (loaded?.let(::wantsPlain) ?: true)
      ) {
        plainLogos.scope.async {
          val found = plainLogos.url(plainTitle, tmdbToken) ?: return@async null
          // measuring keeps no picture, so load it for the slot too.
          if (Wordmark.isPlain(pipeline.wordmark(found, urgent)) && pipeline.image(found, urgent) != null) found else null
        }
      } else {
        null
      }
    if (url == null) {
      if (lookup != null) {
        withTimeoutOrNull(plainWait) { lookup.await() }?.let { plain = cachedLogo(pipeline, it) }
      }
      if (!isActive) return@LaunchedEffect
      failed = plain == null
      if (plain != null || !waitsForLogo) reveal()
      return@LaunchedEffect
    }
    if (pipeline == null) {
      failed = true
      reveal(animated = false)
      return@LaunchedEffect
    }
    val inMemory = pipeline.isCached(url)
    var attempt = 0
    while (isActive) {
      val result = pipeline.load(url, urgent)
      val image = result?.image
      if (image != null) {
        val analysis = pipeline.wordmark(url, urgent)
        val primary = LoadedLogo(url, image, analysis)
        // only a colored logo waits for its plain version, and it never
        // shows before it: the slot stays empty until the answer.
        if (lookup != null && plain == null && wantsPlain(primary)) {
          withTimeoutOrNull(plainWait) { lookup.await() }?.let { plain = cachedLogo(pipeline, it) }
        }
        loaded = primary
        failed = false
        // the identity is still loading: stay hidden, and look up the plain logo when it arrives.
        if (light && plain == null && plainTitle == null && waitsForPlainTitle && wantsPlain(primary)) return@LaunchedEffect
        // a disk hit shows at once, as artwork does; only a network load fades in.
        reveal(animated = !inMemory && !result.fromCache)
        return@LaunchedEffect
      }
      if (loaded != null || plain != null) return@LaunchedEffect
      failed = true
      // the text shows from here, unless another source may still have a logo.
      missingURL = url
      val wait = ArtworkRetry.delay(attempt, url) ?: return@LaunchedEffect
      attempt += 1
      delay(wait)
    }
  }
  val noLogo = !waitsForLogo && (url == null || missingURL == url)
  LaunchedEffect(noLogo) {
    // no source has a logo that loads: show the title text.
    if (noLogo) reveal()
  }

  val shown = if (light && plain != null) plain else loaded
  val unit = alignment.unitPoint()
  Box(
    modifier
      .size(slot.width.coerceAtLeast(0.dp), slot.height.coerceAtLeast(0.dp))
      .graphicsLayer { this.alpha = alpha.value }
      .clearAndSetSemantics {
        contentDescription = title
        heading()
      },
  ) {
    // a plain logo that arrives late crossfades in.
    AnimatedContent(
      targetState = shown,
      contentKey = { it?.url },
      transitionSpec = {
        // only the fade animates. the default size transform animated the
        // content from the old slot to a smaller analyzed one, and the box
        // centered the oversized content, so the logo slid in from the left.
        if (reduceMotion) {
          (EnterTransition.None togetherWith ExitTransition.None) using null
        } else {
          (fadeIn(Motion.reveal()) togetherWith fadeOut(Motion.reveal())) using null
        }
      },
      label = "wordmark",
    ) { logo ->
      when {
        logo != null -> LogoImage(logo, slot, unit, canvasWidth, opticalSize, light)
        failed -> Fallback(title, slot, unit, fallbackRole, fallbackColor)
        else -> Box(Modifier.size(slot.width.coerceAtLeast(0.dp), slot.height.coerceAtLeast(0.dp)))
      }
    }
  }
}

private class WordmarkSeed(val loaded: LoadedLogo?, val plain: LoadedLogo?, val failed: Boolean, val visible: Boolean)

private class LoadedLogo(val url: String, val image: ImageBitmap, val analysis: WordmarkAnalysis?)

/** The longest a logo stays hidden while its plain version is looked up. Past it, the colored logo shows. */
private val plainWait = 4.seconds

private fun cachedLogo(pipeline: ImagePipeline?, url: String): LoadedLogo? =
  pipeline?.cached(url)?.let { LoadedLogo(url, it, pipeline.cachedWordmark(url)) }

/** True for a colored logo the light-mode wash would wash out. */
private fun wantsPlain(primary: LoadedLogo): Boolean = Wordmark.wantsPlainVariant(primary.analysis)

/** 0...1 fractions for an alignment, as SwiftUI's `UnitPoint`. Start and end follow the layout direction. */
private fun Alignment.unitPoint(): Point {
  val bias = this as? BiasAlignment ?: return Point(0.5, 1.0)
  return Point((bias.horizontalBias + 1.0) / 2, (bias.verticalBias + 1.0) / 2)
}

@Composable
private fun LogoImage(
  logo: LoadedLogo,
  slot: DpSize,
  unit: Point,
  canvasWidth: Dp?,
  opticalSize: ((Double?, WordmarkBounds?) -> Size)?,
  light: Boolean,
) {
  val image = logo.image
  val aspect = logo.analysis?.aspect ?: if (image.height > 0) image.width.toDouble() / image.height else 1.0
  val bounds = logo.analysis?.bounds ?: WordmarkBounds.full
  val slotWidth = slot.width.value.toDouble()
  val slotHeight = slot.height.value.toDouble()
  // an optical size sits inside the slot at the same alignment.
  val box = opticalSize?.let { optical ->
    val wanted = optical(aspect, bounds)
    Size(minOf(slotWidth, wanted.width), minOf(slotHeight, wanted.height))
  } ?: Size(slotWidth, slotHeight)
  val insetX = (slotWidth - box.width) * unit.x
  val insetY = (slotHeight - box.height) * unit.y
  val fitted = Wordmark.fit(
    slot = box,
    aspect = aspect,
    bounds = bounds,
    alignment = unit,
    canvasWidth = canvasWidth?.value?.toDouble(),
    extent = logo.analysis?.extent ?: WordmarkBounds.full,
  )
  val treatment = Wordmark.treatment(logo.analysis, light = light)
  Box(Modifier.size(slot.width.coerceAtLeast(0.dp), slot.height.coerceAtLeast(0.dp))) {
    Image(
      bitmap = image,
      contentDescription = null,
      contentScale = ContentScale.FillBounds,
      filterQuality = FilterQuality.High,
      colorFilter = if (treatment == Wordmark.Treatment.ink) inkFilter else null,
      // the fitted canvas includes transparent padding, so it can be larger than
      // the slot; unbounded keeps size from clamping it, which would squash the logo.
      // offset mirrors in right-to-left layouts, so start-aligned logos stay on the start edge.
      modifier = Modifier
        .wrapContentSize(Alignment.TopStart, unbounded = true)
        .offset((fitted.minX + insetX).dp, (fitted.minY + insetY).dp)
        .size(fitted.size.width.dp, fitted.size.height.dp),
    )
  }
}

/**
 * Gray first so a cream tint does not invert to blue, then invert the
 * lightness: white ink becomes black and keeps its alpha.
 */
private val inkFilter: ColorFilter = ColorFilter.colorMatrix(
  ColorMatrix(
    floatArrayOf(
      -0.2126f, -0.7152f, -0.0722f, 0f, 255f,
      -0.2126f, -0.7152f, -0.0722f, 0f, 255f,
      -0.2126f, -0.7152f, -0.0722f, 0f, 255f,
      0f, 0f, 0f, 1f, 0f,
    ),
  ),
)

@Composable
private fun Fallback(title: String, slot: DpSize, unit: Point, role: TypeRole, color: Color) {
  val horizontal = when {
    unit.x < 0.25 -> -1f
    unit.x > 0.75 -> 1f
    else -> 0f
  }
  val vertical = when {
    unit.y > 0.75 -> 1f
    unit.y < 0.25 -> -1f
    else -> 0f
  }
  Box(
    Modifier.size(slot.width.coerceAtLeast(0.dp), slot.height.coerceAtLeast(0.dp)),
    contentAlignment = BiasAlignment(horizontal, vertical),
  ) {
    BasicText(
      text = title,
      style = role.style.copy(
        color = color,
        textAlign = when (horizontal) {
          -1f -> TextAlign.Start
          1f -> TextAlign.End
          else -> TextAlign.Center
        },
      ),
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      // long names shrink to 60% before they truncate, as minimumScaleFactor(0.6).
      autoSize = TextAutoSize.StepBased(minFontSize = (role.size * 0.6f).sp, maxFontSize = role.size.sp),
    )
  }
}

@Preview
@Composable
private fun TitleWordmarkPreview() {
  NavigatorTheme(darkTheme = true) {
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
      verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
      // no url, so each shows the fallback title in its slot.
      TitleWordmark(url = null, title = "The Grand Budapest Hotel", slot = DpSize(320.dp, 104.dp))
      TitleWordmark(
        url = null,
        title = "Severance",
        slot = DpSize(200.dp, 52.dp),
        alignment = Alignment.Center,
        fallbackRole = TypeRole.resumeWordmarkFallback,
        fallbackColor = Color.White,
      )
    }
  }
}
