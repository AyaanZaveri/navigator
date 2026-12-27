package app.navigator.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.CatalogKind
import app.navigator.core.HapticFeedback
import app.navigator.core.LibraryGridItem
import app.navigator.core.LibraryLayout
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.TitleCardMenuHost
import app.navigator.ui.components.TitleCardTarget
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.rememberTitleCardMenu
import app.navigator.ui.components.titleCardMenu
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import java.text.NumberFormat

/**
 * One grid cell, ported from `LibraryCell.swift`. Light on purpose: a
 * press scale, an image and two lines of text, with no sheets of its own,
 * so ten thousand of them scroll at full frame rate. A cell with no item yet
 * draws the loading skeleton at the same size, so nothing moves when its
 * page lands.
 *
 * - Press and hold is the same as on every title card ([titleCardMenu]):
 *   Go to and Play, or Go to collection for a box set.
 * - Posters and landscape show one title line and the year. A list row
 *   shows a small poster, then the title (up to two lines) and the year
 *   with the runtime or age rating, or a collection's title count,
 *   centered beside it.
 * - Nothing sits on the art, and the caption shows no watch status: see [LibraryDetailLine].
 * - [imageURL] is the server URL, or a `fake://` URL in the debug sample
 *   library, which draws a flat color.
 */
@Composable
internal fun LibraryCell(
  item: LibraryGridItem?,
  layout: LibraryGridLayout,
  imageURL: String?,
  onOpen: (LibraryGridItem) -> Unit,
  menuTarget: (LibraryGridItem) -> TitleCardTarget?,
  modifier: Modifier = Modifier,
  onPress: (LibraryGridItem) -> Unit = {},
) {
  Box(modifier.fillMaxWidth().height(layout.cellHeight)) {
    if (item == null) {
      LibrarySkeletonCell(layout)
    } else {
      LibraryItemCell(item, layout, imageURL, onOpen, onPress, remember(item, menuTarget) { menuTarget(item) })
    }
  }
}

