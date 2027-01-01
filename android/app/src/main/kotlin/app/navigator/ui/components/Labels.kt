package app.navigator.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.navigator.R
import app.navigator.core.Lucide
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.textShadow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

// MARK: Metadata line

/** One fact in a metadata line, optionally led by a filled icon (the rating star). */
data class MetadataFact(val text: String, val icon: Lucide? = null)

/**
 * Facts joined by a bold middle dot one size larger than the text, with
 * three-per-em spaces around it (the Home hero and episode facts). Plain
 * facts wrap as one line of text; facts with icons wrap fact by fact, as
 * `mobile/components/ui/metadata-line.tsx` does. TalkBack reads the facts
 * separated by commas, and a star fact as "Rated 8.1".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetadataLine(
  facts: List<MetadataFact>,
  modifier: Modifier = Modifier,
  role: TypeRole = TypeRole.metadata,
  color: Color = NavigatorTheme.palette.onArtwork.metadata,
  separatorColor: Color = NavigatorTheme.palette.onArtwork.separator,
  textAlign: TextAlign = TextAlign.Center,
  /** A soft dark shadow for facts drawn straight on artwork. */
  shadow: Boolean = false,
) {
  if (facts.isEmpty()) return
  val ratedFormat = stringResource(R.string.metadata_rated)
  val spoken = facts.joinToString(", ") { if (it.icon == Lucide.star) ratedFormat.format(it.text) else it.text }
  val style = role.style.copy(
    color = color,
    fontFeatureSettings = "tnum",
    shadow = if (shadow) textShadow(alpha = 0.5f, radius = 3.dp) else null,
  )
  val separator = SpanStyle(
    fontWeight = FontWeight.Bold,
    fontSize = (role.size + 1f).sp,
    color = separatorColor,
  )
  val describe = Modifier.clearAndSetSemantics { contentDescription = spoken }
  if (facts.none { it.icon != null }) {
    Text(
      buildAnnotatedString {
        facts.forEachIndexed { index, fact ->
          if (index > 0) withStyle(separator) { append(SEPARATOR) }
          append(fact.text)
        }
      },
      modifier = modifier.then(describe),
      style = style,
      textAlign = textAlign,
    )
  } else {
    FlowRow(
      modifier = modifier.then(describe),
      horizontalArrangement = when (textAlign) {
        TextAlign.Start, TextAlign.Left -> Arrangement.Start
        TextAlign.End, TextAlign.Right -> Arrangement.End
        else -> Arrangement.Center
      },
      verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
    ) {
      facts.forEachIndexed { index, fact ->
        Row(verticalAlignment = Alignment.CenterVertically) {
          if (index > 0) Text(buildAnnotatedString { withStyle(separator) { append(SEPARATOR) } }, style = style)
          fact.icon?.let {
            LucideIcon(it, size = (role.size - 1f).dp, filled = true, tint = color, modifier = Modifier.padding(end = Spacing.xs))
          }
          Text(fact.text, style = style)
        }
      }
    }
  }
}

/** A bold middle dot with three-per-em spaces. */
private const val SEPARATOR = " · "

// MARK: Badges and chips

/**
 * A small rounded label (`mobile/components/ui/badge.tsx`): fully rounded,
 * 8dp of side padding, 12sp medium text.
 */
@Composable
fun Badge(
  text: String,
  modifier: Modifier = Modifier,
  variant: BadgeVariant = BadgeVariant.primary,
  icon: Lucide? = null,
) {
  val palette = NavigatorTheme.palette
  val foreground = when (variant) {
    BadgeVariant.primary -> palette.primaryForeground
    BadgeVariant.secondary -> palette.secondaryForeground
    BadgeVariant.destructive -> palette.destructive
    BadgeVariant.outline -> palette.foreground
  }
  val background = when (variant) {
    BadgeVariant.primary -> palette.primary
    BadgeVariant.secondary -> palette.secondary
    BadgeVariant.destructive -> palette.destructive.copy(alpha = 0.2f)
    BadgeVariant.outline -> Color.Transparent
  }
  Row(
    modifier
      .background(background, CircleShape)
      .then(if (variant == BadgeVariant.outline) Modifier.border(HairlineWidth, palette.border, CircleShape) else Modifier)
      .padding(horizontal = Spacing.s, vertical = Spacing.xxs),
    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    icon?.let { LucideIcon(it, size = 12.dp, tint = foreground) }
    Text(text, style = TypeRole.chip.style, color = foreground, maxLines = 1, softWrap = false)
  }
}

/** The [Badge] looks. */
enum class BadgeVariant { primary, secondary, destructive, outline }

/**
 * A fact chip on title pages (quality, audio, rating): at least 24dp high,
 * 12sp medium text, on the secondary fill, with the glass rim when the
 * Liquid glass setting is on (the swift app draws these chips on glass).
 */
