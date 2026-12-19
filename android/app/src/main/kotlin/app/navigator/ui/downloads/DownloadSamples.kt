package app.navigator.ui.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import app.navigator.core.DownloadAccount
import app.navigator.core.DownloadRecord
import app.navigator.core.DownloadState
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.NavigatorJson
import app.navigator.core.SVGPath
import app.navigator.ui.components.toComposePath
import app.navigator.ui.theme.ControlMetrics
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Sample records for previews and tests. Records come from a plan or the
 * manifest in `:core`, so a sample is a manifest entry decoded the same way.
 */
internal object DownloadSamples {
  val account = DownloadAccount(server = "https://preview.invalid", userID = "preview")

  fun record(
    item: MediaItem,
    state: DownloadState = DownloadState.ready,
    expectedBytes: Long? = 2_000_000_000,
    receivedBytes: Long = if (state == DownloadState.ready) expectedBytes ?: 0 else 0,
    bytesPerSecond: Double = 0.0,
    durationSeconds: Double? = 2_700.0,
    positionSeconds: Double = 0.0,
    isPlayed: Boolean = false,
    createdAt: Instant = Instant.parse("2026-12-01T12:00:00Z"),
    mediaSourceID: String = item.id,
    account: DownloadAccount = this.account,
    id: String = UUID.nameUUIDFromBytes("${item.id}/$mediaSourceID".toByteArray()).toString(),
  ): DownloadRecord {
    val json = buildJsonObject {
      put("id", id)
      put("account", NavigatorJson.encodeToJsonElement(DownloadAccount.serializer(), account))
      put("item", NavigatorJson.encodeToJsonElement(MediaItem.serializer(), item))
      put("mediaSourceID", mediaSourceID)
      put("container", "mkv")
      expectedBytes?.let { put("expectedBytes", it) }
      put("receivedBytes", receivedBytes)
      put("bytesPerSecond", bytesPerSecond)
      put("state", JsonPrimitive(state.rawValue))
      durationSeconds?.let { put("durationSeconds", it) }
      put("positionSeconds", positionSeconds)
      put("isPlayed", isPlayed)
      put("createdAt", createdAt.toString())
    }
    return NavigatorJson.decodeFromJsonElement(DownloadRecord.serializer(), json)
  }

  fun movie(id: String, name: String, year: Int, genre: String) =
    MediaItem(id = id, kind = MediaKind.movie, name = name, year = year, genres = listOf(genre), overview = "A crew follows a signal into the old shipping lanes.")

  fun episode(series: String, seriesName: String, season: Int, number: Int, name: String) = MediaItem(
    id = "$series-$season-$number",
    kind = MediaKind.episode,
    name = name,
    genres = listOf("Drama"),
    seriesID = series,
    seriesName = seriesName,
    seasonNumber = season,
    episodeNumber = number,
  )

  fun records(): List<DownloadRecord> = listOf(
    record(movie("dune", "Dune: Part Two", 2024, "Science Fiction"), createdAt = Instant.parse("2026-12-03T12:00:00Z")),
    record(
      movie("arrival", "Arrival", 2016, "Drama"),
      state = DownloadState.transferring,
      receivedBytes = 840_000_000,
      bytesPerSecond = 12_400_000.0,
      createdAt = Instant.parse("2026-12-04T12:00:00Z"),
    ),
    record(episode("severance", "Severance", 1, 1, "Good News About Hell"), positionSeconds = 1_200.0),
    record(episode("severance", "Severance", 1, 2, "Half Loop")),
    record(episode("severance", "Severance", 1, 3, "In Perpetuity"), state = DownloadState.paused, receivedBytes = 700_000_000),
    record(movie("heat", "Heat", 1995, "Crime"), state = DownloadState.failed, createdAt = Instant.parse("2026-11-20T12:00:00Z")),
  )

  fun titles(): List<DownloadTitle> = DownloadTitle.titles(records())
}

/**
 * Lucide `trash-2`, for Remove. `:core`'s icon set has no bin, and the
 * geometry is short enough to keep here.
 */
@Composable
internal fun TrashIcon(modifier: Modifier = Modifier, size: Dp = ControlMetrics.iconSize, tint: Color = LocalContentColor.current) {
  Canvas(modifier.size(size).clearAndSetSemantics { }) {
    val scale = minOf(this.size.width, this.size.height) / 24f
    translate(left = (this.size.width - 24f * scale) / 2f, top = (this.size.height - 24f * scale) / 2f) {
      scale(scale, pivot = Offset.Zero) {
        drawPath(TrashPath.path, tint, style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
      }
    }
  }
}

private object TrashPath {
  val path = SVGPath.parse("M3 6h18M19 6v14c0 1-1 2-2 2H7c-1 0-2-1-2-2V6M8 6V4c0-1 1-2 2-2h4c1 0 2 1 2 2v2M10 11v6M14 11v6").toComposePath()
}
