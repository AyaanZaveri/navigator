package app.navigator.ui.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.LibraryFilterOptions
import app.navigator.core.Lucide
import app.navigator.core.LibraryFilters
import app.navigator.core.LibraryWatchFilter
import app.navigator.ui.components.FilterChip
import app.navigator.ui.components.FlowLayout
import app.navigator.ui.components.FloatingDrawer
import app.navigator.ui.components.FloatingSheet
import app.navigator.ui.components.LocalSheetDismiss
import app.navigator.ui.components.LocalSolidControls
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
import java.text.NumberFormat

/**
 * The filters sheet, ported from `LibraryFiltersSheet.swift`: watched
 * state, favorites, genres, decades and age ratings. Each change goes to
 * [onChange] at once and applies to the grid behind the sheet after a
 * short pause in the model, so there is no Apply step.
 */
@Composable
internal fun LibraryFiltersSheet(
  filters: LibraryFilters,
  options: LibraryFilterOptions?,
  optionsFailed: Boolean,
  total: Int?,
  onChange: (LibraryFilters) -> Unit,
  onLoadOptions: () -> Unit,
  onDismiss: () -> Unit,
  asDrawer: Boolean = false,
) {
  val title = stringResource(R.string.library_filters_title)
  LaunchedEffect(Unit) { if (options == null && !optionsFailed) onLoadOptions() }
  // tablets get the drawer on the trailing edge; the choices and the live updates are the same.
  if (asDrawer) {
    FloatingDrawer(onDismissRequest = onDismiss, paneTitle = title) {
      FiltersHeader(title, filters, onChange, onDismiss, inDrawer = true)
      // fills the panel, so the show button stays at the bottom edge.
      FiltersBody(filters, options, optionsFailed, onChange, onLoadOptions, bottomPadding = Spacing.xxl, fill = true)
      // the same 20dp on every side of the button, so it sits evenly in the panel's corner.
      Box(Modifier.fillMaxWidth().padding(Spacing.xl)) {
        ShowButton(total, onDismiss, Modifier.fillMaxWidth())
      }
    }
  } else {
    FloatingSheet(onDismissRequest = onDismiss, paneTitle = title) {
      FiltersHeader(title, filters, onChange, onDismiss)
      // the choices scroll between the header and the show button, which stays pinned in thumb reach,
      // as in the tablet drawer. a corner pill competed with the title and read as broken at "No titles".
      FiltersBody(filters, options, optionsFailed, onChange, onLoadOptions, bottomPadding = Spacing.xxl)
      Box(
        Modifier
          .fillMaxWidth()
          // the same 20dp above, below and beside the button, so it sits evenly in the sheet's rounded foot.
          .padding(Spacing.xl),
      ) {
        ShowButton(total, onDismiss, Modifier.fillMaxWidth())
      }
    }
  }
}

@Composable
private fun FiltersHeader(
  title: String,
  filters: LibraryFilters,
  onChange: (LibraryFilters) -> Unit,
  onDismiss: () -> Unit,
  inDrawer: Boolean = false,
) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  Row(
    // one control's height whether or not clear shows, so the choices never shift as it comes and goes.
    Modifier.fillMaxWidth().padding(horizontal = Spacing.xl, vertical = Spacing.s).heightIn(min = ControlMetrics.minHeight),
    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      title,
      modifier = Modifier.weight(1f).semantics { heading() },
      style = TypeRole.sheetHeading.style,
      color = palette.foreground,
    )
    // clear grows in and out, so the show button beside it never jumps.
    AnimatedVisibility(
      visible = filters.isActive,
      enter = if (reduceMotion) fadeIn(snap()) else fadeIn(Motion.easeOut(200)) + expandHorizontally(Motion.easeOut(200), expandFrom = Alignment.End),
      exit = if (reduceMotion) fadeOut(snap()) else fadeOut(Motion.easeOut(150)) + shrinkHorizontally(Motion.easeOut(150), shrinkTowards = Alignment.End),
    ) {
      PillButton(
        onClick = { onChange(LibraryFilters.none) },
        kind = PillKind.secondary,
        compact = true,
        haptic = HapticFeedback.selection,
        modifier = Modifier.testTag("library-filters-clear"),
      ) {
        Text(stringResource(R.string.library_filters_clear), maxLines = 1)
      }
    }
    if (inDrawer) {
      // the drawer keeps its show button at the bottom, so a plain close stays in reach at the top.
      val closeLabel = stringResource(R.string.sheet_close)
      Box(
        Modifier
          .size(ControlMetrics.minHeight)
          .cardButton(onClick = LocalSheetDismiss.current ?: onDismiss, haptic = HapticFeedback.selection)
          .semantics { contentDescription = closeLabel }
          .testTag("library-filters-close"),
        contentAlignment = Alignment.Center,
      ) {
        LucideIcon(Lucide.x, size = 22.dp, tint = palette.mutedForeground)
      }
    }
  }
}

