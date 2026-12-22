package app.navigator.ui.title

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.ArtworkURL
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.core.MediaKind
import app.navigator.core.SeerrError
import app.navigator.core.SeerrMediaType
import app.navigator.core.SeerrProgress
import app.navigator.core.SeerrSeason
import app.navigator.core.SeerrState
import app.navigator.core.SeerrTitle
import app.navigator.core.SeerrTitleStatus
import app.navigator.core.TimeLeft
import app.navigator.core.runCatchingCancellable
import app.navigator.core.seerrStateRequestable
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.DissolvingContent
import app.navigator.ui.components.FloatingSheet
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.ShimmerText
import app.navigator.ui.components.StatusGlyph
import app.navigator.ui.components.StatusPhase
import app.navigator.ui.components.SubtitleRow
import app.navigator.ui.components.focusRing
import app.navigator.ui.components.groupedSection
import app.navigator.ui.components.rememberFloatingSheetState
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// parity: browse.requests
/**
 * What the Request pill shows for one title, from Seerr's status and the
 * title's seasons. Ported from the web app's `SeerrRequestButton`.
 */
internal data class SeerrPill(
  /** The state the pill shows: for a show whose open seasons are all asked for, the state of those requests. */
  val state: SeerrState,
  /** The state Seerr reports for the whole title. */
  val titleState: SeerrState,
  val canRequest: Boolean,
  val type: SeerrMediaType,
  val seasons: List<SeerrSeason>,
  /** Whether the pill sends a request, not just reports one. */
  val requestable: Boolean,
  /** Seasons a new request can ask for. */
  val openSeasons: List<SeerrSeason>,
  /** How far the files on their way are. Null unless the pill reads as downloading. */
  val progress: SeerrProgress? = null,
) {
  /** The label the pill reads. */
  val label: Label
    get() = when (state) {
      // a declined or failed request is just another chance to ask, so it reads like a fresh one.
      SeerrState.requestable, SeerrState.declined, SeerrState.failed -> Label.request
      SeerrState.partial -> Label.requestMore
      SeerrState.pending, SeerrState.processing -> Label.requested
      SeerrState.downloading -> Label.downloading
      SeerrState.blocked -> Label.blocked
      SeerrState.available -> Label.request
    }

  /** The icon: a plus whenever the pill sends a request, otherwise the state's own. */
  val glyph: StatusPhase
    get() = when {
      requestable -> StatusPhase.Plus
      progress != null -> StatusPhase.Progress(progress.percent / 100f)
      state == SeerrState.pending || state == SeerrState.processing -> StatusPhase.Clock
      // on its way, with no size to show progress from. a spinner here could turn for hours
      state == SeerrState.downloading -> StatusPhase.Icon(Lucide.download)
      state == SeerrState.blocked -> StatusPhase.Blocked
      else -> StatusPhase.Plus
    }

  enum class Label { request, requestMore, requested, downloading, blocked }

  companion object {
    /** The pill for [status], or null to hide it: not ready, or nothing is left to request. */
    fun of(status: SeerrTitleStatus, type: SeerrMediaType): SeerrPill? {
      val ready = status as? SeerrTitleStatus.Ready ?: return null
      val state = ready.displayState(type)
      if (state == SeerrState.available) return null
      val open = ready.openSeasons
      val requestable = ready.canRequest && seerrStateRequestable(state) && (type == SeerrMediaType.movie || open.isNotEmpty())
      return SeerrPill(
        state, ready.state, ready.canRequest, type, ready.seasons.orEmpty(), requestable, open,
        progress = ready.progress.takeIf { state == SeerrState.downloading },
      )
    }
  }
}

/**
 * Seerr's slot in the title page's action row, or null to leave the row as
 * it is. A title missing from the library gets one pill for every state, so
 * its words and icon change in place: asking Seerr, Request, Requested, a
 * download, or "Not in your Jellyfin library" when Seerr cannot help. A
 * library show with seasons still to ask for gets "Request seasons" in the
 * episode rail's season header, which opens the season sheet. Anything else
 * (a library movie, no Seerr connection, an episode's page) leaves the row
 * alone.
 *
 * The first frame draws what a card's prefetch left ([TitlePrefetch]).
 * Status is read when the page appears, again when the app returns to the
 * foreground, and every 30 seconds while a download shows.
 */
