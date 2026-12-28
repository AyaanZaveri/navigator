package app.navigator.ui.title

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import app.navigator.ui.components.rememberCardSnapFling
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.CastRailLayout
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.core.TitlePerson
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.GlassIconButton
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.PlayActionLabel
import app.navigator.ui.components.PlayProgress
import app.navigator.ui.components.RailCacheWindow
import app.navigator.ui.streams.StreamChooserButton
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.LayoutMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

// MARK: actions

/**
 * Play (or Resume), then Shuffle for shows, Watched and the local Like
 * (`detail-actions.tsx`), ported from `TitleActions` in
 * `TitleSections.swift`. Play starts the server's default version at once.
 * The chevron beside Play ([onChooseStream], null hides it) opens the
 * stream page to choose a version and spins while [isChoosing].
 *
 * With a [secondary] action (the Download pill), Play and the chevron
 * take the first row and the secondary action leads a second row with
 * Shuffle, Watched and Like, so the primary action stands apart.
 *
 * [request] is Seerr's Request pill. It shows only for a title missing from
 * the library, in place of "Not in your Jellyfin library".
 */
@Composable
internal fun TitleActions(
  action: PlayAction,
  liked: Boolean,
  onPlay: () -> Unit,
  onShuffle: () -> Unit,
  onLike: () -> Unit,
  onToggleWatched: () -> Unit,
  modifier: Modifier = Modifier,
  onChooseStream: (() -> Unit)? = null,
  isChoosing: Boolean = false,
  secondary: (@Composable (Modifier) -> Unit)? = null,
  request: (@Composable (Modifier) -> Unit)? = null,
) {
  val gap = Arrangement.spacedBy(Spacing.s)
  if (secondary != null && !action.missing) {
    // the rows sit farther apart than the buttons in a row, so they read as two groups.
    Column(modifier.testTag("title-actions"), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
        PlayButton(action, onPlay, Modifier.weight(1f))
        ChooserButton(action, onChooseStream, isChoosing)
      }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
        secondary(Modifier.weight(1f))
        MarkButtons(action, liked, onShuffle, onLike, onToggleWatched)
      }
    }
    return
  }
  Row(
    modifier.testTag("title-actions"),
    horizontalArrangement = gap,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (action.missing) {
      // with seerr connected, the Request pill takes the place of the note that the title is missing.
      request?.invoke(Modifier.weight(1f)) ?: NotInLibrary(Modifier.weight(1f))
    } else {
      PlayButton(action, onPlay, Modifier.weight(1f))
      ChooserButton(action, onChooseStream, isChoosing)
    }
    MarkButtons(action, liked, onShuffle, onLike, onToggleWatched)
  }
}

@Composable
private fun ChooserButton(action: PlayAction, onChooseStream: (() -> Unit)?, isChoosing: Boolean) {
  onChooseStream?.let { choose ->
    StreamChooserButton(onClick = { if (!isChoosing && !action.isLoading) choose() }, enabled = action.canPlay, isChoosing = isChoosing)
  }
}

// parity: title.shuffle
/** Shuffle for shows and Watched (both hidden for a missing title), then Like. */
@Composable
private fun MarkButtons(action: PlayAction, liked: Boolean, onShuffle: () -> Unit, onLike: () -> Unit, onToggleWatched: () -> Unit) {
  if (!action.missing) {
    if (action.showsShuffle) {
      GlassIconButton(
        icon = Lucide.shuffle,
        contentDescription = stringResource(R.string.title_shuffle),
        onClick = { if (!action.isLoading) onShuffle() },
        enabled = action.canShuffle,
        // a tap that does nothing while the page loads feels like nothing.
        haptic = if (action.isLoading) HapticFeedback.none else HapticFeedback.selection,
        modifier = Modifier.testTag("title-shuffle"),
      )
    }
    action.watched?.let { watched ->
      val state = stringResource(R.string.title_selected)
      GlassIconButton(
        icon = Lucide.check,
        contentDescription = stringResource(if (watched) R.string.title_mark_unwatched else R.string.title_mark_watched),
        onClick = onToggleWatched,
        // on and off feel different, so the state change reads without looking.
        haptic = if (watched) HapticFeedback.toggleOff else HapticFeedback.toggleOn,
        tint = if (watched) NavigatorTheme.palette.primary else NavigatorTheme.palette.foreground,
        modifier = Modifier
          .testTag("title-watched")
          .semantics {
            selected = watched
            if (watched) stateDescription = state
          },
      )
    }
  }
  val likedState = stringResource(R.string.title_selected)
  GlassIconButton(
    icon = Lucide.heart,
    contentDescription = stringResource(if (liked) R.string.title_unlike else R.string.title_like),
    onClick = onLike,
    filled = liked,
    haptic = if (liked) HapticFeedback.toggleOff else HapticFeedback.toggleOn,
    tint = if (liked) NavigatorTheme.palette.primary else NavigatorTheme.palette.foreground,
    modifier = Modifier
      .testTag("title-like")
      .semantics {
        selected = liked
        if (liked) stateDescription = likedState
      },
  )
}