/**
 * The button says what closing will show, so the filters need no Apply step.
 * While the next count loads it keeps the last one, as iOS does: the count
 * used to drop to "Done" for a moment, and the header shuffled each time.
 */
@Composable
private fun ShowButton(total: Int?, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
  val reduceMotion = NavigatorTheme.reduceMotion
  var held by remember { mutableStateOf<Int?>(null) }
  SideEffect { if (total != null) held = total }
  val shown = total ?: held
  val show = when (shown) {
    null -> stringResource(R.string.library_filters_done)
    0 -> stringResource(R.string.library_filters_show_none)
    else -> pluralStringResource(R.plurals.library_filters_show, shown, NumberFormat.getInstance().format(shown))
  }
  PillButton(
    // slides the sheet away, as a drag or a tap on the backdrop does.
    onClick = LocalSheetDismiss.current ?: onDismiss,
    kind = PillKind.action,
    enabled = shown != 0,
    modifier = modifier
      .testTag("library-filters-done")
      // a polite live region, so the new count is spoken after each change.
      .semantics { if (shown != null) liveRegion = LiveRegionMode.Polite },
  ) {
    // the new count fades in while the pill eases to its width.
    AnimatedContent(
      targetState = show,
      transitionSpec = {
        if (reduceMotion) {
          fadeIn(snap()) togetherWith fadeOut(snap()) using SizeTransform { _, _ -> snap() }
        } else {
          fadeIn(Motion.easeOut(180)) togetherWith fadeOut(Motion.easeOut(120)) using SizeTransform(clip = false) { _, _ -> Motion.easeOut(220) }
        }
      },
      contentAlignment = Alignment.Center,
      label = "show count",
    ) { label ->
      Text(label, maxLines = 1)
    }
  }
}

@Composable
private fun ColumnScope.FiltersBody(
  filters: LibraryFilters,
  options: LibraryFilterOptions?,
  optionsFailed: Boolean,
  onChange: (LibraryFilters) -> Unit,
  onLoadOptions: () -> Unit,
  bottomPadding: Dp,
  fill: Boolean = false,
) {
  val palette = NavigatorTheme.palette
  // solid chips on the glass panel, as the ios filters drawer draws them.
  CompositionLocalProvider(LocalSolidControls provides true) {
    Column(
      Modifier
        .fillMaxWidth()
        // the choices scroll inside the sheet instead of pushing it past the status bar.
        .weight(1f, fill = fill)
        // the choices fade out over the last 24dp above the show button, not a hard cut, as on ios.
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
          drawContent()
          val fade = Spacing.xxl.toPx()
          drawRect(
            Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - fade, endY = size.height),
            blendMode = BlendMode.DstIn,
          )
        }
        .verticalScroll(rememberScrollState())
        .padding(horizontal = Spacing.xl)
        .padding(top = Spacing.s, bottom = bottomPadding),
      verticalArrangement = Arrangement.spacedBy(Spacing.xxl),
    ) {
      Group(stringResource(R.string.library_filters_watched)) {
        LibraryWatchFilter.entries.forEach { watch ->
          ChoiceChip(
            watch.label,
            filters.watch == watch,
            onClick = { onChange(filters.copy(watch = watch)) },
            tag = "library-filter-watch-${watch.rawValue}",
          )
        }
      }
      FavoritesRow(filters.favoritesOnly) { onChange(filters.copy(favoritesOnly = it)) }
      when {
        options != null -> Options(filters, options, onChange)
        optionsFailed -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
          Text(stringResource(R.string.library_filters_failed), style = TypeRole.caption.style, color = palette.glassMutedForeground)
          PillButton(onClick = onLoadOptions, kind = PillKind.secondary, modifier = Modifier.testTag("library-filters-retry")) {
            Text(stringResource(R.string.library_try_again), maxLines = 1)
          }
        }
        else -> Box(Modifier.fillMaxWidth().padding(vertical = Spacing.xxl), contentAlignment = Alignment.Center) {
          val loading = stringResource(R.string.library_filters_loading)
          CircularProgressIndicator(
            Modifier.size(24.dp).semantics { contentDescription = loading },
            color = palette.foreground,
            strokeWidth = 2.dp,
          )
        }
      }
    }
  }
}