@Composable
fun DetailChip(
  text: String,
  modifier: Modifier = Modifier,
  icon: Lucide? = null,
  /** Fills the icon, as mobile does for the rating star. */
  filledIcon: Boolean = false,
) {
  val palette = NavigatorTheme.palette
  Row(
    modifier
      .defaultMinSize(minHeight = ControlMetrics.chipHeight)
      .background(palette.secondary, CircleShape)
      .glassRim(CircleShape)
      .padding(horizontal = Spacing.s, vertical = Spacing.xxs),
    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    CompositionLocalProvider(LocalContentColor provides palette.secondaryForeground) {
      // 2.25 grid units match the stem of the medium chip text.
      icon?.let { LucideIcon(it, size = 12.dp, strokeWidth = 2.25f, filled = filledIcon) }
      Text(text, style = TypeRole.chip.style, maxLines = 1, softWrap = false)
    }
  }
}

// MARK: Shimmer

/**
 * Pure sweep geometry and raised-cosine bell math for [ShimmerText],
 * matching `ShimmerText` in `apple/Navigator/DesignSystem/Components/Labels.swift`
 * and the 1.8s linear cycle in `mobile/components/ui/shimmer-text.tsx`.
 */
internal object ShimmerTextMath {
  /** Full cycle length in milliseconds: 1.3s of travel, then 0.5s rest. */
  const val periodMillis: Int = 1_800

  /** Active travel duration in milliseconds within each cycle. */
  const val travelMillis: Int = 1_300

  /** Minimum glint band width in dp (~4 letters). */
  const val minBandDp: Float = 40f

  /** Maximum glint band width in dp. */
  const val maxBandDp: Float = 72f

  /** Band width share of the text width before clamping to [minBandDp]..[maxBandDp]. */
  const val bandWidthFraction: Float = 0.3f

  /** Nine sampled stops form a smooth raised-cosine bell with zero slope at both edges. */
  const val stopCount: Int = 9

  data class BandRange(val startX: Float, val endX: Float)

  /** Travel progress in `0..1` for an elapsed timestamp in milliseconds. */
  fun progress(elapsedMillis: Float): Float {
    val wrapped = ((elapsedMillis % periodMillis) + periodMillis) % periodMillis
    return min(1f, wrapped / travelMillis.toFloat())
  }

  /** Clamped band width in pixels (or dp when [width], [minBand] and [maxBand] share units). */
  fun bandWidth(width: Float, minBand: Float, maxBand: Float): Float =
    (width * bandWidthFraction).coerceIn(minBand, maxBand)

  /** Center x of the glint, sweeping from half a band before the leading edge to half a band past trailing. */
  fun bandCenter(width: Float, band: Float, progress: Float, rtl: Boolean): Float {
    val ltrCenter = -band / 2f + progress * (width + band)
    return if (rtl) width - ltrCenter else ltrCenter
  }

  /** Leading and trailing x coordinates of the glint gradient. */
  fun bandRange(width: Float, band: Float, progress: Float, rtl: Boolean): BandRange {
    val center = bandCenter(width, band, progress, rtl)
    val half = band / 2f
    return BandRange(startX = center - half, endX = center + half)
  }

  /** Normalized location in `0..1` for stop [index] in `0 until stopCount`. */
  fun stopLocation(index: Int): Float = index.toFloat() / (stopCount - 1).toFloat()

  /** Raised-cosine bell weight in `0..1`: zero at 0 and 1, peak 1 at 0.5. */
  fun stopWeight(location: Float): Float = ((1.0 - cos(location * 2.0 * PI)) / 2.0).toFloat()
}

/**
 * Loading text with a soft glint that crosses the glyphs every 1.8 seconds:
 * 1.3 seconds of steady linear travel, then a 0.5 second rest. Ported from
 * `ShimmerText` in `Labels.swift` and `mobile/components/ui/shimmer-text.tsx`.
 *
 * The text draws once into an offscreen glyph mask and is tinted in the
 * draw phase with a raised-cosine bell gradient (so frames never recompose
 * and glyph edges never double). The glint enters and leaves fully outside
 * the text and sweeps right-to-left in RTL layouts. Reduce motion or
 * `active = false` draws the plain base [color] without starting an
 * infinite transition.
 */
