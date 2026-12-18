package app.navigator.ui.streams

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinMediaSource
import app.navigator.core.Lucide
import app.navigator.ui.components.glassRim
import app.navigator.ui.components.CardMenuDefaults
import app.navigator.ui.components.FlowLayout
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.MenuItem
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.cardMenuButton
import app.navigator.ui.downloads.DownloadPhase
import app.navigator.ui.downloads.DownloadRing
import app.navigator.ui.downloads.spokenValue
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * The text rules of a stream card, kept free of compose so jvm tests cover
 * them (`StreamCard.heading`, `detailText` and `spokenLabel` in Swift).
 */
object StreamCardText {
  /** The resolution, else the source, version title, name or server. */
  fun heading(source: JellyfinMediaSource): String =
    source.resolution ?: source.source ?: source.versionTitle ?: source.name ?: source.serverName

  /** The quieter source after the resolution ("2160p Remux"), only when a resolution leads. */
  fun sourceLabel(source: JellyfinMediaSource): String? = if (source.resolution != null) source.source else null

  /** The summary lines, without one that only repeats the heading. */
  fun detailText(source: JellyfinMediaSource): String {
    val heading = heading(source)
    return source.summary.filter { it != heading }.joinToString("\n")
  }

  /** How many of the provider's stars are filled. */
  fun filledStars(source: JellyfinMediaSource): Int = source.stars.count { it }

  /**
   * The parts TalkBack reads, in the card's visual order. [lightning] and
   * [stars] are the localized phrases for the provider marks.
   */
  fun spokenParts(source: JellyfinMediaSource, lightning: String, stars: String?): List<String> {
    val detail = detailText(source)
    return listOfNotNull(
      heading(source),
      sourceLabel(source),
      if (source.hasLightning) lightning else null,
      source.sizeLabel,
      stars,
      detail.ifEmpty { null },
      source.filename,
    ) + source.badges
  }
}

/** The provider's lightning mark color (Tailwind yellow 500, as on mobile). */
private val lightningColor = Color(0xFFEAB308)

/**
 * One file version on the stream page (`mobile/components/details/stream-card.tsx`),
 * ported from `StreamCard.swift`: the resolution with its source, the size,
 * the provider's stars and lightning, the technical summary and filename,
 * then the format badges. The whole card is one button.
 *
 * Android draws the card on the solid surface (card in dark mode, muted in
 * light mode), as mobile DESIGN.md asks, and presses it like the taller
 * episode cards. Touch and hold lifts it with a menu of Play and, once
 * downloads exist, Download ([onDownload]) ([cardMenuButton]).
 */
