package app.navigator.ui.ask

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.ask.AskMessage
import app.navigator.core.ArtworkURL
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.HeroPresentation
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.TitleFormat
import app.navigator.core.runCatchingCancellable
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.MetadataFact
import app.navigator.ui.components.MetadataLine
import app.navigator.ui.components.ShimmerText
import app.navigator.ui.components.cardButton
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.title.TitleBadge
import app.navigator.ui.title.TitleFacts
import java.time.Instant
import kotlin.math.abs

/** Loads a result's full title (genres, runtime, ratings), which search results leave out. */
internal typealias AskTitleLoader = suspend (CatalogEntry) -> CatalogTitle?

/** One line of the transcript: a person's bubble, or Navigator's results and words. */
@Composable
internal fun AskMessageRow(
  message: AskMessage,
  working: Boolean,
  activity: String?,
  onOpen: (CatalogEntry) -> Unit,
  loadTitle: AskTitleLoader?,
  modifier: Modifier = Modifier,
) {
  when (message.role) {
    AskMessage.Role.person -> AskPersonBubble(message.text, modifier)
    AskMessage.Role.navigator -> AskReply(message, working, activity, onOpen, loadTitle, modifier)
  }
}

/** The person's question, on the trailing side. */
@Composable
private fun AskPersonBubble(text: String, modifier: Modifier) {
  val palette = NavigatorTheme.palette
  val spoken = stringResource(R.string.ask_person_message, text)
  Box(modifier.fillMaxWidth().padding(start = Spacing.huge), contentAlignment = Alignment.CenterEnd) {
    Text(
      text,
      modifier = Modifier
        // translucent, so the glass and the artwork behind it show through, as the chips below a reply do
        .background(palette.foreground.copy(alpha = 0.1f), RoundedCornerShape(Radius.plate))
        .padding(horizontal = Spacing.m, vertical = Spacing.s)
        .clearAndSetSemantics { contentDescription = spoken },
      style = TypeRole.body.style,
      color = palette.foreground,
    )
  }
}

/** What the reply's slot shows under its result rows. */
private sealed interface ReplyBody {
  /** The status line, keyed by the card count so each new card gets a fresh line under it. */
  data class Working(val cards: Int) : ReplyBody
  data object Words : ReplyBody
  data object Empty : ReplyBody
}

/** As on the web: the titles the reply used, then its words. */
@Composable
private fun AskReply(
  message: AskMessage,
  working: Boolean,
  activity: String?,
  onOpen: (CatalogEntry) -> Unit,
  loadTitle: AskTitleLoader?,
  modifier: Modifier,
) {
  val palette = NavigatorTheme.palette
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
    for (entry in message.results) {
      key(entry.id) {
        AskResultRow(entry, onClick = { onOpen(entry) }, loadTitle = loadTitle, modifier = Modifier.askArrival(AskArrival.card))
      }
    }
    val body = when {
      message.text.isEmpty() && working -> ReplyBody.Working(message.results.size)
      message.text.isNotEmpty() -> ReplyBody.Words
      else -> ReplyBody.Empty
    }
    AnimatedContent(
      targetState = body,
      // the old status line leaves in a tenth of a second; it would otherwise cross the card coming in.
      // the card around the reply animates its own height, so the slot does not.
      transitionSpec = { fadeIn(Motion.reveal()) togetherWith fadeOut(tween(100)) using null },
      label = "reply body",
    ) { shown ->
      when (shown) {
        is ReplyBody.Working -> AskWorking(activity)
        ReplyBody.Words -> AskStreamingText(message.text, style = TypeRole.body.style, color = palette.foreground)
        ReplyBody.Empty -> Unit
      }
    }
  }
}

