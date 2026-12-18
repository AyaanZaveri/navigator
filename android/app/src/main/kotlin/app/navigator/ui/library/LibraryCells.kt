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
import androidx.compose.foundation.shape.CircleShape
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
import app.navigator.core.TimeLeft
import app.navigator.core.Lucide
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.ProgressCapsule
import app.navigator.ui.components.cardButton
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.ceil
import kotlin.math.roundToInt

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
 * - Status sits in the caption line, not on the art: see [LibraryStatusLine].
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
      Column(Modifier.padding(top = LibraryGridLayout.captionGap), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        val lines = if (layout.kind == LibraryLayout.posters) 2 else 1
        // the lines stay reserved, so a one-line title keeps the row's height.
        Box(Modifier.height(layout.titleLine * lines)) {
          Text(item.name, style = TypeRole.cardTitle.style, color = palette.foreground, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.height(layout.detailLine), contentAlignment = Alignment.CenterStart) {
          LibraryStatusLine(item, detail = item.year?.toString().orEmpty())
        }
      }
    }
    LibraryLayout.list -> Row(body.padding(vertical = Spacing.s), horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
      LibraryArt(item, layout, imageURL)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        Text(item.name, style = TypeRole.cardTitle.style, color = palette.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis)
        LibraryStatusLine(item, detail = item.listDetail)
      }
    }
  }
}

/**
 * The line under a title, as the episode facts line and the Continue
 * Watching row draw status: a started title shows the shared progress
 * capsule and the time left; a watched title shows a check in the title
 * page's watched color, then [detail] (the year); any other shows [detail].
 * Medium 13sp text with tabular digits.
 */
@Composable
private fun LibraryStatusLine(item: LibraryGridItem, detail: String) {
  val palette = NavigatorTheme.palette
  val style = TypeRole.fact.style.copy(fontFeatureSettings = "tnum")
  val progress = item.progress
  Row(verticalAlignment = Alignment.CenterVertically) {
    if (progress != null) {
      ProgressCapsule(
        progress.toFloat(),
        fill = palette.mutedForeground,
        track = palette.mutedForeground.copy(alpha = 0.3f),
        modifier = Modifier.padding(end = 6.dp),
      )
      Text(timeLeft(item)?.label ?: detail, style = style, color = palette.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else {
      if (item.isPlayed) {
        // the check stands for "watched" and the title page's watched button is this teal.
        LucideIcon(Lucide.check, size = 13.dp, strokeWidth = 2.5f, tint = palette.primary, modifier = Modifier.padding(end = Spacing.xs))
      }
      Text(detail, style = style, color = palette.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** The time left on a started title, from its runtime, or null without a runtime. */
internal fun timeLeft(item: LibraryGridItem): TimeLeft.Label? {
  val progress = item.progress ?: return null
  val runtime = item.runtimeMinutes ?: return null
  return TimeLeft.format(ceil(runtime * (1.0 - progress)).toInt().coerceAtLeast(1))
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
          SkeletonBar(160.dp, 12.dp, layout.titleLine)
          SkeletonBar(72.dp, 10.dp, layout.detailLine)
        }
      }
    } else {
      Column {
        Box(art)
        Column(Modifier.padding(top = LibraryGridLayout.captionGap), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
          SkeletonBar(layout.cellWidth * 0.8f, 12.dp, layout.titleLine)
          SkeletonBar(layout.cellWidth * 0.45f, 10.dp, layout.detailLine)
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

/** "The Matrix, 1999, watched", or "..., 40 percent watched". */
@Composable
private fun spokenLabel(item: LibraryGridItem): String {
  val watched = stringResource(R.string.library_cell_watched)
  val left = timeLeft(item)?.spoken
  val progress = left ?: item.progress?.let { stringResource(R.string.library_cell_progress, (it * 100).roundToInt()) }
  val show = if (item.kind == CatalogKind.series) stringResource(R.string.media_card_tv_series) else null
  return remember(item, watched, progress, show) {
    buildList {
      add(item.name)
      item.year?.let { add(it.toString()) }
      show?.let { add(it) }
      if (item.isPlayed) add(watched) else progress?.let { add(it) }
    }.joinToString(", ")
  }
}
