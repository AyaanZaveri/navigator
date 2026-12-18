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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.CatalogKind
import app.navigator.core.HapticFeedback
import app.navigator.core.LibraryGridItem
import app.navigator.core.LibraryLayout
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.cardButton
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * One grid cell, ported from `LibraryCell.swift`. Light on purpose: a
 * press scale, an image and two lines of text, with no menus or sheets, so
 * ten thousand of them scroll at full frame rate. A cell with no item yet
 * draws the loading skeleton at the same size, so nothing moves when its
 * page lands.
 *
 * - Posters show two title lines and the year; landscape shows one title
 *   line and the year; list shows a small poster, the title and the year
 *   with the runtime or age rating.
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
  modifier: Modifier = Modifier,
) {
  Box(modifier.fillMaxWidth().height(layout.cellHeight)) {
    if (item == null) {
      LibrarySkeletonCell(layout)
    } else {
      LibraryItemCell(item, layout, imageURL, onOpen)
    }
  }
}

@Composable
private fun LibraryItemCell(item: LibraryGridItem, layout: LibraryGridLayout, imageURL: String?, onOpen: (LibraryGridItem) -> Unit) {
  val palette = NavigatorTheme.palette
  val spoken = spokenLabel(item)
  val body = Modifier
    .fillMaxWidth()
    .fillMaxHeight()
    .cardButton(onClick = { onOpen(item) }, haptic = HapticFeedback.none)
    .clearAndSetSemantics { contentDescription = spoken }
    .testTag("library-item-${item.id}")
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
    LibraryLayout.list -> Row(body.padding(vertical = Spacing.s), horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.Top) {
      LibraryArt(item, layout, imageURL)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        Text(item.name, style = TypeRole.cardTitle.style, color = palette.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (layout.showsDetail) LibraryDetailLine(item.listDetail)
      }
    }
  }
}

/**
 * The line under a title: the year (a list row adds the runtime or age
 * rating). Medium 13sp text with tabular digits. Library cells show no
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
        verticalAlignment = Alignment.Top,
      ) {
        Box(art)
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
          SkeletonBar(160.dp, 12.dp, layout.titleLine)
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
  val show = when {
    item.isBoxSet -> collection
    item.kind == CatalogKind.series -> stringResource(R.string.media_card_tv_series)
    else -> null
  }
  return remember(item, watched, started, show) {
    buildList {
      add(item.name)
      item.year?.let { add(it.toString()) }
      show?.let { add(it) }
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