@Composable
private fun Options(filters: LibraryFilters, options: LibraryFilterOptions, onChange: (LibraryFilters) -> Unit) {
  if (options.genres.isNotEmpty()) {
    Group(stringResource(R.string.library_filters_genres)) {
      options.genres.forEach { genre ->
        ChoiceChip(genre, genre in filters.genres, onClick = { onChange(filters.toggleGenre(genre)) }, tag = "library-filter-genre-$genre", checks = true)
      }
    }
  }
  if (options.decades.isNotEmpty()) {
    Group(stringResource(R.string.library_filters_decades)) {
      options.decades.forEach { decade ->
        ChoiceChip(
          LibraryFilterOptions.decadeLabel(decade),
          decade in filters.decades,
          onClick = { onChange(filters.toggleDecade(decade)) },
          checks = true,
          tag = "library-filter-decade-$decade",
        )
      }
    }
  }
  if (options.officialRatings.isNotEmpty()) {
    Group(stringResource(R.string.library_filters_ratings)) {
      options.officialRatings.forEach { rating ->
        ChoiceChip(rating, rating in filters.officialRatings, onClick = { onChange(filters.toggleOfficialRating(rating)) }, tag = "library-filter-rating-$rating", checks = true)
      }
    }
  }
}

/** A filter chip, the shared [FilterChip] with a text label. The watched row has no check slot. */
@Composable
private fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit, tag: String, checks: Boolean = false) {
  FilterChip(selected = selected, onToggle = onClick, checks = checks, modifier = Modifier.testTag(tag)) { ink ->
    Text(label, style = TypeRole.control.face(NavigatorFace.semibold).style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

@Composable
private fun Group(title: String, chips: @Composable () -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
    Text(
      title,
      modifier = Modifier.semantics { heading() },
      style = TypeRole.bodyMedium.face(NavigatorFace.semibold).style,
      color = NavigatorTheme.palette.foreground,
    )
    // each chip's fill covers its whole 48dp target, so the lines need the same gap as the chips.
    FlowLayout(spacing = Spacing.s, lineSpacing = Spacing.s) { chips() }
  }
}

@Composable
private fun FavoritesRow(on: Boolean, onChange: (Boolean) -> Unit) {
  val palette = NavigatorTheme.palette
  val haptic = if (on) HapticFeedback.toggleOff else HapticFeedback.toggleOn
  val haptics = app.navigator.platform.LocalHaptics.current
  Row(
    Modifier
      .fillMaxWidth()
      .heightIn(min = ControlMetrics.minHeight)
      // no ripple: the row is not a card here, so a pressed fill flashed a grey band across the
      // sheet. the switch's own slide and the haptic answer the tap.
      .clickable(interactionSource = null, indication = null, role = Role.Switch) {
        haptics.play(haptic)
        onChange(!on)
      }
      .testTag("library-filter-favorites"),
    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      stringResource(R.string.library_filters_favorites),
      Modifier.weight(1f),
      style = TypeRole.bodyMedium.face(NavigatorFace.semibold).style,
      color = palette.foreground,
    )
    Switch(
      checked = on,
      // the row handles the click, so the switch and row never toggle twice.
      onCheckedChange = null,
      colors = SwitchDefaults.colors(uncheckedBorderColor = Color.Transparent),
      modifier = Modifier.semantics { toggleableState = ToggleableState(on) },
    )
  }
}
