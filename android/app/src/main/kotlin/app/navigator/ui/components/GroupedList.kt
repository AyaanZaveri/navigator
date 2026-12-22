package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * The grouped list Settings draws, ported from `GroupedList.swift`: raised
 * rows in rounded sections on the grouped background, in a 680dp column on
 * wide windows so labels and values stay close.
 *
 *     GroupedList(contentPadding = PaddingValues(bottom = LocalTabBarClearance.current)) {
 *       groupedSection(key = "general", header = generalTitle, footer = hapticsFooter) {
 *         row(key = "haptics") { Text(hapticsLabel, Modifier.weight(1f)); Switch(...) }
 *         row(key = "licenses", onClick = { router.open(Route.Licenses) }) { Text(licenses); DisclosureChevron() }
 *       }
 *     }
 *
 * It is a `LazyColumn` with stable keys, so long lists stay cheap.
 */
@Composable
fun GroupedList(
  modifier: Modifier = Modifier,
  state: LazyListState = rememberLazyListState(),
  contentPadding: PaddingValues = PaddingValues(0.dp),
  content: LazyListScope.() -> Unit,
) {
  Box(
    modifier
      .fillMaxSize()
      .background(NavigatorTheme.palette.groupedBackground),
    contentAlignment = Alignment.TopCenter,
  ) {
    LazyColumn(
      modifier = Modifier
        .widthIn(max = ReadableListWidth)
        .fillMaxWidth(),
      state = state,
      contentPadding = contentPadding,
      content = content,
    )
  }
}

/** The widest a grouped list grows on tablets. */
private val ReadableListWidth = 680.dp

/** Collects the rows of one [groupedSection]. */
class GroupedSectionScope internal constructor() {
  internal val rows = mutableListOf<GroupedRowSpec>()

  /**
   * Adds a row. With [onClick] the row is a button that highlights while
   * pressed (list choices use no ripple, per mobile DESIGN.md). Lay out its
   * label with `Modifier.weight(1f)` so trailing values never squeeze it.
   * [haptic] plays after [onClick] runs. [itemModifier] goes on the whole
   * list item (card, background and separator), for reordering and placement animation.
   */
  fun row(
    key: String,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    role: Role? = if (onClick != null) Role.Button else null,
    haptic: HapticFeedback = HapticFeedback.none,
    modifier: @Composable () -> Modifier = { Modifier },
    itemModifier: LazyItemScope.() -> Modifier = { Modifier },
    content: @Composable RowScope.() -> Unit,
  ) {
    rows += GroupedRowSpec(key, onClick, onClickLabel, role, haptic, modifier, itemModifier, content)
  }
}

internal class GroupedRowSpec(
  val key: String,
  val onClick: (() -> Unit)?,
  val onClickLabel: String?,
  val role: Role?,
  val haptic: HapticFeedback,
  val modifier: @Composable () -> Modifier,
  val itemModifier: LazyItemScope.() -> Modifier,
  val content: @Composable RowScope.() -> Unit,
)

/**
 * One section of a [GroupedList]: an optional [header], rows in a rounded
 * card with inset separators, and an optional [footer]. Every item gets a
 * key derived from [key], so sections animate and keep state.
 */
fun LazyListScope.groupedSection(
  key: String,
  header: String? = null,
  footer: String? = null,
  footerIsError: Boolean = false,
  rows: GroupedSectionScope.() -> Unit,
) {
  val specs = GroupedSectionScope().apply(rows).rows
  item(key = "$key/header", contentType = "grouped-header") {
    if (header != null) {
      ListHeader(header, Modifier.padding(start = Spacing.xxl, end = Spacing.xxl, top = Spacing.xxl, bottom = Spacing.s))
    } else {
      Box(Modifier.height(Spacing.xxl))
    }
  }
  specs.forEachIndexed { index, spec ->
    item(key = "$key/${spec.key}", contentType = "grouped-row") {
      GroupedRow(spec, first = index == 0, last = index == specs.lastIndex, itemModifier = spec.itemModifier(this))
    }
  }
  if (footer != null) {
    item(key = "$key/footer", contentType = "grouped-footer") {
      ListFooter(footer, isError = footerIsError, modifier = Modifier.padding(horizontal = Spacing.xxl, vertical = Spacing.s))
    }
  }
}

