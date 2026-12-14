package app.navigator.ui.ask

import android.text.format.Formatter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.ask.AskAvailability
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.NavigatorButton
import app.navigator.ui.components.NavigatorButtonStyle
import app.navigator.ui.components.NavigatorMark
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * What the overlay shows while Ask Navigator cannot answer yet, ported
 * from `AskUnavailableView`. Swift has only Apple's model to wait for;
 * Android adds the open model the person can download here, with its
 * progress and a way to stop.
 */
@Composable
internal fun AskAvailabilityCard(
  availability: AskAvailability,
  blurTarget: BlurTarget?,
  onDownload: () -> Unit,
  onCancelDownload: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  fun bytes(value: Long) = Formatter.formatShortFileSize(context, value.coerceAtLeast(0L))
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
    is AskAvailability.ModelNeeded -> AskNoticeCard(
      title = stringResource(R.string.ask_model_needed_title),
      message = stringResource(R.string.ask_model_privacy),
      detail = stringResource(R.string.ask_model_detail, availability.modelName, bytes(availability.bytes)),
      error = availability.error,
      blurTarget = blurTarget,
      modifier = modifier,
    ) {
      NavigatorButton(onClick = onDownload, modifier = Modifier.fillMaxWidth().testTag("ask-download-model")) {
        Text(stringResource(R.string.ask_download_model))
      }
    }
    is AskAvailability.ModelDownloading -> {
      val fraction = if (availability.totalBytes > 0) (availability.downloadedBytes.toFloat() / availability.totalBytes).coerceIn(0f, 1f) else 0f
      AskNoticeCard(
        title = stringResource(R.string.ask_downloading_title, availability.modelName),
        message = stringResource(R.string.ask_model_privacy),
        blurTarget = blurTarget,
        modifier = modifier,
      ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
          AskProgressTrack(fraction)
          Text(
            stringResource(R.string.ask_download_amount, bytes(availability.downloadedBytes), bytes(availability.totalBytes)),
            style = TypeRole.footnote.style.copy(fontFeatureSettings = "tnum"),
            color = NavigatorTheme.palette.mutedForeground,
          )
        }
        NavigatorButton(
          onClick = onCancelDownload,
          modifier = Modifier.fillMaxWidth().testTag("ask-cancel-download"),
          variant = NavigatorButtonStyle.Variant.secondary,
        ) {
          Text(stringResource(R.string.ask_cancel_download))
        }
      }
    }
    // the overlay shows the panel instead
    is AskAvailability.Available -> Unit
  }
}

/** The mark, a title, a short message and any actions, on the overlay's glass card. */
@Composable
private fun AskNoticeCard(
  title: String,
  message: String,
  blurTarget: BlurTarget?,
  modifier: Modifier = Modifier,
  detail: String? = null,
  error: String? = null,
  actions: (@Composable () -> Unit)? = null,
) {
  val palette = NavigatorTheme.palette
  val shape = RoundedCornerShape(AskMetrics.radius)
  Column(
    modifier
      .fillMaxWidth()
      .askGlass(shape, blurTarget)
      .askBlockTaps()
      .padding(AskMetrics.inset),
    verticalArrangement = Arrangement.spacedBy(Spacing.l),
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
      Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        NavigatorMark(size = 20.dp)
        Text(title, Modifier.semantics { heading() }, style = TypeRole.headline.style, color = palette.foreground)
      }
      detail?.let { Text(it, style = TypeRole.bodyMedium.style, color = palette.foreground) }
      Text(message, style = TypeRole.caption.style, color = palette.mutedForeground)
      error?.let {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = TypeRole.caption.style, color = palette.destructive)
      }
    }
    actions?.invoke()
  }
}

/** A thin download progress track that eases to each new amount. */
@Composable
private fun AskProgressTrack(fraction: Float) {
  val palette = NavigatorTheme.palette
  val shown by animateFloatAsState(fraction, if (NavigatorTheme.reduceMotion) Motion.layerDissolve() else Motion.select(), label = "download progress")
  Box(
    Modifier
      .fillMaxWidth()
      .height(4.dp)
      .background(palette.muted, CircleShape)
      .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) },
  ) {
    Box(Modifier.fillMaxHeight().fillMaxWidth(shown).background(palette.foreground, CircleShape))
  }
}

@Composable
private fun AvailabilityPreview(availability: AskAvailability, dark: Boolean = true) {
  NavigatorTheme(darkTheme = dark) {
    Box(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.m)) {
      AskAvailabilityCard(availability, blurTarget = null, onDownload = {}, onCancelDownload = {})
    }
  }
}

@Preview
@Composable
private fun AskPreparingPreview() = AvailabilityPreview(AskAvailability.Preparing)

@Preview
@Composable
private fun AskModelNeededPreview() = AvailabilityPreview(AskAvailability.ModelNeeded("Qwen3 0.6B", 614_000_000))

@Preview
@Composable
private fun AskModelNeededErrorPreview() =
  AvailabilityPreview(AskAvailability.ModelNeeded("Qwen3 0.6B", 614_000_000, error = "The download stopped. Check your connection and try again."), dark = false)

@Preview
@Composable
private fun AskModelDownloadingPreview() = AvailabilityPreview(AskAvailability.ModelDownloading("Qwen3 0.6B", 250_000_000, 614_000_000))

@Preview
@Composable
private fun AskCheckingPreview() = AvailabilityPreview(AskAvailability.Checking, dark = false)
