package app.navigator.ui.live

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.LiveChannelGroup
import app.navigator.core.LiveGroupIcon
import app.navigator.core.LiveTVModel
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.FloatingSheet
import app.navigator.ui.components.FloatingSheetDefaults
import app.navigator.ui.components.LocalSheetDismiss
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.NavigatorFieldStyle
import app.navigator.ui.components.NavigatorTextField
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.cardButton
import app.navigator.ui.library.LibraryMessage
import app.navigator.ui.player.components.playerFlagDrawable
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/** The list keeps this height while a search shortens it, so the sheet does not jump at each letter. */
private val ListHeight = 480.dp

/**
 * Every group in one list with a search field, for a provider with many.
 * Edit turns each row into a switch that hides its group.
 */
@Composable
fun LiveGroupSheet(live: LiveTVModel, onDismiss: () -> Unit) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val groups by live.groups.collectAsStateWithLifecycle()
  val hidden by live.hiddenGroups.collectAsStateWithLifecycle()
  val selected by live.selected.collectAsStateWithLifecycle()
  val query = rememberTextFieldState()
  // with every group hidden there is none to choose, so open on the switches that bring them back.
  var editing by remember { mutableStateOf(live.providerGroups.let { all -> all.isNotEmpty() && all.all { it is LiveChannelGroup.Named && it.name in hidden } }) }
  val term = query.text.trim().toString()
  val providers = remember(live, groups) { live.providerGroups }
  val all = remember(live, groups, hidden, editing) { if (editing) live.providerGroups else live.choices }
  val found = remember(all, term) { if (term.isEmpty()) all else all.filter { it.label.containsLoosely(term) } }
  val list = rememberLazyListState()
  // read from the observed set: a question to the model does not redraw the row when its answer changes.
  val isGroupHidden = { group: LiveChannelGroup -> group is LiveChannelGroup.Named && group.name in hidden }

  // each change is saved at once, so closing the sheet any way keeps it.
  DisposableEffect(live) { onDispose { live.applyHidden() } }
  LaunchedEffect(Unit) {
    val index = all.indexOf(selected)
    if (index > 3) list.scrollToItem(index - 3)
  }

  fun edit(on: Boolean) {
    haptics.play(HapticFeedback.selection)
    query.clearText()
    editing = on
    // the note that explains the eyes is at the top.
    if (on) list.requestScrollToItem(0)
    if (!on) live.applyHidden()
  }

  val title = stringResource(if (editing) R.string.live_groups_edit_label else R.string.live_groups)
  FloatingSheet(onDismissRequest = onDismiss, paneTitle = title, modifier = Modifier.testTag("live-groups-sheet")) {
    val dismiss = LocalSheetDismiss.current ?: onDismiss
    Row(
      Modifier.fillMaxWidth().padding(horizontal = Spacing.xl, vertical = Spacing.s).heightIn(min = ControlMetrics.minHeight),
      horizontalArrangement = Arrangement.spacedBy(Spacing.s),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(title, Modifier.weight(1f).semantics { heading() }, style = TypeRole.sheetHeading.style, color = palette.foreground)
      if (providers.isNotEmpty()) {
        val label = stringResource(if (editing) R.string.live_groups_done else R.string.live_groups_edit_label)
        PillButton(
          onClick = { edit(!editing) },
          // each change is already saved, so done only leaves the mode. the white pill is for an answer.
          kind = PillKind.secondary,
          compact = true,
          modifier = Modifier.semantics { contentDescription = label }.testTag(if (editing) "live-groups-done" else "live-groups-edit"),
        ) {
          Text(stringResource(if (editing) R.string.live_groups_done else R.string.live_groups_edit), Modifier.clearAndSetSemantics { }, maxLines = 1)
        }
      }
    }
    val clearLabel = stringResource(R.string.live_groups_search_clear)
    NavigatorTextField(
      state = query,
      modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xl).padding(top = Spacing.xs, bottom = Spacing.s).testTag("live-groups-search"),
      placeholder = stringResource(R.string.live_groups_search),
      style = NavigatorFieldStyle.capsule,
      fill = palette.muted,
      // 2dp above and below a 48dp clear button keeps the 52dp capsule.
      contentPadding = PaddingValues(start = Spacing.l, end = if (query.text.isEmpty()) Spacing.l else Spacing.xs, top = 2.dp, bottom = 2.dp),
      keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
      leading = { LucideIcon(Lucide.search, size = ControlMetrics.iconSize, tint = palette.foreground) },
      trailing = if (query.text.isEmpty()) {
        null
      } else {
        {
          Box(
            Modifier
              .size(ControlMetrics.minHeight)
              .cardButton(onClick = { query.clearText() }, haptic = HapticFeedback.selection)
              .semantics { contentDescription = clearLabel }
              .testTag("live-groups-search-clear"),
            contentAlignment = Alignment.Center,
          ) {
            LucideIcon(Lucide.x, size = 22.dp, tint = palette.foreground)
          }
        }
      },
    )
    LazyColumn(
      state = list,
      modifier = Modifier.weight(1f, fill = false).height(ListHeight).testTag("live-groups-list"),
      contentPadding = PaddingValues(bottom = FloatingSheetDefaults.ContentBottomPadding),
    ) {
      if (found.isEmpty()) {
        item(key = "empty") {
          LibraryMessage(
            stringResource(R.string.live_groups_empty_title),
            stringResource(R.string.live_groups_empty_hint),
            Modifier.padding(horizontal = Spacing.xl),
            icon = Lucide.search,
            tag = "live-groups-empty",
          ) { }
        }
      } else if (editing) {
        item(key = "hide-all", contentType = "hide-all") {
          val hides = found.any { !isGroupHidden(it) }
          GroupsNote(
            // a provider can send hundreds of groups: hide all, then show the few to keep.
            text = if (term.isEmpty()) stringResource(R.string.live_groups_note) else pluralStringResource(R.plurals.live_groups_found, found.size, found.size),
            action = stringResource(if (hides) R.string.live_groups_hide_all else R.string.live_groups_show_all),
            // the button acts on every row the search found, such as all the 24/7 groups, so its spoken name counts them.
            actionLabel = when {
              term.isEmpty() -> stringResource(if (hides) R.string.live_groups_hide_all_label else R.string.live_groups_show_all_label)
              else -> pluralStringResource(if (hides) R.plurals.live_groups_hide_found else R.plurals.live_groups_show_found, found.size, found.size)
            },
            onClick = {
              haptics.play(if (hides) HapticFeedback.toggleOff else HapticFeedback.toggleOn)
              live.setHidden(hides, found)
            },
          )
        }
      }
      items(found, key = { it.id }, contentType = { "row" }) { group ->
        if (editing) {
          val isHidden = isGroupHidden(group)
          val state = stringResource(if (isHidden) R.string.live_group_hidden else R.string.live_group_shown)
          GroupRow(
            icon = LiveGroupIcon.of(group),
            label = group.label,
            tag = "live-group-hide-${group.id}",
            dimmed = isHidden,
            clickLabel = stringResource(if (isHidden) R.string.live_group_show_hint else R.string.live_group_hide_hint),
            modifier = Modifier.semantics { stateDescription = state },
            onClick = {
              haptics.play(if (isHidden) HapticFeedback.toggleOn else HapticFeedback.toggleOff)
              live.setHidden(!isHidden, listOf(group))
            },
          ) {
            LucideIcon(if (isHidden) Lucide.eyeOff else Lucide.eye, size = 20.dp, tint = if (isHidden) palette.glassMutedForeground else palette.foreground)
          }
        } else {
          val isSelected = group == selected
          GroupRow(
            icon = LiveGroupIcon.of(group),
            label = group.label,
            tag = "live-group-row-${group.id}",
            modifier = Modifier.semantics { this.selected = isSelected },
            onClick = {
              haptics.play(HapticFeedback.selection)
              live.select(group)
              dismiss()
            },
          ) {
            if (isSelected) LucideIcon(Lucide.check, size = 18.dp, strokeWidth = 2.5f, tint = palette.primary)
          }
        }
      }
    }
  }
}

