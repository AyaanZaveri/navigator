package app.navigator.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.LiveChannel
import app.navigator.core.LiveProgram
import app.navigator.ui.components.FloatingSheet
import app.navigator.ui.components.FloatingSheetDefaults
import app.navigator.ui.components.LocalSheetDismiss
import app.navigator.ui.components.PillButton
import app.navigator.ui.components.PlayActionLabel
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/** A program the viewer asked about, with its channel. */
@Immutable
data class LiveProgramInfo(val channel: LiveChannel, val program: LiveProgram, val lineup: List<LiveChannel>)

/** About one program: when it airs, what it is, and its channel. */
@Composable
fun LiveProgramSheet(info: LiveProgramInfo, actions: LiveChannelActions, onDismiss: () -> Unit) {
  val palette = NavigatorTheme.palette
  val time = rememberLiveTime()
  val program = info.program
  FloatingSheet(onDismissRequest = onDismiss, paneTitle = program.name, modifier = Modifier.testTag("live-info")) {
    val dismiss = LocalSheetDismiss.current ?: onDismiss
    Column(
      Modifier
        .weight(1f, fill = false)
        .verticalScroll(rememberScrollState())
        .padding(horizontal = Spacing.xl)
        .padding(top = Spacing.s, bottom = FloatingSheetDefaults.ContentBottomPadding),
      verticalArrangement = Arrangement.spacedBy(Spacing.xl),
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        val logo = @Composable { LiveChannelLogo(info.channel, DpSize(72.dp, 48.dp)) }
        // two lines are as high as the logo for every program. the title has its own full width below,
        // since beside the logo a long one left the space under it empty.
        val airing = @Composable {
          // the line heights space the pair. the name is the description's size, not smaller than it.
          Column {
            Text(info.channel.name, style = TypeRole.bodyMedium.style, color = palette.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
              "${time.day(program.start)}, ${time.range(program)}",
              style = TypeRole.caption.style.copy(fontFeatureSettings = "tnum"),
              // quieter than the name, as on a channel card. in one color the two lines looked like one style gone wrong.
              color = palette.glassMutedForeground,
            )
          }
        }
        // beside the logo, very large text would break in the middle of words.
        if (LocalDensity.current.fontScale >= 1.6f) {
          logo()
          airing()
        } else {
          Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            logo()
            airing()
          }
        }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
          Text(program.name, Modifier.semantics { heading() }, style = TypeRole.sheetHeading.style, color = palette.foreground)
          program.episodeTitle?.let { Text(it, style = TypeRole.bodyMedium.style, color = palette.foreground) }
        }
      }
      PillButton(
        onClick = {
          dismiss()
          actions.watch(info.channel, info.lineup)
        },
        modifier = Modifier.fillMaxWidth().testTag("live-info-watch"),
      ) {
        // the channel, not the program: a later program is not on yet.
        PlayActionLabel(stringResource(R.string.live_watch))
      }
      program.overview?.let { Text(it, style = TypeRole.synopsis.style, color = palette.foreground) }
    }
  }
}
