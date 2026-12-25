package app.navigator.ui.ask

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.ask.AskAvailability
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.NavigatorMark
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

// parity: ask.availability
/**
 * What the overlay shows while Ask Navigator cannot answer yet, ported
 * from `AskUnavailableView`: Swift waits for Apple's model, Android for
 * Gemini Nano.
 */
@Composable
internal fun AskAvailabilityCard(
  availability: AskAvailability,
  blurTarget: BlurTarget?,
  modifier: Modifier = Modifier,
) {
  when (availability) {
    AskAvailability.Checking -> AskNoticeCard(
      title = stringResource(R.string.ask_checking_title),
      message = stringResource(R.string.ask_checking_message),
      blurTarget = blurTarget,
      modifier = modifier,
    )
    AskAvailability.Preparing -> AskNoticeCard(
      title = stringResource(R.string.ask_preparing_title),
      message = stringResource(R.string.ask_preparing_message),
      blurTarget = blurTarget,
      modifier = modifier,
    )
    AskAvailability.Unsupported -> AskNoticeCard(
      title = stringResource(R.string.ask_unsupported_title),
      message = stringResource(R.string.ask_unsupported_message),
      blurTarget = blurTarget,
      modifier = modifier,
    )
    // the overlay shows the panel instead
    AskAvailability.Available -> Unit
  }
}

/** The mark, a title and a short message, on the overlay's glass card. */
@Composable
private fun AskNoticeCard(
  title: String,
  message: String,
  blurTarget: BlurTarget?,
  modifier: Modifier = Modifier,
) {
  val palette = NavigatorTheme.palette
  val shape = RoundedCornerShape(AskMetrics.radius)
  Column(
    modifier
      .fillMaxWidth()
      .askGlass(shape, blurTarget)
      .askBlockTaps()
      .padding(AskMetrics.inset),
    verticalArrangement = Arrangement.spacedBy(Spacing.s),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
      NavigatorMark(size = 20.dp)
      Text(title, Modifier.semantics { heading() }, style = TypeRole.headline.style, color = palette.foreground)
    }
    Text(message, style = TypeRole.caption.style, color = palette.glassMutedForeground)
  }
}

@Composable
private fun AvailabilityPreview(availability: AskAvailability, dark: Boolean = true) {
  NavigatorTheme(darkTheme = dark) {
    Box(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.m)) {
      AskAvailabilityCard(availability, blurTarget = null)
    }
  }
}

@Preview
@Composable
private fun AskPreparingPreview() = AvailabilityPreview(AskAvailability.Preparing)

@Preview
@Composable
private fun AskUnsupportedPreview() = AvailabilityPreview(AskAvailability.Unsupported, dark = false)

@Preview
@Composable
private fun AskCheckingPreview() = AvailabilityPreview(AskAvailability.Checking, dark = false)