@Composable
internal fun titleSeerrRequest(state: TitleState, missing: Boolean): (@Composable (Modifier) -> Unit)? {
  if (LocalInspectionMode.current || state.isEpisodeRoute) return null
  val type = when (state.summary.kind) {
    MediaKind.movie -> SeerrMediaType.movie
    MediaKind.series -> SeerrMediaType.tv
    else -> return null
  }
  val container = LocalAppContainer.current
  val account = container.seerr
  val session by account.session.collectAsStateWithLifecycle()

  // a library title keeps its TMDB id in the server's provider ids; a catalog title has it from its source.
  val tmdbID = state.details?.tmdbID ?: state.details?.metadata?.tmdbID ?: state.catalog?.title?.tmdbID
  val id = state.details?.imdbID ?: state.catalog?.title?.id ?: tmdbID?.let { "tmdb:$it" }
  val title = id?.let { SeerrTitle(type, it, tmdbID) }
  val current by rememberUpdatedState(title)

  // a request approved or finished elsewhere shows when the person comes back to the app.
  var refresh by remember { mutableIntStateOf(0) }
  var seenFirstResume by remember { mutableStateOf(false) }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    if (seenFirstResume) refresh += 1 else seenFirstResume = true
  }
  val known = remember(session, id) { title?.let(account::known) }
  var status by remember(session, id) { mutableStateOf(known?.status) }
  // seerr answered, or did not after the first try. until then the pill says that seerr is being asked,
  // not that nothing can be done.
  var settled by remember(session, id) { mutableStateOf(known != null) }
  LaunchedEffect(session, id, refresh) {
    if (session == null || id == null) return@LaunchedEffect
    // seerr asks tmdb for every title, and one dropped answer hid the pill for the whole visit, so ask twice
    repeat(2) { attempt ->
      if (attempt > 0) delay(3.seconds)
      val next = current?.let { asked -> runCatchingCancellable { account.titleStatus(asked, container.metadataSettings.client) }.getOrNull() }
      // a failed read keeps what is shown: an answer from a moment ago beats a sudden "not in your library"
      if (next is SeerrTitleStatus.Ready) status = next
      settled = true
      if (next is SeerrTitleStatus.Ready || (next as? SeerrTitleStatus.Failed)?.expired == true) return@LaunchedEffect
    }
  }
  val pill = status?.let { SeerrPill.of(it, type) }
  val lifecycle = LocalLifecycleOwner.current
  LaunchedEffect(session, id, pill?.progress != null) {
    if (pill?.progress == null) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) {
        // seerr reads the download clients once a minute, so half that is enough
        delay(30.seconds)
        val next = current?.let { asked -> runCatchingCancellable { account.titleStatus(asked, container.metadataSettings.client) }.getOrNull() }
        if (next is SeerrTitleStatus.Ready) status = next
      }
    }
  }

  val haptics = LocalHaptics.current
  val scope = rememberCoroutineScope()
  var sending by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var picking by remember { mutableStateOf(false) }
  // set once a show's request went through, so its sheet slides away instead of vanishing.
  var sent by remember { mutableStateOf(false) }
  val genericError = stringResource(R.string.seerr_generic_error)

  if (session == null || title == null) return null
  // in the library, only a show with seasons left to ask for needs seerr; play already covers the rest.
  if (!missing && !(type == SeerrMediaType.tv && pill?.requestable == true)) return null
  val send = { seasons: List<Int> ->
    if (!sending) {
      sending = true
      error = null
      scope.launch {
        try {
          // the new state decides the pill; a failed read leaves the old one
          (account.request(title, container.metadataSettings.client, seasons) as? SeerrTitleStatus.Ready)?.let { status = it }
          sent = true
          haptics.play(HapticFeedback.success)
        } catch (refused: SeerrError.Refused) {
          error = refused.message
          haptics.play(HapticFeedback.failure)
        } catch (cancel: CancellationException) {
          throw cancel
        } catch (_: Throwable) {
          error = genericError
          haptics.play(HapticFeedback.failure)
        } finally {
          sending = false
        }
      }
    }
  }
  val name = state.item.name
  val moreSeasons = stringResource(R.string.seerr_request_more_seasons, name)
  return { modifier ->
    if (missing) {
      SeerrRequestPill(
        pill = pill,
        checking = !settled,
        name = name,
        // a show sends from its sheet, which shows the wait itself
        sending = sending && !picking,
        error = if (picking) null else error,
        onClick = {
          error = null
          sent = false
          // a movie asks at once; a show asks which seasons first.
          if (type == SeerrMediaType.movie) send(emptyList()) else picking = true
        },
        modifier = modifier,
      )
    } else {
      // beside the season menu, where the seasons are: a plus in the play row read as "add to list".
      SeerrSeasonsAction(
        contentDescription = moreSeasons,
        onClick = {
          error = null
          sent = false
          picking = true
        },
        modifier = modifier,
      )
    }
    if (picking && pill != null) {
      SeerrSeasonSheet(
        name = name,
        // the list as it was when the sheet opened. the new state arrives as the sheet closes, and rows
        // that change groups then jump.
        seasons = remember { pill.seasons },
        open = remember { pill.openSeasons.map { it.seasonNumber } },
        sending = sending,
        error = error,
        sent = sent,
        onRequest = send,
        onDismiss = {
          picking = false
          sent = false
          error = null
        },
      )
    }
  }
}

