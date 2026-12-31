package app.navigator.ui.player.components

import android.os.Build
import android.view.RoundedCorner
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.ripple
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.player.PlayerChapter
import app.navigator.core.player.PlayerClockFormat
import app.navigator.core.player.PlayerDrawerSizes
import app.navigator.core.player.PlayerInsets
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.ShimmerText
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.GlassShadow
import app.navigator.ui.components.PanelBack
import app.navigator.ui.components.PanelBackHandler
import app.navigator.ui.components.ProgressCapsule
import app.navigator.ui.components.ProgressCapsuleGap
import app.navigator.ui.components.shrinkTowardTrailingEdge
import app.navigator.ui.streams.StreamFormatLogo
import app.navigator.ui.streams.hasStreamFormatLogo
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Drawer rules: the shape from the expo android `player-drawer.tsx`, the motion and the shadow from the swift drawer. */
object PlayerDrawerMetrics {
  /** The android surface's corner, and the floor for the trailing corners. */
  val radius: Dp = 22.dp

  /** Above and below the title's line, as the swift drawer pads its title. */
  val titleVerticalPadding: Dp = 8.dp

  /** Choice rows. */
  val rowRadius: Dp = 12.dp

  val listPadding: PaddingValues = PaddingValues(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 8.dp)

  /** Chapter frames and channel tiles. */
  val frameRadius: Dp = 6.dp

  /** How far past the screen's edge a closed drawer waits: its shadow must be out of sight too. */
  val hiddenRoom: Dp = 40.dp

  /** The last part of that way, which a closing drawer skips. */
  val hiddenSlack: Dp = 8.dp

  /** A swipe past this share of the width closes the drawer. */
  const val dismissShare: Float = 0.28f

  /** Or a fling right faster than this, in dp per second. */
  const val dismissVelocity: Float = 650f

  /**
   * A trailing corner concentric with the display corner, in dp: the
   * display radius less the drawer's inset from that corner (the larger of
   * its two edge insets, so the curve never runs outside the screen's),
   * rounded as swift rounds it, and never under [radius]. A display with
   * no rounded corner (0) keeps [radius].
   */
  fun trailingRadius(displayRadius: Float, inset: Float): Float =
    maxOf(radius.value, Math.round(displayRadius - inset).toFloat())

  /** Whether a released swipe closes the drawer. */
  fun shouldDismiss(drag: Float, width: Float, velocity: Float): Boolean =
    drag > width * dismissShare || velocity > dismissVelocity
}

/** Set by [PlayerDrawer] for every panel inside it. */
val LocalPlayerDrawerSizes = staticCompositionLocalOf { PlayerDrawerSizes.compact }

// parity: player.tracks
/**
 * The compact floating panel on the trailing side for Audio & subtitles
 * and Chapters. It moves as the swift drawer does: in on a 0.45s spring
 * with no bounce, out on a 0.3s one that keeps the speed of a fling, over
 * a dim that fades on its own. The dim follows a swipe. The panel blurs
 * the video under a dark veil ([videoGlass]), or is fully opaque where it
 * cannot.
 *
 * Tap outside, swipe right, system Back or the TalkBack dismiss element
 * closes it: it animates out, then calls [onDismiss]. The back gesture first
 * shrinks it a little toward its edge, as [PanelBack] does for every drawer. With reduce motion it
 * fades instead of sliding.
 */