@Composable
private fun PlayButton(action: PlayAction, onPlay: () -> Unit, modifier: Modifier = Modifier) {
  val verb = stringResource(
    when (action.verb) {
      PlayVerb.play -> R.string.title_play
      PlayVerb.resume -> R.string.title_resume
      PlayVerb.tryAgain -> R.string.title_try_again
    },
  )
  val detail = action.episodeCode ?: action.fromTime?.let { stringResource(R.string.title_play_from, it) }
  val spokenDetail = detail ?: action.spokenEpisode
  val spoken = listOfNotNull(
    spokenDetail?.let { stringResource(R.string.title_play_spoken, verb, it) } ?: verb,
    action.progress?.left?.spoken,
  ).joinToString(", ")
  val loading = stringResource(R.string.title_loading)
  PillButton(
    onClick = { if (!action.isLoading) onPlay() },
    kind = PillKind.action,
    enabled = action.canPlay,
    haptic = HapticFeedback.impact,
    // talkback reads the verb, the episode and the time left as one label.
    modifier = modifier
      .testTag("title-play")
      .semantics {
        contentDescription = spoken
        if (action.isLoading) stateDescription = loading
      },
  ) {
    Row(
      Modifier.clearAndSetSemantics { },
      horizontalArrangement = Arrangement.spacedBy(Spacing.s),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      PlayActionLabel(
        verb = verb,
        detail = detail,
        isLoading = action.isLoading,
        progress = action.progress?.let { PlayProgress(it.fraction, it.left.label) },
      )
    }
  }
}