@Composable
private fun LibraryItemCell(
  item: LibraryGridItem,
  layout: LibraryGridLayout,
  imageURL: String?,
  onOpen: (LibraryGridItem) -> Unit,
  onPress: (LibraryGridItem) -> Unit,
  target: TitleCardTarget?,
) {
  val palette = NavigatorTheme.palette
  val spoken = spokenLabel(item)
  val playLabel = stringResource(R.string.media_card_play)
  val menu = rememberTitleCardMenu(target ?: TitleCardTarget.collection)
  val press = if (target == null) {
    Modifier.cardButton(onClick = { onOpen(item) }, haptic = HapticFeedback.none)
  } else {
    // posters lift as Home's do; wide cells and list rows shrink less, as Continue Watching does.
    Modifier.titleCardMenu(
      menu,
      target,
      onClick = { onOpen(item) },
      label = item.name,
      onPressBegan = { onPress(item) },
      holdScale = if (layout.kind == LibraryLayout.posters) CardMenuDefaults.posterHoldScale else CardMenuDefaults.wideHoldScale,
      // a caption under the art needs the poster's deeper bottom edge on the plate; a list row has even padding.
      bottomPadding = if (layout.kind == LibraryLayout.list) CardMenuDefaults.platePadding else CardMenuDefaults.posterBottomPadding,
    )
  }
  val body = Modifier
    .fillMaxWidth()
    .fillMaxHeight()
    // a list row lifts without its own air above and below, so the plate's padding is its only margin.
    .then(if (layout.kind == LibraryLayout.list) Modifier.padding(vertical = Spacing.s) else Modifier)
    .then(press)
    .clearAndSetSemantics {
      contentDescription = spoken
      if (target?.item != null) customActions = listOf(CustomAccessibilityAction(playLabel) { menu.play(); true })
    }
    .testTag("library-item-${item.id}")
  if (target != null) TitleCardMenuHost(menu)
  when (layout.kind) {
    LibraryLayout.posters, LibraryLayout.landscape -> Column(body) {
      LibraryArt(item, layout, imageURL)
      // top-aligned: the cell keeps its fixed height, so spare room falls under the year and never between it and the title.
      Column(Modifier.padding(top = LibraryGridLayout.captionGap), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        // one line with a tail ellipsis keeps every row the same height. TalkBack reads the full name.
        Text(item.name, style = TypeRole.cardTitle.style, color = palette.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (layout.showsDetail) LibraryDetailLine(item.year?.toString().orEmpty())
      }
    }
    // the text sits centered on the poster, as in Music and Files lists, so a short title never floats at the top.
    LibraryLayout.list -> Row(body, horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
      LibraryArt(item, layout, imageURL)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        // the episode row's title role: a list row is art and text side by side, as an episode row is.
        Text(item.name, style = TypeRole.episodeTitle.style, color = palette.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val detail = listDetail(item)
        if (layout.showsDetail && detail.isNotEmpty()) LibraryDetailLine(detail)
      }
    }
  }
}

/** A list row's second line: "24 titles" for a collection, else the year with the runtime or age rating. */
@Composable
private fun listDetail(item: LibraryGridItem): String {
  val count = item.titleCount
  return if (item.isBoxSet && count != null) {
    pluralStringResource(R.plurals.library_count, count, NumberFormat.getInstance().format(count))
  } else {
    item.listDetail
  }
}

/**
 * The line under a title: the year (a list row adds the runtime or age
 * rating, or says a collection's title count). Medium 13sp text with tabular digits. Library cells show no
 * watch status here: started titles live in Continue Watching and watched
 * state lives on the title page and in the Watched filter. TalkBack still
 * hears it, in [spokenLabel].
 */
@Composable
private fun LibraryDetailLine(detail: String) {
  Text(
    detail,
    style = TypeRole.fact.style.copy(fontFeatureSettings = "tnum"),
    color = NavigatorTheme.palette.mutedForeground,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}

@Composable
private fun LibraryArt(item: LibraryGridItem, layout: LibraryGridLayout, imageURL: String?) {
  val shape = RoundedCornerShape(if (layout.kind == LibraryLayout.list) Radius.medium else Radius.large)
  Box(Modifier.size(layout.artWidth, layout.artHeight).clip(shape)) {
    if (imageURL != null && imageURL.startsWith("fake://")) {
      // the debug sample library has no art: a flat color from the title's id.
      Box(Modifier.fillMaxWidth().fillMaxHeight().background(Color.hsv(fakeHue(item.id), 0.35f, 0.42f)))
    } else {
      ArtworkImage(
        sources = listOfNotNull(imageURL),
        modifier = Modifier.fillMaxWidth().fillMaxHeight(),
        shape = shape,
        identity = item.id,
      )
    }
  }
}

/** The loading cell: the art and bars where the text will be. */
@Composable
private fun LibrarySkeletonCell(layout: LibraryGridLayout) {
  val palette = NavigatorTheme.palette
  val shape = RoundedCornerShape(if (layout.kind == LibraryLayout.list) Radius.medium else Radius.large)
  val art = Modifier.size(layout.artWidth, layout.artHeight).background(palette.skeleton, shape)
  val loading = stringResource(R.string.library_cell_loading)
  Box(Modifier.fillMaxWidth().fillMaxHeight().clearAndSetSemantics { contentDescription = loading }) {
    if (layout.kind == LibraryLayout.list) {
      Row(
        Modifier.fillMaxWidth().fillMaxHeight().padding(vertical = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(art)
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
          SkeletonBar(160.dp, 14.dp, layout.titleLine)
          if (layout.showsDetail) SkeletonBar(72.dp, 10.dp, layout.detailLine)
        }
      }
    } else {
      Column {
        Box(art)
        Column(Modifier.padding(top = LibraryGridLayout.captionGap), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
          SkeletonBar(layout.cellWidth * 0.8f, 12.dp, layout.titleLine)
          if (layout.showsDetail) SkeletonBar(layout.cellWidth * 0.45f, 10.dp, layout.detailLine)
        }
      }
    }
  }
}

@Composable
private fun SkeletonBar(width: Dp, height: Dp, line: Dp) {
  Box(Modifier.height(line), contentAlignment = Alignment.CenterStart) {
    Box(Modifier.width(width).height(height).background(NavigatorTheme.palette.skeleton, RoundedCornerShape(height / 2)))
  }
}

/** "The Matrix, 1999, Watched", or "..., In progress, 34 minutes left". The cell shows no status, so TalkBack carries it. */
@Composable
private fun spokenLabel(item: LibraryGridItem): String {
  val watched = stringResource(R.string.library_cell_watched)
  val started = stringResource(R.string.library_cell_in_progress)
  val collection = stringResource(R.string.library_cell_collection)
  val count = item.titleCount?.takeIf { item.isBoxSet }?.let {
    pluralStringResource(R.plurals.library_count, it, NumberFormat.getInstance().format(it))
  }
  val show = when {
    item.isBoxSet -> collection
    item.kind == CatalogKind.series -> stringResource(R.string.media_card_tv_series)
    else -> null
  }
  return remember(item, watched, started, show, count) {
    buildList {
      add(item.name)
      item.year?.let { add(it.toString()) }
      show?.let { add(it) }
      count?.let { add(it) }
      // a collection has no watched state of its own to say.
      if (!item.isBoxSet && item.isPlayed) {
        add(watched)
      } else if (!item.isBoxSet && item.progress != null) {
        add(started)
        item.timeLeft?.let { add(it.spoken) }
      }
    }.joinToString(", ")
  }
}
