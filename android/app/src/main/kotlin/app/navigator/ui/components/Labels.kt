package app.navigator.ui.components

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.navigator.R
import app.navigator.core.Lucide
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import androidx.compose.ui.unit.DpSize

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
    shadow = if (shadow) Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 6f) else null,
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
 * 12sp medium text, on the secondary fill. Genre chips look the same; the
 * Swift app's glass variant has no Android counterpart on detail pages.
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