/** The disabled secondary pill a catalog page shows when the library lacks the title. */
@Composable
private fun NotInLibrary(modifier: Modifier = Modifier) {
  val hint = stringResource(R.string.title_not_in_library_hint)
  val label = stringResource(R.string.title_not_in_library)
  PillButton(
    onClick = {},
    kind = PillKind.secondary,
    enabled = false,
    modifier = modifier
      .testTag("detail-not-in-library")
      .semantics { contentDescription = "$label. $hint" },
  ) {
    LucideIcon(Lucide.serverOff, size = ControlMetrics.iconSize)
    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

// MARK: synopsis

/**
 * A description clamped to three lines, like the App Store and the Apple
 * TV app (`synopsis.tsx`). When it is longer, the whole block toggles it
 * and a "More" label sits on a fade at the end of the third line. It dims
 * while pressed, as inline text actions do, and has no ripple.
 */
@Composable
internal fun Synopsis(text: String, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  val reduceMotion = NavigatorTheme.reduceMotion
  var expanded by rememberSaveable(text) { mutableStateOf(false) }
  var truncates by remember(text) { mutableStateOf(false) }
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val toggles = truncates || expanded
  Box(
    modifier
      .fillMaxWidth()
      .testTag("title-overview")
      .alpha(if (pressed && toggles) Motion.pressedOpacity else 1f)
      .then(if (reduceMotion) Modifier else Modifier.animateContentSize(Motion.expand()))
      .clickable(
        interactionSource = interaction,
        indication = null,
        enabled = toggles,
        role = Role.Button,
        onClickLabel = stringResource(if (expanded) R.string.title_show_less else R.string.title_show_more),
      ) { expanded = !expanded },
  ) {
    Text(
      text,
      modifier = Modifier.fillMaxWidth(),
      style = TypeRole.synopsis.style,
      color = palette.foreground,
      maxLines = if (expanded) Int.MAX_VALUE else 3,
      overflow = TextOverflow.Clip,
      onTextLayout = { layout: TextLayoutResult -> if (!expanded) truncates = layout.hasVisualOverflow },
    )
    AnimatedVisibility(
      visible = truncates && !expanded,
      modifier = Modifier.align(Alignment.BottomEnd),
      enter = fadeIn(Motion.easeOut(100)),
      exit = fadeOut(Motion.easeOut(100)),
    ) {
      Row(Modifier.clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
        // the fade lets the clipped line run under the label instead of ending at a hard edge.
        Spacer(
          Modifier
            .width(48.dp)
            .height(with(LocalDensity.current) { TypeRole.synopsis.style.lineHeight.toDp() })
            .background(Brush.horizontalGradient(listOf(palette.background.copy(alpha = 0f), palette.background))),
        )
        Text(
          stringResource(R.string.title_more),
          modifier = Modifier
            .background(palette.background)
            .padding(start = Spacing.xs),
          style = TypeRole.synopsis.face(app.navigator.ui.theme.NavigatorFace.semibold).style,
          color = palette.foreground,
          maxLines = 1,
        )
      }
    }
  }
}

/**
 * The place of a description that is still loading: three lines, as most
 * descriptions take, so nothing under it moves when the text arrives.
 */
@Composable
internal fun SynopsisPlaceholder(modifier: Modifier = Modifier) {
  val label = stringResource(R.string.title_loading_details)
  Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Text("", Modifier.clearAndSetSemantics { }, style = TypeRole.synopsis.style, minLines = 3)
    CircularProgressIndicator(
      Modifier
        .size(24.dp)
        .semantics { contentDescription = label },
      color = NavigatorTheme.palette.mutedForeground,
      strokeWidth = 2.dp,
    )
  }
}

// MARK: credits

// parity: title.cast
/**
 * Creator, Director and Writer beside a label column as wide as the
 * longest label (`TitleCredits` in Swift). The block reads from the
 * leading edge, even on phones where the facts above it are centered. When
 * the labels would take more than 30% of the width (large text), the
 * values stack under their labels.
 */
@Composable
internal fun TitleCreditsBlock(rows: List<CreditRow>, width: Dp, modifier: Modifier = Modifier) {
  if (rows.isEmpty()) return
  val palette = NavigatorTheme.palette
  val labelStyle = TypeRole.metadata.style
  val labels = rows.map { row ->
    pluralStringResource(
      when (row.kind) {
        CreditKind.creator -> R.plurals.title_credit_creator
        CreditKind.director -> R.plurals.title_credit_director
        CreditKind.writer -> R.plurals.title_credit_writer
      },
      row.names.size,
    )
  }
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val labelWidth = remember(labels, labelStyle, density) {
    with(density) { labels.maxOf { measurer.measure(it, labelStyle).size.width }.toDp() }
  }
  val gap = Spacing.s
  val stacked = labelWidth + gap > width * 0.3f
  Column(
    modifier
      .fillMaxWidth()
      .testTag("title-credits"),
    verticalArrangement = Arrangement.spacedBy(Spacing.s),
  ) {
    rows.forEachIndexed { index, row ->
      val label = labels[index]
      val names = row.names.joinToString(", ")
      // one talkback stop per row: "Directors, Ava Lin, Sam Roe".
      val rowModifier = Modifier.clearAndSetSemantics { contentDescription = "$label, $names" }
      if (stacked) {
        Column(rowModifier, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
          Text(label, style = labelStyle, color = palette.mutedForeground)
          Text(names, style = TypeRole.caption.style, color = palette.foreground)
        }
      } else {
        Row(rowModifier, horizontalArrangement = Arrangement.spacedBy(gap)) {
          Text(label, modifier = Modifier.width(labelWidth), style = labelStyle, color = palette.mutedForeground)
          Text(names, modifier = Modifier.weight(1f), style = TypeRole.caption.style, color = palette.foreground)
        }
      }
    }
  }
}

// MARK: cast

/**
 * The cast rail: round portraits with initials underneath, the name and the
 * role, all cells the same height ([CastRailLayout]).
 */
@Composable
internal fun CastRail(people: List<TitlePerson>, metrics: LayoutMetrics, imageURL: (TitlePerson, Float) -> String?, modifier: Modifier = Modifier) {
  val layout = rememberCastRailLayout(metrics)
  val state = rememberLazyListState()
  Column(
    modifier
      .testTag("title-cast")
      .semantics { isTraversalGroup = true },
    verticalArrangement = Arrangement.spacedBy(Spacing.m),
  ) {
    RailTitle(stringResource(R.string.title_cast), metrics)
    LazyRow(
      state = state,
      // a screen of people ahead composes in idle frames, as in the card rails.
      cacheWindow = RailCacheWindow,
      contentPadding = PaddingValues(horizontal = metrics.gutter),
      horizontalArrangement = Arrangement.spacedBy(layout.itemGap.dp),
      verticalAlignment = Alignment.Top,
      flingBehavior = rememberCardSnapFling(state),
      modifier = Modifier.height(layout.height.dp),
    ) {
      items(people, key = { it.id }, contentType = { "cast" }) { person ->
        CastCell(person, layout, imageURL(person, layout.avatarSize.toFloat()))
      }
    }
  }
}

@Composable
internal fun rememberCastRailLayout(metrics: LayoutMetrics): CastRailLayout {
  val fontScale = LocalDensity.current.fontScale
  return remember(fontScale, metrics.isRoomy) { CastRailLayout(fontScale = fontScale.toDouble(), roomy = metrics.isRoomy) }
}

@Composable
private fun CastCell(person: TitlePerson, layout: CastRailLayout, imageURL: String?) {
  val palette = NavigatorTheme.palette
  var nameLines by remember(person.id) { mutableIntStateOf(2) }
  val spoken = person.role?.let { stringResource(R.string.title_cast_spoken, person.name, it) } ?: person.name
  Column(
    Modifier
      .width(layout.width.dp)
      .height(layout.height.dp)
      .clearAndSetSemantics { contentDescription = spoken },
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(layout.avatarGap.dp),
  ) {
    Box(
      Modifier
        .size(layout.avatarSize.dp)
        .clip(CircleShape)
        .background(palette.muted),
      contentAlignment = Alignment.Center,
    ) {
      Text(initials(person.name), style = TypeRole.body.face(app.navigator.ui.theme.NavigatorFace.medium).size(20f).style, color = palette.mutedForeground)
      if (imageURL != null) {
        ArtworkImage(
          sources = listOf(imageURL),
          modifier = Modifier.matchParentSize(),
          placeholder = androidx.compose.ui.graphics.Color.Transparent,
          identity = person.id,
          symbol = false,
          outline = false,
        )
      }
    }
    Column(
      Modifier
        .width(layout.width.dp)
        .height(layout.copyHeight.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(layout.textGap.dp),
    ) {
      Text(
        person.name,
        style = TypeRole.castName.style,
        color = palette.foreground,
        textAlign = TextAlign.Center,
        maxLines = if (person.role == null) 3 else 2,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { nameLines = it.lineCount.coerceIn(1, 2) },
      )
      person.role?.let { role ->
        Text(
          role,
          style = TypeRole.castRole.style,
          color = palette.mutedForeground,
          textAlign = TextAlign.Center,
          maxLines = CastRailLayout.roleLineLimit(nameLines),
          overflow = TextOverflow.Ellipsis,
          // weighted, so it is measured after the name: the name keeps its two
          // lines on tablets too and the role gets what is left, as on ios.
          modifier = Modifier.weight(1f, fill = false),
        )
      }
    }
  }
}

/** The first letters of up to two words. */
internal fun initials(name: String): String =
  name.split(" ").filter { it.isNotEmpty() }.take(2).mapNotNull { it.firstOrNull()?.toString() }.joinToString("")

/** A title page rail heading at the gutter: railTitle, marked as a heading. */
@Composable
internal fun RailTitle(text: String, metrics: LayoutMetrics, modifier: Modifier = Modifier) {
  Text(
    text,
    modifier = modifier
      .padding(horizontal = metrics.gutter)
      .semantics { heading() },
    style = TypeRole.railTitle.style,
    color = NavigatorTheme.palette.foreground,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
  )
}

// MARK: previews

private val previewCast = listOf(
  TitlePerson(id = "1", name = "Ava Lindqvist", role = "Captain Mara Vale", credit = "Actor"),
  TitlePerson(id = "2", name = "Samuel Okoro", role = "Dr. Ilan Reyes", credit = "Actor"),
  TitlePerson(id = "3", name = "Jun Park", credit = "Actor"),
  TitlePerson(id = "4", name = "Margarethe Holloway-Brennan", role = "The Archivist of the Northern Reach", credit = "Actor"),
)

@Preview(widthDp = 390)
@Composable
private fun TitleActionsPreview() {
  NavigatorTheme(darkTheme = true) {
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
      verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
      TitleActions(PlayAction(PlayVerb.play, episodeCode = "S01E03", showsShuffle = true, canShuffle = true, watched = false), false, {}, {}, {}, {})
      TitleActions(PlayAction(PlayVerb.resume, fromTime = "1:02:03", watched = true), true, {}, {}, {}, {})
      TitleActions(PlayAction(PlayVerb.play, missing = true), false, {}, {}, {}, {})
    }
  }
}

@Preview(widthDp = 390)
@Composable
private fun SynopsisAndCreditsPreview() {
  NavigatorTheme(darkTheme = false) {
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
      verticalArrangement = Arrangement.spacedBy(Spacing.xl),
    ) {
      Synopsis(
        "A salvage crew on the edge of charted space finds a derelict ship that should not exist, and a message " +
          "addressed to one of them. As the signal grows louder, the crew must decide what they are willing to " +
          "leave behind to follow it home.",
      )
      TitleCreditsBlock(
        rows = listOf(CreditRow(CreditKind.director, listOf("Ava Lin")), CreditRow(CreditKind.writer, listOf("Ava Lin", "Sam Roe"))),
        width = 358.dp,
      )
    }
  }
}

@Preview(widthDp = 390)
@Composable
private fun CastRailPreview() {
  NavigatorTheme(darkTheme = true) {
    CastRail(
      people = previewCast,
      metrics = LayoutMetrics(DpSize(390.dp, 844.dp)),
      imageURL = { _, _ -> null },
      modifier = Modifier
        .background(NavigatorTheme.palette.background)
        .padding(vertical = Spacing.l),
    )
  }
}