/** What the eyes below do, with a quiet button for all of them at once. */
@Composable
private fun GroupsNote(text: String, action: String, actionLabel: String, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  Row(
    // the button's own padding makes up the rest of the end margin, so its label ends where the eyes do.
    Modifier.fillMaxWidth().padding(start = Spacing.xl, end = Spacing.xl - Spacing.m, bottom = Spacing.xs),
    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, Modifier.weight(1f), style = TypeRole.listNote.style, color = palette.glassMutedForeground)
    Box(
      Modifier
        .clip(CircleShape)
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = ControlMetrics.minHeight)
        .padding(horizontal = Spacing.m)
        .semantics { contentDescription = actionLabel }
        .testTag("live-groups-hide-all"),
      contentAlignment = Alignment.Center,
    ) {
      Text(action, Modifier.clearAndSetSemantics { }, style = TypeRole.control.face(NavigatorFace.semibold).style, color = palette.foreground, maxLines = 1)
    }
  }
}

@Composable
private fun GroupRow(
  icon: LiveGroupIcon,
  label: String,
  tag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  dimmed: Boolean = false,
  clickLabel: String? = null,
  mark: @Composable () -> Unit = {},
) {
  val palette = NavigatorTheme.palette
  Row(
    Modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
      .heightIn(min = ControlMetrics.minHeight)
      .padding(horizontal = Spacing.xl, vertical = Spacing.s)
      .then(modifier)
      .testTag(tag),
    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    // the sheet is glass over bright tiles, where gray is lost.
    LiveGroupMark(icon, palette.foreground, Modifier.alpha(if (dimmed) 0.5f else 1f))
    Text(
      label,
      Modifier.weight(1f),
      style = TypeRole.row.style,
      color = if (dimmed) palette.glassMutedForeground else palette.foreground,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
    mark()
  }
}

/** A country's flag, or a Lucide icon in the same space so the names line up. */
@Composable
internal fun LiveGroupMark(icon: LiveGroupIcon, ink: Color, modifier: Modifier = Modifier, size: TextUnit = 22.sp) {
  // grows with the label beside it.
  val edge: Dp = with(LocalDensity.current) { size.toDp() }
  Box(modifier.size(edge).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
    val flag = (icon as? LiveGroupIcon.Flag)?.let { playerFlagDrawable(it.code) }
    if (flag != null) {
      Image(
        painterResource(flag),
        contentDescription = null,
        // white flags need an edge on a light row.
        modifier = Modifier.fillMaxSize().clip(CircleShape).border(1.dp, NavigatorTheme.palette.border, CircleShape),
      )
    } else {
      LucideIcon((icon as? LiveGroupIcon.Symbol)?.icon ?: Lucide.tv, size = edge * 20 / 22, tint = ink)
    }
  }
}

/** Finds [term] in any case and with or without accents, as `localizedStandardContains`. */
private fun String.containsLoosely(term: String): Boolean = folded().contains(term.folded())

private val marks = Regex("\\p{Mn}+")

private fun String.folded(): String =
  java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFKD).replace(marks, "").lowercase()
