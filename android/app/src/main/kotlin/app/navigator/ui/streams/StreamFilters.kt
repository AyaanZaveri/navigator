package app.navigator.ui.streams

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.core.StreamFilterGroup
import app.navigator.core.StreamLayout
import app.navigator.core.StreamSelection
import app.navigator.ui.components.FlowLayout
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.cardButton
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * The filter rules the page applies, kept free of compose so jvm tests
 * cover them. `StreamSelection.filtered` and `filterGroups` in `:core` do
 * the matching; these are the selection changes `StreamScreen.swift` makes.
 */
object StreamFilterRules {
  /** A chip toggles its option on or off. */
  fun toggled(selected: Set<String>, id: String): Set<String> = if (id in selected) selected - id else selected + id

  /** After Refresh, keeps only the options the fresh versions still offer. */
  fun kept(selected: Set<String>, fresh: StreamSelection): Set<String> {
    val available = fresh.filterGroups.flatMapTo(HashSet()) { group -> group.options.map { it.id } }
    return selected intersect available
  }

  /** The versions the page lists for [selected], in the server's order. */
  fun results(selection: StreamSelection, selected: Set<String>): List<app.navigator.core.JellyfinMediaSource> =
    selection.filtered(options = selected)
}

// parity: streams.filters
/**
 * The quality filter pane (`stream-results-screen.tsx`), ported from
 * `StreamFilterPane`: one group per kind of fact the versions carry, then
 * "Show N streams" and Clear. [minHeight] holds the actions at the foot of
 * the pane when the groups are short.
 */
@Composable
internal fun StreamFilterPane(
  groups: List<StreamFilterGroup>,
  selected: Set<String>,
  onSelectedChange: (Set<String>) -> Unit,
  resultCount: Int,
  contentWidth: Dp,
  showsHeading: Boolean,
  onApply: () -> Unit,
  modifier: Modifier = Modifier,
  minHeight: Dp = 0.dp,
) {
  val palette = NavigatorTheme.palette
  Column(
    modifier
      .fillMaxWidth()
      .heightIn(min = minHeight)
      .testTag("stream-filter-pane"),
    verticalArrangement = Arrangement.SpaceBetween,
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xl)) {
      if (showsHeading) {
        Text(
          stringResource(R.string.streams_filters),
          modifier = Modifier.semantics { heading() },
          style = TypeRole.railTitle.style,
          color = palette.foreground,
        )
      }
      if (groups.isEmpty()) {
        Text(stringResource(R.string.streams_no_filters), style = TypeRole.caption.style, color = palette.mutedForeground)
      }
      groups.forEach { group ->
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
          Text(
            group.label,
            modifier = Modifier.semantics { heading() },
            style = TypeRole.bodyMedium.face(NavigatorFace.semibold).style,
            color = palette.foreground,
          )
          FlowLayout(spacing = Spacing.s) {
            group.options.forEach { option ->
              StreamFilterChip(
                option = option,
                selected = option.id in selected,
                onToggle = { onSelectedChange(StreamFilterRules.toggled(selected, option.id)) },
              )
            }
          }
        }
      }
    }
    StreamFilterActions(
      count = resultCount,
      active = selected.isNotEmpty(),
      contentWidth = contentWidth,
      onApply = onApply,
      onClear = { onSelectedChange(emptySet()) },
      modifier = Modifier.padding(top = Spacing.xl + Spacing.xs),
    )
  }
}

/**
 * A quality toggle (`stream-filter-chip.tsx`): a 48dp capsule whose check
 * slot opens to 22dp as it turns on, so the row reflows like the web
 * filter. Selected chips invert to the action fill.
 *
 * Each part keeps the mobile timing: the slot opens over 240ms on the
 * filter ease-out curve, the check fades and moves 4dp over 180ms and the
 * fill cross-fades in 250ms. Reduce motion snaps all three. Chips keep
 * their own selection feedback and the card press scale, with no ripple.
 */