@Composable
fun PlayerDrawer(
  title: String,
  layout: PlayerLayoutMetrics,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  /** A control at the end of the title's line. */
  accessory: (@Composable () -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  val width = layout.drawerWidth.dp
  val sizes = layout.drawerSizes
  val slide = with(density) { (width + layout.drawerTrailingInset.dp + PlayerDrawerMetrics.hiddenRoom).toPx() }
  val offset = remember { Animatable(if (reduceMotion) 0f else slide) }
  // the dim is its own value so it can follow a swipe, as on expo.
  val dimValue = remember { Animatable(if (reduceMotion) 1f else 0f) }
  val dim = dimValue.value
  var closing by remember { mutableStateOf(false) }
  val widthPx = with(density) { width.toPx() }
  LaunchedEffect(Unit) {
    if (reduceMotion) return@LaunchedEffect
    launch { dimValue.animateTo(1f, Motion.drawerDim(shown = true)) }
    offset.animateTo(0f, Motion.drawerOpen())
  }
  // null keeps the speed the panel has: a tap can close it while it still slides in.
  val close: (velocity: Float?) -> Unit = { velocity ->
    if (!closing) {
      closing = true
      scope.launch {
        if (!reduceMotion) {
          launch { dimValue.animateTo(0f, Motion.drawerDim(shown = false)) }
          val slack = with(density) { PlayerDrawerMetrics.hiddenSlack.toPx() }
          // the spring carries a fling out. a finger that turned back at the end still closes the drawer,
          // so its speed is dropped, or the panel would move in first.
          offset.animateTo(slide, Motion.panelClose(slack), initialVelocity = velocity?.coerceAtLeast(0f) ?: offset.velocity)
        }
        onDismiss()
      }
    }
  }
  val dismiss: () -> Unit = { close(null) }
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val back = remember { PanelBack() }
  PanelBackHandler(back, enabled = !closing, onBack = dismiss)

  val dismissLabel = stringResource(R.string.player_drawer_dismiss, title)
  Box(modifier.fillMaxSize()) {
    Box(
      Modifier
        .fillMaxSize()
        .graphicsLayer { alpha = dim }
        .background(PlayerColors.drawerDim)
        .clickable(interactionSource = null, indication = null, onClickLabel = dismissLabel, onClick = dismiss)
        .semantics {
          contentDescription = dismissLabel
          role = Role.Button
        },
    )
    // as on ios, the corners on the screen edge follow the display's own
    // curve; the inner corners keep the expo android 22dp.
    val display = rememberDisplayCornerRadii()
    val topEnd = PlayerDrawerMetrics.trailingRadius(display.top, maxOf(layout.drawerTrailingInset, layout.drawerTopInset).toFloat())
    val bottomEnd = PlayerDrawerMetrics.trailingRadius(display.bottom, maxOf(layout.drawerTrailingInset, layout.drawerBottomInset).toFloat())
    // start and end corners mirror on their own in rtl, where the drawer sits on the left.
    val shape = RoundedCornerShape(
      topStart = PlayerDrawerMetrics.radius,
      topEnd = topEnd.dp,
      bottomEnd = bottomEnd.dp,
      bottomStart = PlayerDrawerMetrics.radius,
    )
    Column(
      Modifier
        .align(Alignment.CenterEnd)
        .padding(top = layout.drawerTopInset.dp, bottom = layout.drawerBottomInset.dp, end = layout.drawerTrailingInset.dp)
        .width(width)
        .fillMaxHeight()
        .offset { IntOffset(offset.value.roundToInt(), 0) }
        .graphicsLayer {
          if (reduceMotion) alpha = dim
          shrinkTowardTrailingEdge(back, rtl)
        }
        .draggable(
          state = rememberDraggableState { delta ->
            if (!closing) {
              scope.launch {
                val next = (offset.value + delta).coerceAtLeast(0f)
                offset.snapTo(next)
                dimValue.snapTo((1f - next / widthPx.coerceAtLeast(1f)).coerceIn(0f, 1f))
              }
            }
          },
          orientation = Orientation.Horizontal,
          onDragStopped = { velocity ->
            val velocityDp = with(density) { velocity.toDp().value }
            if (PlayerDrawerMetrics.shouldDismiss(offset.value, widthPx, velocityDp)) {
              close(velocity)
            } else {
              launch { dimValue.animateTo(1f, Motion.systemEaseOut(200)) }
              offset.animateTo(0f, Motion.drawerReturn(), initialVelocity = velocity)
            }
          },
        )
        .dropShadow(shape, GlassShadow.drop)
        .clip(shape)
        .videoGlass(veil = PlayerColors.drawerGlass, fallback = PlayerColors.drawerFill)
        .semantics { paneTitle = title },
    ) {
      // the padding sits outside the 44dp line and the title centers in it,
      // as swift's frame(minHeight:) then padding; inside, the title hugged the top edge.
      Row(
        Modifier
          .fillMaxWidth()
          // lines up with the rows: the list's 8dp inset and the row's own.
          // a control is measured to the circle that shows, not to the larger target around it.
          .padding(
            start = (8 + sizes.rowPadding).dp,
            end = if (accessory == null) {
              (8 + sizes.rowPadding).dp
            } else {
              (sizes.titleButtonInset(topEnd.toDouble()) - (sizes.stepTargetSize - sizes.stepCircleSize) / 2).dp
            },
          )
          .padding(vertical = PlayerDrawerMetrics.titleVerticalPadding)
          .heightIn(min = sizes.titleHeight.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          title,
          modifier = Modifier.weight(1f).semantics { heading() },
          style = PlayerType.drawerTitle(sizes),
          color = Color.White,
        )
        if (accessory != null) CompositionLocalProvider(LocalPlayerDrawerSizes provides sizes, content = accessory)
      }
      CompositionLocalProvider(LocalPlayerDrawerSizes provides sizes) { this@Column.content() }
    }
  }
}

/**
 * A round button at the end of a drawer's title line, the same circle as
 * the timing buttons. Its target is as tall as the title's line, so the
 * line does not grow. [glyph] gets the icon size of the drawer it is in.
 */
@Composable
fun PlayerDrawerButton(label: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, glyph: @Composable (Dp) -> Unit) {
  val haptics = LocalHaptics.current
  val sizes = LocalPlayerDrawerSizes.current
  val interaction = remember { MutableInteractionSource() }
  Box(
    modifier
      .size(sizes.stepTargetSize.dp)
      .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button) {
        haptics.play(HapticFeedback.selection)
        onClick()
      }
      .semantics { contentDescription = label },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(sizes.stepCircleSize.dp)
        .clip(CircleShape)
        .background(Color.White.copy(alpha = 0.1f))
        // the ripple fills the circle that shows, not the target.
        .indication(interaction, ripple(bounded = true, color = Color.White)),
      contentAlignment = Alignment.Center,
    ) { glyph(sizes.iconSize.dp) }
  }
}