@Composable
fun StreamCard(
  source: JellyfinMediaSource,
  onSelect: () -> Unit,
  modifier: Modifier = Modifier,
  onDownload: (() -> Unit)? = null,
  /** Download mode, as swift's `purpose == .download`: the whole card saves the file and has no hold menu. */
  downloadsFile: Boolean = false,
  /** The saved file's phase: a small ring after the size. Null hides it. */
  downloadPhase: DownloadPhase? = null,
) {
  val palette = NavigatorTheme.palette
  val shape = RoundedCornerShape(Radius.surface)
  val lightning = stringResource(R.string.streams_lightning)
  val stars = if (source.stars.isEmpty()) null else stringResource(R.string.streams_stars, StreamCardText.filledStars(source), source.stars.size)
  val spoken = StreamCardText.spokenParts(source, lightning, stars).joinToString(", ")
  val playLabel = stringResource(R.string.streams_play)
  val phaseValue = downloadPhase?.takeIf { it != DownloadPhase.None }?.spokenValue()

  Box(modifier) {
    Column(
      Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = ControlMetrics.minHeight)
        // a wide card: a hold shrinks it to 96% and lifts it on the shared card menu,
        // scaled down to fit when the plate is wider than the window. in download mode
        // the whole card saves the file, so it has no menu, as on swift.
        .then(
          if (downloadsFile) {
            Modifier.cardButton(
              onClick = onSelect,
              onClickLabel = stringResource(R.string.streams_card_download_hint),
              scale = Motion.episodePressScale,
              haptic = HapticFeedback.selection,
            )
          } else {
            Modifier.cardMenuButton(
              onClick = onSelect,
              label = StreamCardText.heading(source),
              onLongClickLabel = stringResource(R.string.streams_card_options),
              onClickLabel = stringResource(R.string.streams_card_hint),
              holdScale = CardMenuDefaults.wideHoldScale,
              pressScale = Motion.episodePressScale,
              // one light tick when a stream is chosen, never while scrolling the list.
              haptic = HapticFeedback.selection,
              menu = {
                MenuItem(playLabel, icon = Lucide.play, onClick = onSelect, modifier = Modifier.testTag("stream-menu-play"))
                // swift labels this with the file's download phase; that state comes with the downloads port.
                onDownload?.let { download ->
                  // once a file exists, the item names its phase and cannot start it again.
                  val saved = downloadPhase != null && downloadPhase != DownloadPhase.None
                  MenuItem(
                    if (saved) stringResource(downloadPhase!!.label) else stringResource(R.string.streams_download),
                    icon = Lucide.circleArrowDown,
                    onClick = download,
                    enabled = !saved,
                    modifier = Modifier.testTag("stream-menu-download"),
                  )
                }
              },
            )
          },
        )
        .background(if (palette.isDark) palette.card else palette.muted, shape)
        // swift draws stream cards on glass; inside the scrolling list, the rim is the part android can show.
        // at half strength: at full, a list of large cards read as bright outlines and pulled focus from the text.
        .glassRim(shape, alpha = StreamCardRimAlpha)
        .padding(Spacing.l)
        .semantics {
          contentDescription = spoken
          phaseValue?.let { stateDescription = it }
        }
        .testTag("stream-card-${source.id}"),
      verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
      StreamCardFace(source, downloadPhase)
    }
  }
}

/** The card's content. TalkBack reads the card's one label instead. */
@Composable
private fun StreamCardFace(source: JellyfinMediaSource, downloadPhase: DownloadPhase?) {
  val palette = NavigatorTheme.palette
  val detail = StreamCardText.detailText(source)
  Column(Modifier.clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
      // the name wraps before the size gives way, so a long version title never squeezes the size.
      FlowLayout(modifier = Modifier.weight(1f), spacing = Spacing.s, lineSpacing = Spacing.xs) {
        StreamName(source)
        if (source.hasLightning) LucideIcon(Lucide.zap, size = 14.dp, filled = true, tint = lightningColor)
      }
      // the size and the ring read as one pair, so they sit closer together than the gap before the name.
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        source.sizeLabel?.let {
          Text(
            it,
            style = TypeRole.metadata.face(NavigatorFace.semibold).style.copy(fontFeatureSettings = "tnum"),
            color = palette.foreground,
            maxLines = 1,
          )
        }
        downloadPhase?.let { DownloadRing(it, diameter = 18.dp, tint = palette.foreground, stroke = 1.5.dp) }
      }
    }
    if (source.stars.isNotEmpty()) {
      Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        source.stars.forEach { filled -> LucideIcon(Lucide.star, size = 14.dp, filled = filled, tint = palette.foreground) }
      }
    }
  }
  if (detail.isNotEmpty() || source.filename != null) {
    Column(Modifier.clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
      if (detail.isNotEmpty()) Text(detail, style = TypeRole.caption.style, color = palette.mutedForeground)
      source.filename?.let { Text(it, style = TypeRole.caption.style, color = palette.mutedForeground) }
    }
  }
  if (source.badges.isNotEmpty()) {
    FlowLayout(modifier = Modifier.clearAndSetSemantics { }, spacing = 6.dp) {
      source.badges.forEach { StreamBadge(it) }
    }
  }
}

/**
 * The version's name as one run of text, so the source sits just over a
 * word space after the resolution ("2160p Remux"): the same size, a lighter
 * weight and the muted color.
 */
