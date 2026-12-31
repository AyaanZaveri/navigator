package app.navigator.ui.live

import android.icu.text.ListFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.LiveChannel
import app.navigator.core.LiveProgram
import app.navigator.core.MatchupGround
import app.navigator.core.MatchupTile
import app.navigator.core.feedName
import app.navigator.core.station
import app.navigator.ui.components.FloatingSheet
import app.navigator.ui.components.FloatingSheetDefaults
import app.navigator.ui.components.LocalSheetDismiss
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PillKind
import app.navigator.ui.components.PlayActionLabel
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import java.time.Instant

/** A program the viewer asked about, with its channel. */
@Immutable
data class LiveProgramInfo(val channel: LiveChannel, val program: LiveProgram, val lineup: List<LiveChannel>)

/** About one program: when it airs, what it is, and its channel. */
@Composable
fun LiveProgramSheet(info: LiveProgramInfo, actions: LiveChannelActions, onDismiss: () -> Unit) {
  val palette = NavigatorTheme.palette
  val time = rememberLiveTime()
  val program = info.program
  // parity: search.live-games
  val game = info.channel.game
  val art = remember(game) { game?.let { MatchupTile(it) } }
  val scroll = rememberScrollState()
  // the crests are in the middle, so their game's text is under them.
  val side = if (art == null) Alignment.Start else Alignment.CenterHorizontally
  val align = if (art == null) TextAlign.Start else TextAlign.Center
  // the sheet is about the game, so its colors are the top of the sheet itself. they leave with the text when it scrolls.
  val colors: (@Composable () -> Unit)? = if (art == null) null else ({
    BoxWithConstraints(Modifier.graphicsLayer { translationY = -scroll.value.toFloat() }) {
      LiveGameArt(art, DpSize(maxWidth, ART_HEIGHT), Modifier.wrapContentHeight(Alignment.Top, unbounded = true), MatchupGround.Shape.Sheet, cornerRadius = 0.dp, hasEdge = false)
    }
  })
  FloatingSheet(onDismissRequest = onDismiss, paneTitle = game?.title ?: program.name, modifier = Modifier.testTag("live-info"), backdrop = colors) {
    val dismiss = LocalSheetDismiss.current ?: onDismiss
    Column(
      Modifier
        .weight(1f, fill = false)
        .verticalScroll(scroll)
        .padding(horizontal = Spacing.xl)
        .padding(top = if (art == null) Spacing.s else ART_HEIGHT - ART_FADE - HANDLE_HEIGHT, bottom = FloatingSheetDefaults.ContentBottomPadding),
      verticalArrangement = Arrangement.spacedBy(Spacing.xl),
    ) {
      Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Spacing.m), side) {
        val logo = @Composable { LiveChannelLogo(info.channel, DpSize(72.dp, 48.dp)) }
        // two lines are as high as the logo for every program. the title has its own full width below,
        // since beside the logo a long one left the space under it empty.
        val airing = @Composable {
          // the line heights space the pair. the name is the description's size, not smaller than it.
          Column(horizontalAlignment = side) {
            Text(info.channel.gamePlace() ?: info.channel.name, style = TypeRole.bodyMedium.style, color = palette.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
              "${time.day(program.start)}, ${time.range(program)}",
              style = TypeRole.caption.style.copy(fontFeatureSettings = "tnum"),
              // quieter than the name, as on a channel card. in one color the two lines looked like one style gone wrong.
              color = palette.glassMutedForeground,
            )
          }
        }
        if (art != null) {
          airing()
        } else if (LocalDensity.current.fontScale >= 1.6f) {
          // beside the logo, very large text would break in the middle of words.
          logo()
          airing()
        } else {
          Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            logo()
            airing()
          }
        }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs), horizontalAlignment = side) {
          Text(game?.title ?: program.name, Modifier.semantics { heading() }, style = TypeRole.sheetHeading.style, color = palette.foreground, textAlign = align)
          if (game == null) {
            program.episodeTitle?.let { Text(it, style = TypeRole.bodyMedium.style, color = palette.foreground) }
          } else if (game.isOnSeveral) {
            // the line over the title says how many they are.
            val names = remember(game) { ListFormatter.getInstance().format(game.channels.map { it.feedName }) }
            Text(names, style = TypeRole.bodyMedium.style, color = palette.foreground, textAlign = align, maxLines = 3, overflow = TextOverflow.Ellipsis)
          }
        }
      }
      // parity: browse.live-tv
      // the strong button under a game of tonight promises the game, and then something else plays. so before it starts
      // the button is quiet, and the line under it says what is on.
      val now = Instant.now()
      val isOn = program.isAiring(now)
      val station = info.channel.station
      Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Spacing.s), Alignment.CenterHorizontally) {
        PillButton(
          onClick = {
            dismiss()
            // a game that is not on yet is still only a channel.
            actions.watch(if (isOn) info.channel else station, info.lineup)
          },
          modifier = Modifier.fillMaxWidth().testTag("live-info-watch"),
          kind = if (isOn) PillKind.action else PillKind.secondary,
        ) {
          PlayActionLabel(stringResource(if (!isOn) R.string.live_watch_now else if (game == null) R.string.live_watch else R.string.live_watch_game))
        }
        station.current?.takeIf { !isOn && it.isAiring(now) && it.id != program.id }?.let { current ->
          Text(
            stringResource(R.string.live_watch_now_note, current.name, station.name, time.clock(current.end)),
            style = TypeRole.caption.style.copy(fontFeatureSettings = "tnum"),
            color = palette.glassMutedForeground,
            textAlign = TextAlign.Center,
          )
        }
      }
      program.overview?.let { Text(it, style = TypeRole.synopsis.style, color = palette.foreground) }
    }
  }
}

/** How far a game's art goes down, how much of that is only its end, where the text starts, and the drag handle's room. */
private val ART_HEIGHT = 248.dp
private val ART_FADE = 56.dp
private val HANDLE_HEIGHT = 24.dp