/** The display's corner radii on the drawer's side, in dp. */
private data class DisplayCornerRadii(val top: Float, val bottom: Float)

/**
 * Reads the display's rounded corners on the trailing side (the right, or
 * the left in rtl) from the window insets. Android 12 reports them; older
 * versions, and a window that does not reach a corner, give 0, which keeps
 * the plain radius.
 */
@Composable
private fun rememberDisplayCornerRadii(): DisplayCornerRadii {
  val view = LocalView.current
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  // a rotation moves the corners, and the configuration changes with it.
  val configuration = LocalConfiguration.current
  return remember(view, density, rtl, configuration.orientation, configuration.screenWidthDp, configuration.screenHeightDp) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
      DisplayCornerRadii(0f, 0f)
    } else {
      val (top, bottom) = DisplayCorners.radii(view, rtl)
      DisplayCornerRadii(top / density.density, bottom / density.density)
    }
  }
}

/** Kept apart so older versions never load [RoundedCorner]. */
@RequiresApi(Build.VERSION_CODES.S)
private object DisplayCorners {
  /** The top and bottom trailing radii in px; 0 where the device reports none. */
  fun radii(view: View, rtl: Boolean): Pair<Int, Int> {
    val insets = view.rootWindowInsets ?: return 0 to 0
    val top = insets.getRoundedCorner(if (rtl) RoundedCorner.POSITION_TOP_LEFT else RoundedCorner.POSITION_TOP_RIGHT)
    val bottom = insets.getRoundedCorner(if (rtl) RoundedCorner.POSITION_BOTTOM_LEFT else RoundedCorner.POSITION_BOTTOM_RIGHT)
    return (top?.radius ?: 0) to (bottom?.radius ?: 0)
  }
}

/** A section heading inside the drawer: "Audio", "Subtitles", "Timing". */
@Composable
fun PlayerDrawerSection(title: String, modifier: Modifier = Modifier, rows: @Composable ColumnScope.() -> Unit) {
  val sizes = LocalPlayerDrawerSizes.current
  Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(
      title,
      modifier = Modifier
        .padding(horizontal = sizes.rowPadding.dp)
        .semantics { heading() },
      style = PlayerType.drawerSection(sizes),
      color = PlayerColors.drawerSection,
    )
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp), content = rows)
  }
}