@Composable
private fun GroupedRow(spec: GroupedRowSpec, first: Boolean, last: Boolean, itemModifier: Modifier) {
  val palette = NavigatorTheme.palette
  val shape: Shape = RoundedCornerShape(
    topStart = if (first) Radius.card else 0.dp,
    topEnd = if (first) Radius.card else 0.dp,
    bottomStart = if (last) Radius.card else 0.dp,
    bottomEnd = if (last) Radius.card else 0.dp,
  )
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val haptics = LocalHaptics.current
  Column(
    itemModifier
      .padding(horizontal = Spacing.l)
      .clip(shape)
      .background(if (pressed) palette.muted else palette.groupedRow),
  ) {
    if (!first) {
      // separators are inset from the leading edge, as iOS draws them.
      Box(
        Modifier
          .padding(start = Spacing.l)
          .fillMaxWidth()
          .height(HairlineWidth)
          .background(palette.border),
      )
    }
    Row(
      spec.modifier()
        .fillMaxWidth()
        .defaultMinSize(minHeight = ControlMetrics.minHeight)
        .then(
          if (spec.onClick != null) {
            Modifier
              .focusRing(interaction)
              .clickable(interaction, indication = null, onClickLabel = spec.onClickLabel, role = spec.role) {
                spec.onClick?.invoke()
                // after the click, so turning the Haptic feedback switch on confirms itself.
                haptics.play(spec.haptic)
              }
          } else {
            Modifier
          },
        )
        .padding(horizontal = Spacing.l, vertical = Spacing.m),
      horizontalArrangement = Arrangement.spacedBy(Spacing.m),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      CompositionLocalProvider(LocalContentColor provides palette.foreground) {
        ProvideTextStyle(TypeRole.row.style) { spec.content(this) }
      }
    }
  }
}

/** A section header in sentence case: muted 13sp medium text, marked as a heading. */
@Composable
fun ListHeader(title: String, modifier: Modifier = Modifier) {
  Text(
    title,
    modifier = modifier.semantics { heading() },
    style = TypeRole.listNote.face(NavigatorFace.medium).style,
    color = noteColor(isError = false),
  )
}

/** A section footer: muted 13sp text that explains the rows above. */
@Composable
fun ListFooter(text: String, modifier: Modifier = Modifier, isError: Boolean = false) {
  Text(
    text,
    modifier = modifier,
    style = TypeRole.listNote.style,
    color = noteColor(isError),
  )
}

/** The color of text between the groups, which sits on the page, or straight on the glass in a sheet. */
@Composable
private fun noteColor(isError: Boolean): Color {
  val palette = NavigatorTheme.palette
  // artwork shows through a sheet, so the page's muted gray and red can dip below 4.5:1 there.
  val onGlass = LocalSheetDismiss.current != null
  return when {
    isError -> if (onGlass) palette.glassDestructive else palette.destructive
    else -> if (onGlass) palette.glassMutedForeground else palette.mutedForeground
  }
}

/** A row with a label and a second muted line, such as a name and its version. Truncates both. */
@Composable
fun SubtitleRow(title: String, subtitle: String, modifier: Modifier = Modifier) {
  Column(modifier.padding(vertical = Spacing.xxs), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(title, color = NavigatorTheme.palette.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(
      subtitle,
      style = TypeRole.rowDetail.style,
      color = NavigatorTheme.palette.mutedForeground,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/** The trailing chevron of a row that opens another page. Decorative. */
@Composable
fun DisclosureChevron() {
  LucideIcon(Lucide.chevronRight, size = 18.dp, tint = NavigatorTheme.palette.mutedForeground)
}

@Preview
@Composable
private fun GroupedListPreview() {
  NavigatorTheme(darkTheme = false) {
    GroupedList {
      groupedSection(key = "general", header = "General", footer = "Plays a light tap when you press a button.") {
        row(key = "haptics") { Text("Haptic feedback", Modifier.weight(1f)) }
        row(key = "licenses", onClick = {}) {
          Text("Licenses", Modifier.weight(1f))
          DisclosureChevron()
        }
      }
      groupedSection(key = "about") {
        row(key = "version") { SubtitleRow("Navigator", "0.1.0", Modifier.weight(1f)) }
      }
    }
  }
}