@Composable
fun ShimmerText(
  text: String,
  modifier: Modifier = Modifier,
  role: TypeRole = TypeRole.body,
  style: TextStyle = role.style,
  color: Color = NavigatorTheme.palette.mutedForeground,
  highlight: Color = NavigatorTheme.palette.foreground,
  active: Boolean = true,
  maxLines: Int = Int.MAX_VALUE,
  softWrap: Boolean = true,
  overflow: TextOverflow = TextOverflow.Clip,
  textAlign: TextAlign? = null,
  announcePolite: Boolean = true,
) {
  val baseColor = if (color == Color.Unspecified) LocalContentColor.current else color
  val moving = active && !NavigatorTheme.reduceMotion
  val semanticsModifier = if (announcePolite) {
    Modifier.semantics { liveRegion = LiveRegionMode.Polite }
  } else {
    Modifier
  }

  if (!moving) {
    Text(
      text = text,
      modifier = modifier.then(semanticsModifier),
      style = style,
      color = baseColor,
      maxLines = maxLines,
      softWrap = softWrap,
      overflow = overflow,
      textAlign = textAlign,
    )
    return
  }

  val transition = rememberInfiniteTransition(label = "shimmer text")
  // kept as State<Float> so only the draw phase reads it per frame.
  val elapsed = transition.animateFloat(
    initialValue = 0f,
    targetValue = ShimmerTextMath.periodMillis.toFloat(),
    animationSpec = infiniteRepeatable(
      animation = tween(ShimmerTextMath.periodMillis, easing = LinearEasing),
      repeatMode = RepeatMode.Restart,
    ),
    label = "shimmer elapsed",
  )
  val stops = remember(baseColor, highlight) {
    Array(ShimmerTextMath.stopCount) { index ->
      val location = ShimmerTextMath.stopLocation(index)
      location to lerp(baseColor, highlight, ShimmerTextMath.stopWeight(location))
    }
  }

  Text(
    text = text,
    modifier = modifier
      .then(semanticsModifier)
      .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
      .drawWithContent {
        drawContent()
        val width = size.width
        if (width <= 0f) return@drawWithContent
        val progress = ShimmerTextMath.progress(elapsed.value)
        if (progress <= 0f || progress >= 1f) {
          drawRect(color = baseColor, blendMode = BlendMode.SrcIn)
          return@drawWithContent
        }
        val band = ShimmerTextMath.bandWidth(
          width = width,
          minBand = ShimmerTextMath.minBandDp.dp.toPx(),
          maxBand = ShimmerTextMath.maxBandDp.dp.toPx(),
        )
        val range = ShimmerTextMath.bandRange(
          width = width,
          band = band,
          progress = progress,
          rtl = layoutDirection == LayoutDirection.Rtl,
        )
        drawRect(
          brush = Brush.horizontalGradient(
            colorStops = stops,
            startX = range.startX,
            endX = range.endX,
            tileMode = TileMode.Clamp,
          ),
          blendMode = BlendMode.SrcIn,
        )
      },
    style = style,
    // opaque glyph alpha mask so BlendMode.SrcIn preserves exact alpha of translucent base/highlight colors.
    color = Color.White,
    maxLines = maxLines,
    softWrap = softWrap,
    overflow = overflow,
    textAlign = textAlign,
  )
}

// MARK: Section header

/**
 * A rail heading: 20sp semibold on compact windows, 24 on roomy ones, tight
 * tracking, marked as a heading for TalkBack.
 */
@Composable
fun SectionHeader(title: String, metrics: LayoutMetrics, modifier: Modifier = Modifier) {
  Text(
    title,
    modifier = modifier.semantics { heading() },
    style = metrics.sectionTitleRole.style,
    color = NavigatorTheme.palette.foreground,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}

/**
 * A text action at the trailing end of a section header, in muted text so it
 * stays quieter than the header. It dims while pressed, as text actions do.
 * [label] is what TalkBack reads.
 */
@Composable
fun HeaderAction(onClick: () -> Unit, label: String, modifier: Modifier = Modifier, content: @Composable RowScope.(ink: Color) -> Unit) {
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  Row(
    modifier
      .heightIn(min = ControlMetrics.minHeight)
      .focusRing(interaction, RoundedCornerShape(Radius.medium))
      .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
      .clearAndSetSemantics { contentDescription = label }
      .alpha(if (pressed) Motion.pressedOpacity else 1f),
    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    verticalAlignment = Alignment.CenterVertically,
  ) { content(NavigatorTheme.palette.mutedForeground) }
}

@Preview
@Composable
private fun LabelsPreview() {
  NavigatorTheme(darkTheme = true) {
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
      verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
      SectionHeader("Continue watching", LayoutMetrics(DpSize(390.dp, 844.dp)))
      ShimmerText("Finding streams…", role = TypeRole.bodyMedium)
      MetadataLine(listOf(MetadataFact("Series"), MetadataFact("Drama"), MetadataFact("TV-MA")))
      MetadataLine(listOf(MetadataFact("8.1", Lucide.star), MetadataFact("2024"), MetadataFact("2h 10m")))
      Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Badge("New")
        Badge("4K", variant = BadgeVariant.outline)
        DetailChip("HDR10")
        DetailChip("8.1", icon = Lucide.star, filledIcon = true)
      }
    }
  }
}