@Composable
internal fun StreamFilterChip(option: StreamFilterGroup.Option, selected: Boolean, onToggle: () -> Unit) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  val fill by animateColorAsState(
    if (selected) palette.action.fill else palette.muted,
    if (reduceMotion) snap() else tween(250, easing = Motion.standardCurve),
    label = "chip fill",
  )
  val ink by animateColorAsState(
    if (selected) palette.action.label else palette.foreground,
    if (reduceMotion) snap() else tween(250, easing = Motion.standardCurve),
    label = "chip ink",
  )
  val slot by animateDpAsState(if (selected) 22.dp else 0.dp, if (reduceMotion) snap() else Motion.easeOut(240), label = "chip slot")
  val check by animateFloatAsState(if (selected) 1f else 0f, if (reduceMotion) snap() else Motion.easeOut(180), label = "chip check")
  val shift = with(LocalDensity.current) { 4.dp.toPx() }
  val logo = hasStreamFormatLogo(option.id)
  Row(
    Modifier
      .defaultMinSize(minWidth = ControlMetrics.minHeight, minHeight = ControlMetrics.minHeight)
      .cardButton(onClick = onToggle, haptic = HapticFeedback.selection)
      .background(fill, CircleShape)
      .padding(horizontal = Spacing.l, vertical = Spacing.s)
      // the label text names the chip, or the spoken label when a logo replaces it; the state says whether it is on.
      .semantics {
        if (logo) contentDescription = option.label
        this.selected = selected
      }
      .testTag("stream-filter-${option.id}"),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.Center,
  ) {
    Box(
      Modifier
        .width(slot)
        .clipToBounds(),
      contentAlignment = Alignment.CenterStart,
    ) {
      LucideIcon(
        Lucide.check,
        size = 16.dp,
        strokeWidth = 2.5f,
        tint = ink,
        modifier = Modifier.graphicsLayer {
          alpha = check
          translationX = if (reduceMotion) 0f else -shift * (1f - check)
        },
      )
    }
    // formats with bundled artwork show the logo, as swift does.
    if (logo) {
      StreamFormatLogo(option.id, color = ink, lightInk = palette.isDark != selected)
    } else {
      Text(option.label, style = TypeRole.control.face(NavigatorFace.semibold).style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/**
 * "Show N streams" with Clear beside it, or under it at narrow widths and
 * large text. Clear opens out of a clipped slot only while a filter is on:
 * the slot grows to its 88dp width over 240ms on the filter ease-out curve,
 * so Show streams reflows each frame, and Clear fades in over 180ms and out
 * over 120ms. A collapsed Clear leaves touch and TalkBack.
 */
@Composable
internal fun StreamFilterActions(
  count: Int,
  active: Boolean,
  contentWidth: Dp,
  onApply: () -> Unit,
  onClear: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val fontScale = LocalDensity.current.fontScale.toDouble()
  val layout = StreamLayout.filterActions(contentWidth = contentWidth.value.toDouble(), fontScale = fontScale)
  val reduceMotion = NavigatorTheme.reduceMotion
  val show: @Composable (Modifier) -> Unit = { showModifier ->
    PillButton(onClick = onApply, kind = PillKind.action, haptic = HapticFeedback.selection, modifier = showModifier.testTag("stream-show-results")) {
      Text(pluralStringResource(R.plurals.streams_show_results, count, count), maxLines = 1)
    }
  }
  val clearLabel = stringResource(R.string.streams_clear_filters)
  val clear: @Composable (Modifier) -> Unit = { clearModifier ->
    PillButton(
      onClick = onClear,
      kind = PillKind.secondary,
      haptic = HapticFeedback.selection,
      modifier = clearModifier
        .semantics { contentDescription = clearLabel }
        .testTag("stream-clear-filters"),
    ) {
      Text(stringResource(R.string.streams_clear), style = TypeRole.notice.face(NavigatorFace.semibold).style, maxLines = 1)
    }
  }
  val slotSpec = if (reduceMotion) snap<androidx.compose.ui.unit.IntSize>() else Motion.easeOut(240)
  val fadeInSpec = if (reduceMotion) snap<Float>() else Motion.easeOut(180)
  val fadeOutSpec = if (reduceMotion) snap<Float>() else Motion.easeOut(120)
  if (layout.inline) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      show(Modifier.weight(1f))
      AnimatedVisibility(
        visible = active,
        enter = expandHorizontally(slotSpec, expandFrom = Alignment.Start) + fadeIn(fadeInSpec),
        exit = shrinkHorizontally(slotSpec, shrinkTowards = Alignment.Start) + fadeOut(fadeOutSpec),
      ) {
        clear(Modifier.padding(start = Spacing.s).width(layout.clearWidth.dp))
      }
    }
  } else {
    Column(modifier.fillMaxWidth()) {
      show(Modifier.fillMaxWidth())
      AnimatedVisibility(
        visible = active,
        enter = expandVertically(slotSpec, expandFrom = Alignment.Top) + fadeIn(fadeInSpec),
        exit = shrinkVertically(slotSpec, shrinkTowards = Alignment.Top) + fadeOut(fadeOutSpec),
      ) {
        clear(Modifier.padding(top = Spacing.s).fillMaxWidth())
      }
    }
  }
}

// MARK: previews

private val previewGroups = listOf(
  StreamFilterGroup("Resolution", listOf(StreamFilterGroup.Option("2160p", "2160p"), StreamFilterGroup.Option("1080p", "1080p"))),
  StreamFilterGroup(
    "Dynamic range",
    listOf(StreamFilterGroup.Option("dolby-vision", "Dolby Vision"), StreamFilterGroup.Option("hdr10", "HDR10"), StreamFilterGroup.Option("sdr", "SDR")),
  ),
  StreamFilterGroup("Audio", listOf(StreamFilterGroup.Option("atmos", "Dolby Atmos"), StreamFilterGroup.Option("ddp", "DD+"))),
)

@Preview
@Composable
private fun StreamFilterPanePreview() {
  NavigatorTheme(darkTheme = true) {
    Box(
      Modifier
        .background(NavigatorTheme.palette.background)
        .width(380.dp)
        .padding(Spacing.l),
    ) {
      StreamFilterPane(
        groups = previewGroups,
        selected = setOf("2160p", "dolby-vision"),
        onSelectedChange = {},
        resultCount = 3,
        contentWidth = 348.dp,
        showsHeading = true,
        onApply = {},
      )
    }
  }
}

@Preview
@Composable
private fun StreamFilterPaneEmptyPreview() {
  NavigatorTheme(darkTheme = false) {
    Box(
      Modifier
        .background(NavigatorTheme.palette.background)
        .width(320.dp)
        .padding(Spacing.l),
    ) {
      StreamFilterPane(
        groups = emptyList(),
        selected = emptySet(),
        onSelectedChange = {},
        resultCount = 1,
        contentWidth = 288.dp,
        showsHeading = false,
        onApply = {},
      )
    }
  }
}