/**
 * "Request seasons" at the trailing end of the season header: a plus and
 * muted text, like a section header's "See all", so it stays quieter than
 * the season name. It dims while pressed, as text actions do.
 */
@Composable
private fun SeerrSeasonsAction(contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  Row(
    modifier
      .heightIn(min = ControlMetrics.minHeight)
      .focusRing(interaction, RoundedCornerShape(Radius.medium))
      .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
        haptics.play(HapticFeedback.impact)
        onClick()
      }
      .clearAndSetSemantics { this.contentDescription = contentDescription }
      .alpha(if (pressed) Motion.pressedOpacity else 1f)
      .testTag("title-request"),
    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    LucideIcon(Lucide.plus, size = 16.dp, strokeWidth = 2.25f, tint = palette.mutedForeground)
    Text(stringResource(R.string.seerr_request_seasons_action), style = TypeRole.control.style, color = palette.mutedForeground, maxLines = 1)
  }
}

/** What the pill says. Null [text] draws an empty pill for the moment before Seerr usually answers. */
private data class PillFace(
  val key: String,
  val text: String?,
  val glyph: StatusPhase,
  val waits: Boolean = false,
  val time: TimeLeft.Label? = null,
)

/**
 * The one pill of a title the library lacks, in the secondary look. It says
 * whether Seerr can get the title and how far an earlier request got, and
 * does nothing once there is nothing to send. Every state is this same pill,
 * so its words dissolve and its icon draws from one into the next. [pill] is
 * null when Seerr has no answer: it is still being asked ([checking]), or it
 * cannot help.
 */
@Composable
internal fun SeerrRequestPill(
  pill: SeerrPill?,
  name: String,
  sending: Boolean,
  error: String?,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  checking: Boolean = false,
) {
  // words that flash by read as a blink, so the pill says that it asks only once that takes a moment
  var slow by remember { mutableStateOf(false) }
  val blank = checking && pill == null
  LaunchedEffect(blank) {
    if (!blank) return@LaunchedEffect
    delay(400.milliseconds)
    slow = true
  }
  val label = pill?.let {
    stringResource(
      when (it.label) {
        SeerrPill.Label.request -> R.string.seerr_request
        SeerrPill.Label.requestMore -> R.string.seerr_request_more
        SeerrPill.Label.requested -> R.string.seerr_requested
        SeerrPill.Label.downloading -> R.string.seerr_downloading
        SeerrPill.Label.blocked -> R.string.seerr_blocked
      },
    )
  }
  val checkingText = stringResource(R.string.seerr_checking)
  val missingText = stringResource(R.string.title_not_in_library)
  val progress = pill?.progress
  val face = when {
    sending -> PillFace("sending", stringResource(R.string.seerr_requesting), StatusPhase.Waiting, waits = true)
    pill == null && !checking -> PillFace("missing", missingText, StatusPhase.Icon(Lucide.serverOff))
    pill == null || label == null -> if (slow) PillFace("checking", checkingText, StatusPhase.Waiting, waits = true) else PillFace("blank", null, StatusPhase.Blank)
    progress != null -> PillFace(
      "progress",
      stringResource(R.string.seerr_downloading_percent, progress.percent),
      pill.glyph,
      time = progress.minutesLeft?.let(TimeLeft::format),
    )
    else -> PillFace(label, label, pill.glyph)
  }
  val requestable = pill?.requestable == true
  val spoken = when {
    face.key == "missing" -> "$missingText. ${stringResource(R.string.title_not_in_library_hint)}"
    pill == null -> checkingText
    // "Request Dune on Seerr", or "Dune: requested on Seerr" when the pill only reports.
    requestable || face.waits -> stringResource(R.string.seerr_request_spoken, face.text.orEmpty(), name)
    else -> listOfNotNull(stringResource(R.string.seerr_status_spoken, name, face.text.orEmpty().lowercase()), face.time?.spoken).joinToString(", ")
  }
  Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
    PillButton(
      onClick = onClick,
      kind = PillKind.secondary,
      enabled = requestable && !sending,
      // waiting and downloading keep full strength: they are news that moves, and the fade hid the shimmer
      dimmed = !requestable && !face.waits && progress == null && face.text != null,
      haptic = HapticFeedback.impact,
      modifier = Modifier
        .fillMaxWidth()
        .testTag(if (face.key == "missing") "detail-not-in-library" else "title-request")
        .semantics { contentDescription = spoken },
    ) {
      PillContent(face)
    }
    error?.let {
      Text(
        it,
        // talkback announces the failure without moving focus off the pill.
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = TypeRole.notice.style,
        color = NavigatorTheme.palette.destructive,
      )
    }
  }
}