/** The status line while the model or a tool works. */
@Composable
internal fun AskWorking(activity: String?, modifier: Modifier = Modifier) {
  val label = activity ?: stringResource(R.string.ask_thinking)
  // the web's gap-2.5 between the loader and the label
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    AskPixelLoader()
    // the same glint as "Finding versions" on a title page, at the web's medium weight; regular read thin
    // on the glass. the reply's size and line, so the reply takes its place without a jump in height.
    AnimatedContent(targetState = label, transitionSpec = { fadeIn(Motion.select()) togetherWith fadeOut(Motion.select()) using null }, label = "activity") {
      ShimmerText(text = it, role = TypeRole.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/**
 * The web's working mark (activity-status.tsx): a 3 by 3 grid of 4.5dp
 * dots that light up in a wave shaped like a chevron, so the status reads
 * as moving forward. Reduce motion leaves the cells still, as the web does.
 */
@Composable
internal fun AskPixelLoader(modifier: Modifier = Modifier) {
  val color = NavigatorTheme.palette.foreground
  val reduceMotion = NavigatorTheme.reduceMotion
  val inspection = LocalInspectionMode.current
  // seconds since the mark appeared; -1 keeps every cell at the base. read only while drawing.
  val elapsed = remember { mutableFloatStateOf(if (inspection) 0.3f else -1f) }
  LaunchedEffect(reduceMotion) {
    if (reduceMotion || inspection) return@LaunchedEffect
    // the wave starts as the mark appears, as css delays do
    val start = withFrameMillis { it }
    while (true) {
      withFrameMillis { elapsed.floatValue = (it - start) / 1000f }
    }
  }
  val side = AskPixelLoaderMath.CELL * 3 + AskPixelLoaderMath.GAP * 2
  Canvas(modifier.size(side.dp).clearAndSetSemantics { }) {
    val cell = AskPixelLoaderMath.CELL.dp.toPx()
    val step = cell + AskPixelLoaderMath.GAP.dp.toPx()
    val time = if (reduceMotion) -1.0 else elapsed.floatValue.toDouble()
    for (row in 0 until 3) {
      for (column in 0 until 3) {
        // dots, not the web's 1-pixel-radius squares: android draws its own status marks round too
        drawCircle(
          color = color.copy(alpha = AskPixelLoaderMath.opacity(row, column, time).toFloat()),
          radius = cell / 2,
          center = Offset(column * step + cell / 2, row * step + cell / 2),
        )
      }
    }
  }
}

/** The pixel loader's timing, from the web's `navigator-pixel-on` keyframes. */
internal object AskPixelLoaderMath {
  // the web's 4 px cells sit beside 14 px text; scaled up for the 16sp label, the grid spans its capitals and descenders
  const val CELL: Float = 4.5f
  const val GAP: Float = 1.5f
  const val PERIOD: Double = 0.65
  const val BASE: Double = 0.15

  /**
   * Each cell rests at 15%, rises to full by 18% of the 650ms cycle, holds
   * to 42%, then falls. The middle row leads and the outer rows trail by
   * 90ms a step, so the lit cells form a ">" that travels left to right.
   */
  fun opacity(row: Int, column: Int, elapsed: Double): Double {
    val delay = (column + abs(row - 1)) * 0.09
    // before its delay a cell rests at the base, as css does
    if (elapsed < delay) return BASE
    val phase = ((elapsed - delay) % PERIOD) / PERIOD
    // smoothstep stands in for the css ease-in-out of each segment
    fun ease(t: Double) = t * t * (3 - 2 * t)
    return when {
      phase < 0.18 -> BASE + (1 - BASE) * ease(phase / 0.18)
      phase < 0.42 -> 1.0
      else -> 1 - (1 - BASE) * ease((phase - 0.42) / 0.58)
    }
  }
}

/**
 * A title the reply used, drawn like the top of its title page: the type
 * and genres, then the same fact chips. A tap opens the page.
 */
@Composable
internal fun AskResultRow(entry: CatalogEntry, onClick: () -> Unit, loadTitle: AskTitleLoader?, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  val density = LocalDensity.current.density
  // tied titles arrive with details already loaded
  var details by remember(entry.id) { mutableStateOf(entry.title.takeIf { it.genres != null }) }
  LaunchedEffect(entry.id) {
    if (details != null || loadTitle == null) return@LaunchedEffect
    // search results carry no genres, runtime or ratings, so the row loads them itself
    val full = runCatchingCancellable { loadTitle(entry) }.getOrNull()
    details = CatalogTitle.merge(entry.title, full) ?: entry.title
  }
  val title = details ?: entry.title
  val identity = remember(title) { askResultIdentity(title) }
  val badges = remember(title) { askResultBadges(title) }
  Row(
    modifier
      .fillMaxWidth()
      .cardButton(onClick = onClick, onClickLabel = stringResource(R.string.ask_open_title))
      .semantics(mergeDescendants = true) { }
      .testTag("ask-result"),
    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    // centered on the poster, as one block beside it
    verticalAlignment = Alignment.CenterVertically,
  ) {
    val shape = RoundedCornerShape(Radius.small)
    ArtworkImage(
      sources = remember(title.poster) { ArtworkURL.candidates(listOf(title.poster), ArtworkURL.Usage.poster, pixelWidth = 52.0 * density) },
      // as tall as the text block beside it, so neither leaves a gap above and below the other
      modifier = Modifier.size(width = 52.dp, height = 78.dp).clip(shape),
      shape = shape,
      identity = entry.id,
    )
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
      // the name and its identity line read as one group; the chips sit apart from them
      Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        Text(title.name, style = TypeRole.bodyMedium.style, color = palette.foreground, maxLines = 2, overflow = TextOverflow.Ellipsis)
        MetadataLine(
          facts = identity.map { MetadataFact(it) },
          color = palette.glassMutedForeground,
          separatorColor = palette.glassMutedForeground,
          textAlign = androidx.compose.ui.text.style.TextAlign.Start,
        )
      }
      TitleFacts(badges = badges, centered = false)
    }
  }
}

/** "TV show · Drama · Mystery", the title page's identity line. */
internal fun askResultIdentity(title: CatalogTitle): List<String> {
  val item = MediaItem(
    id = title.id,
    kind = if (title.kind == CatalogKind.movie) MediaKind.movie else MediaKind.series,
    name = title.name,
    year = title.year,
    genres = title.genres.orEmpty(),
  )
  return HeroPresentation.metadata(item, rating = false)
}

/** The title page's chips: release, seasons or runtime, IMDb and the age rating. */
internal fun askResultBadges(title: CatalogTitle, now: Instant = Instant.now()): List<TitleBadge> {
  val badges = mutableListOf<TitleBadge>()
  TitleFormat.titleRelease(date = TitleFormat.day(title.releaseDate), year = title.year, now = now)?.let { badges += TitleBadge.Release(it) }
  if (title.kind == CatalogKind.series) {
    TitleFormat.seasonCount(title.seasons.orEmpty().map { it.number })?.let { badges += TitleBadge.Seasons(it) }
  } else {
    TitleFormat.runtime(title.runtimeLabel)?.let { badges += TitleBadge.Runtime(it.text, it.spoken) }
  }
  TitleFormat.rating(title.imdbRating)?.let { badges += TitleBadge.IMDb(it) }
  title.certification?.takeIf { it.isNotBlank() }?.let { badges += TitleBadge.Certification(it) }
  return badges
}

/** How a transcript part comes in. */
internal enum class AskArrival {
  /** A question pops up from the composer's corner, as a sent message does in Messages. */
  question,

  /** A reply only fades: its parts animate themselves. */
  reply,

  /** A title card drops into place from just above, a little small, and settles. */
  card,
}

/** Plays [kind]'s arrival once, when the part first composes. Reduce motion fades only. */
@Composable
internal fun Modifier.askArrival(kind: AskArrival): Modifier {
  val reduceMotion = NavigatorTheme.reduceMotion
  val inspection = LocalInspectionMode.current
  val moves = !reduceMotion && kind != AskArrival.reply
  // the question sits on the trailing side, so it pops from the trailing corner in either direction
  val trailing = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0f else 1f
  // opacity eases out; only the movement takes the arrival spring, since a spring on a fade cannot be seen
  val fade = remember { Animatable(if (inspection) 1f else 0f) }
  val progress = remember { Animatable(if (inspection) 1f else 0f) }
  val ticks = LocalAskRevealTicks.current
  // a card ticks as it lands, as each piece of the reply's text does
  LaunchedEffect(Unit) { if (kind == AskArrival.card) ticks?.reveal() }
  LaunchedEffect(Unit) { fade.animateTo(1f, Motion.reveal()) }
  LaunchedEffect(Unit) { if (moves) progress.animateTo(1f, Motion.arrive()) else progress.snapTo(1f) }
  return graphicsLayer {
    val p = progress.value
    alpha = fade.value
    if (!moves) return@graphicsLayer
    when (kind) {
      AskArrival.question -> {
        val scale = 0.8f + 0.2f * p
        scaleX = scale
        scaleY = scale
        translationY = (1f - p) * 12.dp.toPx()
        transformOrigin = TransformOrigin(trailing, 1f)
      }
      AskArrival.card -> {
        val scale = 0.92f + 0.08f * p
        scaleX = scale
        scaleY = scale
        translationY = -(1f - p) * 8.dp.toPx()
        transformOrigin = TransformOrigin(0.5f, 0f)
      }
      AskArrival.reply -> Unit
    }
  }
}

// MARK: Previews

internal object AskSamples {
  val severance = CatalogEntry(
    CatalogTitle(
      id = "tt11280740",
      kind = CatalogKind.series,
      name = "Severance",
      year = 2022,
      releaseDate = "2022-02-18",
      certification = "TV-MA",
      imdbRating = 8.7,
      genres = listOf("Drama", "Mystery"),
    ),
  )
  val dune = CatalogEntry(
    CatalogTitle(
      id = "tt15239678",
      kind = CatalogKind.movie,
      name = "Dune: Part Two",
      year = 2024,
      releaseDate = "2024-03-01",
      certification = "PG-13",
      imdbRating = 8.5,
      genres = listOf("Science Fiction", "Adventure"),
      runtimeLabel = "166",
    ),
  )
  val question = AskMessage(role = AskMessage.Role.person, text = "Who is in Severance?")
  val reply = AskMessage(
    role = AskMessage.Role.navigator,
    text = "Severance stars Adam Scott, Britt Lower and Patricia Arquette.",
    results = listOf(severance),
  )
}

@Preview
@Composable
private fun AskMessageRowsPreview() {
  NavigatorTheme(darkTheme = true) {
    Column(
      Modifier.background(NavigatorTheme.palette.card).padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
      AskMessageRow(AskSamples.question, working = false, activity = null, onOpen = {}, loadTitle = null)
      AskMessageRow(AskSamples.reply, working = false, activity = null, onOpen = {}, loadTitle = null)
      AskMessageRow(AskMessage(role = AskMessage.Role.navigator, text = "", results = listOf(AskSamples.dune)), working = true, activity = "Finding “Dune”", onOpen = {}, loadTitle = null)
    }
  }
}

@Preview
@Composable
private fun AskWorkingLightPreview() {
  NavigatorTheme(darkTheme = false) {
    Box(Modifier.background(NavigatorTheme.palette.card).padding(20.dp)) { AskWorking(activity = null) }
  }
}