@Composable
private fun StreamName(source: JellyfinMediaSource) {
  val palette = NavigatorTheme.palette
  val label = StreamCardText.sourceLabel(source)
  val text = buildAnnotatedString {
    append(StreamCardText.heading(source))
    if (label != null) {
      // a word space plus 2sp of tracking: about 6sp at 15, between a space and the 8dp item gap.
      withStyle(SpanStyle(letterSpacing = 2.sp)) { append(" ") }
      withStyle(SpanStyle(color = palette.mutedForeground, fontWeight = NavigatorFace.medium.weight)) { append(label) }
    }
  }
  Text(text, style = TypeRole.streamHeading.style, color = palette.foreground)
}

/**
 * A small format badge: the format's logo where one is bundled (Dolby
 * Vision, Atmos, IMAX and the rest in [StreamFormatLogo]), otherwise its
 * name, as `StreamBadge` in Swift.
 */
@Composable
private fun StreamBadge(text: String) {
  val palette = NavigatorTheme.palette
  Box(
    Modifier
      .defaultMinSize(minHeight = ControlMetrics.chipHeight)
      // no glass rim: a card holds up to six badges, and a rim on each made the row busy and read as buttons.
      .background(if (palette.isDark) palette.secondary else palette.background, RoundedCornerShape(Radius.small))
      .padding(horizontal = 7.dp, vertical = Spacing.xs),
    contentAlignment = Alignment.Center,
  ) {
    if (hasStreamFormatLogo(text)) {
      StreamFormatLogo(text, color = palette.foreground, compact = true)
    } else {
      Text(text, style = TypeRole.chip.face(NavigatorFace.semibold).style, color = palette.foreground, maxLines = 1)
    }
  }
}

/** How strong the glass rim is on a stream card, against the rim's full strength on small controls. */
private const val StreamCardRimAlpha = 0.5f

// MARK: previews

internal fun previewSource(
  id: String,
  resolution: String? = "2160p",
  source: String? = "Remux",
  size: String? = "58.2 GB",
  badges: List<String> = listOf("Dolby Vision", "HDR10", "Atmos", "TrueHD"),
  stars: List<Boolean> = emptyList(),
  lightning: Boolean = false,
  tags: Set<String> = setOf("2160p", "remux", "dolby-vision", "hdr10", "atmos", "truehd", "hevc"),
): JellyfinMediaSource =
  JellyfinMediaSource(
    id = id,
    itemID = "movie",
    serverName = "Living room",
    name = null,
    versionTitle = null,
    technicalLine = "HEVC · 10-bit · TrueHD 7.1",
    container = "mkv",
    sizeBytes = null,
    filename = "Dune.Part.Two.2024.$resolution.$source.mkv",
    resolution = resolution,
    source = source,
    sizeLabel = size,
    videoCodec = "hevc",
    audioFormat = "truehd",
    dynamicRange = "dolby-vision",
    bitDepth = 10,
    badges = badges,
    details = emptyList(),
    summary = listOf("HEVC · 10-bit · TrueHD 7.1"),
    stars = stars,
    hasLightning = lightning,
    filterTags = tags,
  )

@Preview
@Composable
private fun StreamCardPreview() {
  NavigatorTheme(darkTheme = true) {
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .width(380.dp)
        .padding(Spacing.l),
      verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
      StreamCard(previewSource("a", stars = listOf(true, true, true, false), lightning = true), onSelect = {})
      StreamCard(previewSource("b", resolution = "1080p", source = "WEB-DL", size = "6.1 GB", badges = listOf("SDR", "DD+", "AV1", "IMAX")), onSelect = {})
    }
  }
}

@Preview
@Composable
private fun StreamCardLightPreview() {
  NavigatorTheme(darkTheme = false) {
    Box(
      Modifier
        .background(NavigatorTheme.palette.background)
        .width(340.dp)
        .padding(Spacing.l),
    ) {
      StreamCard(previewSource("a", resolution = null, source = null, size = null, badges = emptyList()), onSelect = {})
    }
  }
}