/** What leads a drawer row. */
sealed interface PlayerDrawerLeading {
  data object None : PlayerDrawerLeading

  data class Icon(val icon: PlayerIcon) : PlayerDrawerLeading

  /** A language: its flag when known, a globe for a known language without one, a help icon when unknown. */
  data class Language(val language: String?, val flag: String?) : PlayerDrawerLeading
}

/**
 * One selectable row: a leading flag or icon (or [thumbnail]), the label and
 * detail, and a checkmark when selected. An audio [format] with artwork
 * (Dolby Digital Plus, Atmos, TrueHD, DTS:X) draws its logo in place of the
 * codec words, with [formatDetail] beside it, as the swift drawer does. A selected row keeps its weight;
 * the fill and the check mark it. A [progress] draws the Continue Watching
 * capsule before the detail, and [spokenDetail] is what TalkBack says for both. A press draws the bounded white ripple,
 * as the expo android player drawer rows do.
 */
@Composable
fun PlayerDrawerRow(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  detail: String? = null,
  /** The detail is about something that goes on now, so a glint crosses it. */
  detailShimmers: Boolean = false,
  labelLines: Int = 2,
  progress: Float? = null,
  spokenDetail: String? = detail,
  format: String? = null,
  formatDetail: String? = null,
  leading: PlayerDrawerLeading = PlayerDrawerLeading.None,
  flagImage: (@Composable (region: String) -> Unit)? = null,
  thumbnail: (@Composable () -> Unit)? = null,
) {
  val haptics = LocalHaptics.current
  val sizes = LocalPlayerDrawerSizes.current
  val interaction = remember { MutableInteractionSource() }
  val shape = RoundedCornerShape(PlayerDrawerMetrics.rowRadius)
  val spoken = if (spokenDetail != null) stringResource(R.string.player_row_with_detail, label, spokenDetail) else label
  Row(
    modifier
      .fillMaxWidth()
      .heightIn(min = sizes.rowHeight.dp)
      .clip(shape)
      .background(if (selected) PlayerColors.drawerSelectedFill else Color.Transparent)
      // the expo android rows take the bounded white ripple.
      .selectable(selected = selected, interactionSource = interaction, indication = ripple(bounded = true, color = Color.White), role = Role.RadioButton) {
        haptics.play(HapticFeedback.selection)
        onClick()
      }
      .semantics(mergeDescendants = true) { contentDescription = spoken }
      .padding(
        start = (if (thumbnail != null) sizes.rowPicturePadding else sizes.rowPadding).dp,
        end = sizes.rowPadding.dp,
        top = sizes.rowPaddingVertical.dp,
        bottom = sizes.rowPaddingVertical.dp,
      ),
    horizontalArrangement = Arrangement.spacedBy((if (thumbnail != null) sizes.rowPictureSpacing else sizes.rowSpacing).dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (thumbnail != null) {
      thumbnail()
    } else {
      when (leading) {
        PlayerDrawerLeading.None -> Unit
        is PlayerDrawerLeading.Icon -> Box(Modifier.width(sizes.leadingWidth.dp), contentAlignment = Alignment.Center) {
          PlayerIconView(leading.icon, size = sizes.iconSize.dp, color = PlayerColors.drawerIcon)
        }
        is PlayerDrawerLeading.Language -> Box(Modifier.width(sizes.leadingWidth.dp), contentAlignment = Alignment.Center) {
          val flag = leading.flag
          if (flag != null && flagImage != null) {
            Box(Modifier.size(sizes.flagSize.dp).clip(CircleShape)) { flagImage(flag) }
          } else {
            PlayerIconView(if (leading.language == null) PlayerIcon.circleHelp else PlayerIcon.earth, size = sizes.iconSize.dp, color = PlayerColors.drawerIcon)
          }
        }
      }
    }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(label, style = PlayerType.drawerRow(sizes), color = if (selected) Color.White else PlayerColors.drawerRow, maxLines = labelLines, overflow = TextOverflow.Ellipsis)
      if (format != null && hasStreamFormatLogo(format)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
          // the same artwork as the stream filters, so a format reads the same everywhere. compact at every
          // size: the full one is taller than the detail line and spreads its row.
          StreamFormatLogo(format, color = PlayerColors.drawerFormat, lightInk = true, compact = true)
          // a blank line keeps the row as tall as a text detail when the logo stands alone.
          Text(formatDetail ?: " ", style = PlayerType.drawerDetail(sizes), color = PlayerColors.drawerDetail, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      } else if (detail != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(ProgressCapsuleGap), verticalAlignment = Alignment.CenterVertically) {
          // the text's own gray, so the bar does not outshine the channel's name.
          if (progress != null) {
            ProgressCapsule(
              progress,
              fill = PlayerColors.drawerDetail,
              track = PlayerColors.drawerProgressTrack,
              width = sizes.progressWidth.dp,
              height = sizes.progressHeight.dp,
            )
          }
          if (detailShimmers) {
            ShimmerText(
              detail,
              style = PlayerType.drawerDetail(sizes),
              color = PlayerColors.drawerDetail,
              highlight = Color.White,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              // the row says it already.
              announcePolite = false,
            )
          } else {
            Text(detail, style = PlayerType.drawerDetail(sizes), color = PlayerColors.drawerDetail, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    }
    Box(Modifier.width(sizes.leadingWidth.dp), contentAlignment = Alignment.Center) {
      if (selected) PlayerIconView(PlayerIcon.check, size = sizes.checkSize.dp)
    }
  }
}

/**
 * The Audio & subtitles drawer content: audio tracks, subtitles with Off
 * first, an optional Video section (the quality picker), then Timing last,
 * because timing is the rarer change. Selections take effect at once.
 */
@Composable
fun ColumnScope.PlayerTracksPanel(
  state: PlayerTracksState,
  onSelectAudio: (Int) -> Unit,
  onSelectSubtitle: (Int?) -> Unit,
  onSelectSecondarySubtitle: (Int?) -> Unit,
  onTimingStep: (kind: PlayerSyncKind, direction: Int, large: Boolean) -> Unit,
  onTimingReset: () -> Unit,
  flagImage: (@Composable (region: String) -> Unit)? = null,
  videoSection: (@Composable ColumnScope.() -> Unit)? = null,
  /** Says why there are no subtitles. Null leaves the section out. */
  noSubtitles: String? = null,
) {
  val sizes = LocalPlayerDrawerSizes.current
  Column(
    Modifier
      .weight(1f, fill = false)
      .verticalScroll(rememberScrollState())
      .padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 8.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    if (state.audio.isNotEmpty()) {
      PlayerDrawerSection(stringResource(R.string.player_audio)) {
        for (track in state.audio) {
          PlayerDrawerRow(
            label = track.label,
            detail = track.detail,
            format = track.format,
            formatDetail = track.formatDetail,
            leading = PlayerDrawerLeading.Language(track.language, track.flag),
            selected = track.selected,
            flagImage = flagImage,
            onClick = { onSelectAudio(track.id) },
          )
        }
      }
    }
    if (state.subtitles.isNotEmpty()) {
      PlayerDrawerSection(stringResource(R.string.player_subtitles)) {
        PlayerDrawerRow(
          label = stringResource(R.string.player_subtitles_off_row),
          leading = PlayerDrawerLeading.Icon(PlayerIcon.captionsOff),
          selected = state.subtitlesOff,
          onClick = { onSelectSubtitle(null) },
        )
        for (track in state.subtitles) {
          PlayerDrawerRow(
            label = track.label,
            detail = track.detail,
            leading = track.leading,
            selected = track.selected,
            flagImage = flagImage,
            onClick = { onSelectSubtitle(track.id) },
          )
        }
      }
    }
    if (state.subtitles.isEmpty() && noSubtitles != null) {
      PlayerDrawerSection(stringResource(R.string.player_subtitles)) {
        Text(
          noSubtitles,
          modifier = Modifier.padding(horizontal = sizes.rowPadding.dp, vertical = 6.dp),
          style = PlayerType.drawerEmpty(sizes),
          color = Color.White.copy(alpha = 0.65f),
        )
      }
    }
    if (state.secondarySubtitles.isNotEmpty()) {
      PlayerDrawerSection(stringResource(R.string.player_second_subtitles)) {
        PlayerDrawerRow(
          label = stringResource(R.string.player_subtitles_off_row),
          leading = PlayerDrawerLeading.Icon(PlayerIcon.captionsOff),
          selected = state.secondaryOff,
          onClick = { onSelectSecondarySubtitle(null) },
        )
        for (track in state.secondarySubtitles) {
          PlayerDrawerRow(
            label = track.label,
            detail = if (track.selected && state.secondaryFailed) stringResource(R.string.player_second_subtitles_failed) else track.detail,
            leading = track.leading,
            selected = track.selected,
            flagImage = flagImage,
            onClick = { onSelectSecondarySubtitle(track.id) },
          )
        }
      }
    }
    if (state.audio.isEmpty() && state.subtitles.isEmpty() && noSubtitles == null) {
      Text(
        stringResource(R.string.player_no_tracks),
        modifier = Modifier.padding(12.dp),
        style = PlayerType.drawerEmpty(sizes),
        color = Color.White.copy(alpha = 0.65f),
      )
    }
    if (videoSection != null) {
      // a header keeps the row from reading as one more subtitle track.
      PlayerDrawerSection(stringResource(R.string.player_video), rows = videoSection)
    }
    state.timing?.let { timing ->
      PlayerTimingSection(timing, onStep = onTimingStep, onReset = onTimingReset)
    }
  }
}

/** Puts a row in the middle: scrolls to it, then back by half the viewport. */
internal suspend fun LazyListState.centerItem(index: Int) {
  scrollToItem(index)
  val viewport = layoutInfo.viewportSize.height
  val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: 0
  scrollToItem(index, -(viewport - item) / 2)
}

/**
 * The Chapters drawer content: a frame, the title and the start time for
 * each chapter, the current one selected and scrolled to the middle when
 * the drawer opens. [thumbnail] draws a chapter's frame over the 16:9 slot;
 * by default it shows the frame from [frames] (keyed by chapter start) or
 * loads the server's chapter image, with a clapperboard until either is there.
 */
@Composable
fun ColumnScope.PlayerChaptersPanel(
  chapters: List<PlayerChapter>,
  activeIndex: Int?,
  drawerWidth: Double,
  onSelect: (PlayerChapter) -> Unit,
  frames: Map<Double, ImageBitmap> = emptyMap(),
  thumbnail: (@Composable BoxScope.(index: Int, chapter: PlayerChapter) -> Unit)? = null,
) {
  val list = rememberLazyListState()
  val sizes = LocalPlayerDrawerSizes.current
  val frameWidth = sizes.chapterWidth(drawerWidth).dp
  val frameShape = RoundedCornerShape(PlayerDrawerMetrics.frameRadius)
  LaunchedEffect(Unit) {
    activeIndex?.let { list.centerItem(it) }
  }
  LazyColumn(
    state = list,
    modifier = Modifier
      .weight(1f, fill = false)
      .selectableGroup(),
    contentPadding = PlayerDrawerMetrics.listPadding,
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    itemsIndexed(chapters, key = { index, chapter -> "$index-${chapter.time}" }) { index, chapter ->
      PlayerDrawerRow(
        label = chapter.title.ifEmpty { stringResource(R.string.player_chapter_number, index + 1) },
        detail = PlayerClockFormat.playbackTime(chapter.time),
        selected = index == activeIndex,
        onClick = { onSelect(chapter) },
        thumbnail = {
          Box(
            Modifier
              .size(frameWidth, (frameWidth.value * 9 / 16).roundToInt().dp)
              .clip(frameShape)
              .background(Color.White.copy(alpha = 0.08f))
              .border(1.dp, Color.White.copy(alpha = 0.1f), frameShape),
            contentAlignment = Alignment.Center,
          ) {
            PlayerIconView(PlayerIcon.clapperboard, size = sizes.chapterIconSize.dp, color = Color.White.copy(alpha = 0.5f))
            val frame = frames[chapter.time]
            // only a frame that arrives while the row is on screen fades in.
            val reveal = remember { frame == null }
            if (thumbnail != null) {
              thumbnail(index, chapter)
            } else if (frame != null) {
              ChapterFrame(frame, reveal)
            } else if (chapter.imageURL != null) {
              ArtworkImage(
                sources = listOfNotNull(chapter.imageURL),
                modifier = Modifier.fillMaxSize(),
                placeholder = Color.Transparent,
                symbol = false,
                outline = false,
              )
            }
          }
        },
      )
    }
  }
}

/**
 * A keyframe decoded from the file. One that arrives while the row is on
 * screen fades in like a cold artwork load; one already there shows at once.
 */
@Composable
private fun ChapterFrame(frame: ImageBitmap, reveal: Boolean) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val alpha = remember { Animatable(if (reveal && !reduceMotion) 0f else 1f) }
  LaunchedEffect(Unit) {
    if (alpha.value < 1f) alpha.animateTo(1f, Motion.reveal())
  }
  Image(
    bitmap = frame,
    contentDescription = null,
    // the slot is 16:9; crop hides letterbox slivers and codec alignment rows.
    contentScale = ContentScale.Crop,
    modifier = Modifier
      .fillMaxSize()
      .graphicsLayer { this.alpha = alpha.value },
  )
}

@Preview(name = "Tracks drawer", widthDp = 852, heightDp = 393, showBackground = true, backgroundColor = 0xFF2B3A44)
@Composable
private fun PlayerTracksDrawerPreview() {
  NavigatorTheme(darkTheme = true) {
    val layout = PlayerLayoutMetrics(width = 852.0, height = 393.0, insets = PlayerInsets(bottom = 21.0))
    PlayerDrawer(title = stringResource(R.string.player_tracks), layout = layout, onDismiss = {}) {
      PlayerTracksPanel(
        state = PlayerTracksState(
          audio = listOf(
            PlayerTrackOption(1, "English", "Dolby Digital Plus 5.1", "en", "GB", selected = true, format = "dd+", formatDetail = "5.1"),
            PlayerTrackOption(2, "English", "Commentary · AAC", "en", "GB"),
            PlayerTrackOption(3, "Japanese", "AAC", "ja", "JP"),
          ),
          subtitles = listOf(
            PlayerTrackOption(4, "English", "SDH · SRT", "en", "GB", selected = true),
            PlayerTrackOption(5, "Track 3", "PGS", null, null),
          ),
          subtitlesOff = false,
          secondarySubtitles = listOf(
            PlayerTrackOption(6, "Spanish", "SRT", "es", "ES", selected = true),
            PlayerTrackOption(7, "French", "SRT", "fr", "FR"),
          ),
          secondaryOff = false,
          timing = PlayerTimingState(
            subtitles = PlayerSyncRowState(0.5, canEarlier = true, canLater = true),
            audio = PlayerSyncRowState(0.0, canEarlier = true, canLater = true),
          ),
        ),
        onSelectAudio = {},
        onSelectSubtitle = {},
        onSelectSecondarySubtitle = {},
        onTimingStep = { _, _, _ -> },
        onTimingReset = {},
      )
    }
  }
}

@Preview(name = "Chapters drawer", widthDp = 852, heightDp = 393, showBackground = true, backgroundColor = 0xFF2B3A44)
@Composable
private fun PlayerChaptersDrawerPreview() {
  NavigatorTheme(darkTheme = true) {
    val layout = PlayerLayoutMetrics(width = 852.0, height = 393.0, insets = PlayerInsets(bottom = 21.0))
    PlayerDrawer(title = stringResource(R.string.player_chapters), layout = layout, onDismiss = {}) {
      PlayerChaptersPanel(
        chapters = PlayerPreviewData.chapters,
        activeIndex = 1,
        drawerWidth = layout.drawerWidth,
        onSelect = {},
      )
      Spacer(Modifier.size(0.dp))
    }
  }
}