/**
 * The glyph and status, and the time left at the far end, gray and in
 * regular weight. It keeps the status' size: two sizes on one line read as a
 * mistake. Where "1h 5m left" does not fit, it goes under the status, and
 * only there it is smaller.
 */
@Composable
private fun PillContent(face: PillFace) {
  val palette = NavigatorTheme.palette
  val measurer = rememberTextMeasurer()
  val status = TypeRole.action.style.copy(fontFeatureSettings = "tnum")
  val beside = TypeRole.body.style.copy(fontFeatureSettings = "tnum")
  val words: @Composable () -> Unit = {
    DissolvingContent(face, key = { it.key }) { shown ->
      // only a short wait shimmers: a download can take hours, and its number moves by itself
      if (shown.waits) {
        PillShimmer(shown.text.orEmpty())
      } else {
        Text(shown.text ?: " ", style = status, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
  BoxWithConstraints(contentAlignment = Alignment.Center) {
    val time = face.time?.label
    val stacked = time != null && with(LocalDensity.current) {
      val text = measurer.measure(face.text.orEmpty(), status, maxLines = 1).size.width + measurer.measure(time, beside, maxLines = 1).size.width
      text + (ControlMetrics.iconSize + Spacing.s + Spacing.m).roundToPx() > constraints.maxWidth
    }
    Row(
      when {
        time == null -> Modifier
        // two lines of large text grow the pill instead of touching its edges
        stacked -> Modifier.padding(vertical = Spacing.s)
        else -> Modifier.fillMaxWidth()
      },
      horizontalArrangement = Arrangement.spacedBy(if (stacked) Spacing.m else Spacing.s),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      StatusGlyph(face.glyph)
      if (time != null && stacked) {
        Column {
          words()
          Text(time, style = TypeRole.footnote.style, color = palette.mutedForeground, maxLines = 1)
        }
      } else {
        words()
        if (time != null) {
          Spacer(Modifier.weight(1f))
          Text(time, style = beside, color = palette.mutedForeground, maxLines = 1)
        }
      }
    }
  }
}

/** A short wait, in the app's shimmer. */
@Composable
private fun PillShimmer(text: String) {
  val color = LocalContentColor.current
  ShimmerText(
    text,
    role = TypeRole.action,
    color = color.copy(alpha = color.alpha * 0.55f),
    highlight = color,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}

/**
 * A season's poster at the start of its row, in the style of an Ask Navigator
 * result. Small, so a phone still shows five or six seasons at once.
 */
@Composable
private fun SeasonPoster(season: SeerrSeason) {
  val shape = RoundedCornerShape(Radius.small)
  val density = LocalDensity.current.density
  ArtworkImage(
    sources = remember(season.poster) { ArtworkURL.candidates(listOf(season.poster), ArtworkURL.Usage.poster, pixelWidth = 40.0 * density) },
    // the row's name says it all, so talkback skips the picture
    modifier = Modifier.size(width = 40.dp, height = 60.dp).clip(shape).clearAndSetSemantics { },
    shape = shape,
    symbol = false,
  )
}

/**
 * The seasons of a show on the app's floating sheet, as grouped lists. Seasons
 * nobody asked for are checklist rows and start checked; seasons on the server
 * or already asked for sit in their own group with their state, since a
 * dimmed, checked box read as a choice the person could not make.
 */
@Composable
private fun SeerrSeasonSheet(
  name: String,
  seasons: List<SeerrSeason>,
  open: List<Int>,
  sending: Boolean,
  error: String?,
  sent: Boolean,
  onRequest: (List<Int>) -> Unit,
  onDismiss: () -> Unit,
) {
  val palette = NavigatorTheme.palette
  val dismiss by rememberUpdatedState(onDismiss)
  val sheet = rememberFloatingSheetState()
  val scope = rememberCoroutineScope()
  var closing by remember { mutableStateOf(false) }
  val chosen = remember { mutableStateListOf<Int>().apply { addAll(open) } }
  val close = {
    if (!closing) {
      closing = true
      scope.launch { sheet.hide() }.invokeOnCompletion { dismiss() }
    }
  }
  LaunchedEffect(sent) { if (sent) close() }
  val openHeader = stringResource(R.string.seerr_seasons_open)
  val settledHeader = stringResource(R.string.seerr_seasons_settled)
  val details = seasons.associate { season ->
    season.seasonNumber to when (season.state) {
      SeerrState.available -> stringResource(R.string.seerr_season_available)
      SeerrState.partial -> stringResource(R.string.seerr_season_partial)
      SeerrState.downloading ->
        season.progress?.let { stringResource(R.string.seerr_downloading_percent, it.percent) } ?: stringResource(R.string.seerr_season_downloading)
      SeerrState.processing, SeerrState.pending -> stringResource(R.string.seerr_season_requested)
      SeerrState.declined -> stringResource(R.string.seerr_season_declined)
      SeerrState.failed -> stringResource(R.string.seerr_season_failed)
      else -> if (season.episodeCount > 0) pluralStringResource(R.plurals.seerr_season_episodes, season.episodeCount, season.episodeCount) else ""
    }
  }
  val choosable = seasons.filter { it.seasonNumber in open }
  val settled = seasons.filter { it.seasonNumber !in open }
  FloatingSheet(
    onDismissRequest = { dismiss() },
    state = sheet,
    paneTitle = stringResource(R.string.seerr_season_title, name),
  ) {
    Text(
      name,
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = Spacing.xl, end = Spacing.xl, top = Spacing.m)
        .semantics { heading() },
      style = TypeRole.sheetHeading.style,
      color = palette.foreground,
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    LazyColumn(
      Modifier
        .weight(1f, fill = false)
        .fillMaxWidth(),
    ) {
      groupedSection(key = "open", header = openHeader, footer = error, footerIsError = true) {
        choosable.forEach { season ->
          val number = season.seasonNumber
          row(
            key = "season-$number",
            onClick = if (sending) null else ({ if (number in chosen) chosen.remove(number) else chosen.add(number) }),
            role = Role.Checkbox,
            haptic = HapticFeedback.selection,
            modifier = {
              val on = number in chosen
              Modifier
                .testTag("seerr-season-$number")
                .semantics { toggleableState = ToggleableState(on) }
            },
          ) {
            SeasonPoster(season)
            val detail = details[number].orEmpty()
            if (detail.isEmpty()) {
              Text(season.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
              SubtitleRow(season.name, detail, Modifier.weight(1f))
            }
            // lucide's check, as on ios and elsewhere in the app, kept in place while hidden so rows never shift
            LucideIcon(
              Lucide.check,
              size = ControlMetrics.iconSize,
              strokeWidth = 2.5f,
              tint = palette.primary,
              modifier = Modifier.alpha(if (number in chosen) 1f else 0f),
            )
          }
        }
      }
      if (settled.isNotEmpty()) {
        groupedSection(key = "settled", header = settledHeader) {
          settled.forEach { season ->
            row(key = "season-${season.seasonNumber}", modifier = { Modifier.testTag("seerr-season-${season.seasonNumber}") }) {
              SeasonPoster(season)
              Text(season.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
              Text(details[season.seasonNumber].orEmpty(), style = TypeRole.rowDetail.style, color = palette.mutedForeground, maxLines = 1)
            }
          }
        }
      }
    }
    // always a count: "all" is wrong once some seasons are already requested.
    val label = pluralStringResource(R.plurals.seerr_request_seasons, chosen.size, chosen.size)
    PillButton(
      onClick = { if (!sending) onRequest(chosen.toList().sorted()) },
      enabled = chosen.isNotEmpty() && !sending,
      dimmed = chosen.isEmpty(),
      haptic = HapticFeedback.impact,
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = Spacing.xl)
        .padding(top = Spacing.m, bottom = Spacing.xl)
        .testTag("seerr-season-request"),
    ) {
      // it keeps waiting while the sheet leaves, instead of offering the request again
      DissolvingContent(sending || sent, key = { it }, alignment = Alignment.Center) { waits ->
        if (waits) {
          Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            StatusGlyph(StatusPhase.Waiting)
            PillShimmer(stringResource(R.string.seerr_requesting))
          }
        } else {
          Text(label, maxLines = 1)
        }
      }
    }
  }
}
