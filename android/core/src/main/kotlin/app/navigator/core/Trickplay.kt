package app.navigator.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlinx.serialization.Serializable
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.model.api.TrickplayInfoDto

/**
 * Jellyfin 10.9+ trickplay metadata for one media source at one thumbnail
 * width. Each JPEG tile sheet packs [tileWidth] by [tileHeight] frames.
 */
@Serializable
public data class TrickplayInfo(
  val width: Int,
  val height: Int,
  val tileWidth: Int,
  val tileHeight: Int,
  val thumbnailCount: Int,
  /** Milliseconds between consecutive thumbnails. */
  val intervalMs: Int,
  val bandwidth: Int = 0,
) {
  /** Number of thumbnails packed into one tile sheet. */
  public val tilesPerSheet: Int get() = tileWidth * tileHeight

  /** Total number of tile sheets for this media source. */
  public val sheetCount: Int
    get() = if (isValid) (thumbnailCount + tilesPerSheet - 1) / tilesPerSheet else 0

  /** True when every grid and timing dimension is positive. */
  public val isValid: Boolean
    get() = width > 0 && height > 0 && tileWidth > 0 && tileHeight > 0 && thumbnailCount > 0 && intervalMs > 0

  /**
   * Maps a playback position in seconds to its tile sheet index, cell
   * coordinates and pixel rect inside the sheet JPEG. Returns null when
   * metadata is invalid or [positionSeconds] is non-finite.
   */
  public fun tileAt(positionSeconds: Double): TrickplayTile? {
    if (!isValid || !positionSeconds.isFinite()) return null
    val positionMs = max(0.0, positionSeconds * 1000.0)
    val rawIndex = floor(positionMs / intervalMs.toDouble()).toLong()
    val index = rawIndex.coerceIn(0L, (thumbnailCount - 1).toLong()).toInt()
    val perSheet = tilesPerSheet
    val sheetIndex = index / perSheet
    val cell = index % perSheet
    val column = cell % tileWidth
    val row = cell / tileWidth
    val left = column * width
    val top = row * height
    val startSeconds = (index.toLong() * intervalMs.toLong()) / 1000.0
    val endSeconds = ((index + 1).toLong() * intervalMs.toLong()) / 1000.0
    return TrickplayTile(
      index = index,
      sheetIndex = sheetIndex,
      column = column,
      row = row,
      left = left,
      top = top,
      right = left + width,
      bottom = top + height,
      startSeconds = startSeconds,
      endSeconds = endSeconds,
    )
  }

  /** Sheet index for [positionSeconds], or null when invalid. */
  public fun sheetIndexAt(positionSeconds: Double): Int? = tileAt(positionSeconds)?.sheetIndex
}

/** One thumbnail cell inside a Jellyfin trickplay tile sheet. */
public data class TrickplayTile(
  val index: Int,
  val sheetIndex: Int,
  val column: Int,
  val row: Int,
  val left: Int,
  val top: Int,
  val right: Int,
  val bottom: Int,
  val startSeconds: Double,
  val endSeconds: Double,
)

/** Trickplay selection and parsing helpers. */
public object Trickplay {
  /** Preferred thumbnail width in pixels, matching the scrub preview envelope. */
  public const val DEFAULT_PREFERRED_WIDTH: Int = 320

  /**
   * Picks the valid entry whose width is closest to [preferredWidth],
   * breaking ties in favor of the wider thumbnail.
   */
  public fun chooseWidth(
    variants: Collection<TrickplayInfo>,
    preferredWidth: Int = DEFAULT_PREFERRED_WIDTH,
  ): TrickplayInfo? {
    val valid = variants.filter { it.isValid }
    if (valid.isEmpty()) return null
    return valid.minWith(
      compareBy<TrickplayInfo> { abs(it.width - preferredWidth) }
        .thenByDescending { it.width },
    )
  }

  /**
   * Extracts the best [TrickplayInfo] for [mediaSourceID] from Jellyfin's
   * `BaseItemDto.trickplay` map (`mediaSourceId -> width -> TrickplayInfoDto`).
   */
  public fun select(
    raw: Map<String, Map<String, TrickplayInfoDto>?>?,
    mediaSourceID: String,
    preferredWidth: Int = DEFAULT_PREFERRED_WIDTH,
  ): TrickplayInfo? {
    if (raw.isNullOrEmpty() || mediaSourceID.isEmpty()) return null
    val normalizedTarget = normalizeId(mediaSourceID)
    val byWidth = raw[mediaSourceID]
      ?: raw.entries.firstOrNull { normalizeId(it.key) == normalizedTarget }?.value
      ?: return null
    val parsed = byWidth.values.map { dto ->
      TrickplayInfo(
        width = dto.width,
        height = dto.height,
        tileWidth = dto.tileWidth,
        tileHeight = dto.tileHeight,
        thumbnailCount = dto.thumbnailCount,
        intervalMs = dto.interval,
        bandwidth = dto.bandwidth,
      )
    }
    return chooseWidth(parsed, preferredWidth)
  }

  private fun normalizeId(id: String): String = id.replace("-", "").lowercase()
}

/**
 * Fetches trickplay info for [itemID] and [mediaSourceID], choosing the width
 * closest to [preferredWidth]. Returns null when the server has none.
 */
public suspend fun JellyfinService.trickplayInfo(
  itemID: String,
  mediaSourceID: String,
  preferredWidth: Int = Trickplay.DEFAULT_PREFERRED_WIDTH,
): TrickplayInfo? {
  val detail = runCatchingCancellable {
    client.libraryApi.getItem(itemId = itemID.jellyfinUUID(), userId = session.userID.jellyfinUUID()).content
  }.getOrNull() ?: return null
  return Trickplay.select(detail.trickplay, mediaSourceID = mediaSourceID, preferredWidth = preferredWidth)
}

/**
 * URL for one trickplay tile sheet JPEG:
 * `/Videos/{itemID}/Trickplay/{width}/{sheetIndex}.jpg?MediaSourceId={mediaSourceID}`.
 * Requests carry the same `Authorization` header as other server media requests.
 */
public fun JellyfinService.trickplayTileURL(
  itemID: String,
  mediaSourceID: String,
  width: Int,
  sheetIndex: Int,
): String? = JellyfinService.trickplayTileURL(
  server = session.server,
  itemID = itemID,
  mediaSourceID = mediaSourceID,
  width = width,
  sheetIndex = sheetIndex,
)

public fun JellyfinService.Companion.trickplayTileURL(
  server: String,
  itemID: String,
  mediaSourceID: String,
  width: Int,
  sheetIndex: Int,
): String? {
  if (itemID.isBlank() || mediaSourceID.isBlank() || width <= 0 || sheetIndex < 0) return null
  return jellyfinURL(
    server,
    "Videos/$itemID/Trickplay/$width/$sheetIndex.jpg",
    listOf("MediaSourceId" to mediaSourceID),
  )
}
