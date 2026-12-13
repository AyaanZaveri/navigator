package app.navigator.core

import java.time.Instant
import kotlin.math.max
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.mediaSegmentApi
import org.jellyfin.sdk.api.client.extensions.showApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaSegmentType

// Media segments, the next episode and the server's autoplay setting.
// Plan: apple/docs/skip-and-next-episode.md, section 2.

/** The IMDb, TMDB and TVDB IDs Jellyfin stores for an item. */
internal data class ProviderIDs(
  val imdb: String? = null,
  val tmdb: Int? = null,
  val tvdb: Int? = null,
) {
  val isEmpty: Boolean
    get() = imdb == null && tmdb == null && tvdb == null

  companion object {
    operator fun invoke(values: Map<String, String?>?): ProviderIDs {
      fun value(key: String): String? =
        values?.entries?.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value?.trim(::isSwiftWhitespace)

      fun number(key: String): Int? = value(key)?.toIntOrNull()?.takeIf { it > 0 }

      return ProviderIDs(
        imdb = value("Imdb")?.takeIf { it.isIMDbID },
        tmdb = number("Tmdb"),
        tvdb = number("Tvdb"),
      )
    }

    // CharacterSet.whitespaces: spaces and tabs, without line breaks.
    private fun isSwiftWhitespace(character: Char): Boolean =
      character == '\t' || Character.getType(character) == Character.SPACE_SEPARATOR.toInt()
  }
}

/**
 * Series provider IDs, kept for the app's lifetime. They rarely change,
 * and every episode of a show needs them.
 */
internal class SeriesProviderIDMemory {
  private val mutex = Mutex()
  private val cached = mutableMapOf<String, ProviderIDs>()

  suspend fun ids(seriesID: String, fetch: suspend () -> ProviderIDs): ProviderIDs {
    mutex.withLock { cached[seriesID] }?.let { return it }
    // like the swift actor, the lock is not held while the request runs.
    val ids = fetch()
    mutex.withLock { cached[seriesID] = ids }
    return ids
  }
}

// MARK: Segments

/**
 * The item's media segments from `/MediaSegments/{itemId}`, as skip
 * segments. Intro Skipper, Chapter Segments and the TheIntroDB plugin
 * write here. Unknown segments are dropped.
 */
public suspend fun JellyfinService.jellyfinSegments(itemID: String): List<SkipSegment> {
  val result = client.mediaSegmentApi.getItemSegments(itemId = itemID.jellyfinUUID()).content
  return JellyfinService.skipSegments(result.items)
}

internal fun JellyfinService.Companion.skipSegments(segments: List<MediaSegmentDto>): List<SkipSegment> =
  segments.mapNotNull { dto ->
    val kind = skipKind(dto.type) ?: return@mapNotNull null
    val start = max(0L, dto.startTicks).toDouble() / PlaybackTicks.perSecond.toDouble()
    val end = dto.endTicks.toDouble() / PlaybackTicks.perSecond.toDouble()
    if (end <= start) return@mapNotNull null
    SkipSegment(kind = kind, start = start, end = end, source = SkipSegment.Source.jellyfin, trust = SkipSegment.Trust.exact)
  }.sortedWith(compareBy({ it.start }, { it.end }))

internal fun JellyfinService.Companion.skipKind(type: MediaSegmentType?): SkipSegment.Kind? = when (type) {
  MediaSegmentType.INTRO -> SkipSegment.Kind.intro
  MediaSegmentType.RECAP -> SkipSegment.Kind.recap
  MediaSegmentType.OUTRO -> SkipSegment.Kind.credits
  MediaSegmentType.PREVIEW -> SkipSegment.Kind.preview
  MediaSegmentType.COMMERCIAL -> SkipSegment.Kind.commercial
  MediaSegmentType.UNKNOWN, null -> null
}

// MARK: Next episode

/**
 * The episode after `item` in the server's order, across seasons and
 * specials. Skips episodes that have no file or have not aired. Nil at
 * the end of the series, or when `item` is not an episode.
 *
 * `/Shows/NextUp` is not used: it returns the current episode until it
 * passes 90 %.
 */
public suspend fun JellyfinService.nextEpisode(item: MediaItem): MediaItem? {
  if (item.kind != MediaKind.episode) return null
  val seriesID = item.seriesID ?: return null
  val result = client.showApi.getEpisodes(
    seriesId = seriesID.jellyfinUUID(),
    userId = session.userID.jellyfinUUID(),
    fields = JellyfinService.listFields + ItemFields.MEDIA_SOURCE_COUNT,
    isMissing = false,
    startItemId = item.id.jellyfinUUID(),
    limit = 6,
    enableUserData = true,
  ).content
  return JellyfinService.followingEpisode(result.items, currentID = item.id)?.let { JellyfinService.mediaItem(it) }
}

/**
 * The first playable, aired episode after `currentID` in a list that
 * starts at the current episode.
 */
internal fun JellyfinService.Companion.followingEpisode(
  items: List<BaseItemDto>,
  currentID: String,
  now: Instant = Instant.now(),
): BaseItemDto? {
  // the kotlin sdk types ids as UUID, so compare parsed ids rather than strings.
  val current = currentID.jellyfinUUIDOrNull()
  val found = items.indexOfFirst { it.id == current }
  val start = if (found >= 0) found + 1 else 0
  return items.drop(start).firstOrNull { dto ->
    dto.id != current &&
      dto.type == BaseItemKind.EPISODE &&
      dto.locationType != LocationType.VIRTUAL &&
      dto.isPlaceHolder != true &&
      // The server leaves the count out when it is 1.
      (dto.mediaSourceCount ?: 1) > 0 &&
      !(dto.premiereDate?.let { it.jellyfinInstant().isAfter(now) } ?: false)
  }
}

// MARK: Autoplay

/**
 * The server's "Play next episode automatically" setting for the
 * signed-in user. Jellyfin turns it on by default.
 */
public suspend fun JellyfinService.nextEpisodeAutoplay(): Boolean {
  val user = client.userApi.getCurrentUser().content
  return user.configuration?.enableNextEpisodeAutoPlay ?: true
}

/**
 * Saves the autoplay setting on the server. It reads the user's
 * configuration first and changes only this field.
 */
public suspend fun JellyfinService.setNextEpisodeAutoplay(enabled: Boolean) {
  updateUserConfiguration { configuration -> configuration.copy(enableNextEpisodeAutoPlay = enabled) }
}

// MARK: Online lookups

/**
 * What online skip providers need for this item: the show's IMDb, TMDB
 * and TVDB IDs with the season, episode and the episode's own TVDB ID,
 * or a movie's own IDs. Nil when the server has no IDs or the request
 * fails. Series IDs are kept in memory.
 */
public suspend fun JellyfinService.skipTimingQuery(item: MediaItem, durationSeconds: Double): SkipTimingQuery? {
  if (!durationSeconds.isFinite() || durationSeconds <= 0) return null
  val userID = session.userID.jellyfinUUID()
  return when (item.kind) {
    MediaKind.movie -> {
      val dto = runCatchingCancellable {
        client.libraryApi.getItem(itemId = item.id.jellyfinUUID(), userId = userID).content
      }.getOrNull() ?: return null
      JellyfinService.skipTimingQuery(
        kind = SkipTimingQuery.Kind.movie,
        ids = ProviderIDs(dto.providerIds),
        durationSeconds = durationSeconds,
      )
    }
    MediaKind.episode -> {
      val seriesID = item.seriesID ?: return null
      val (episode, series) = coroutineScope {
        val episodeRequest = async {
          runCatchingCancellable { client.libraryApi.getItem(itemId = item.id.jellyfinUUID(), userId = userID).content }
            .getOrNull()
        }
        val seriesRequest = async {
          runCatchingCancellable {
            seriesProviderIDMemory.ids(seriesID = seriesID) {
              ProviderIDs(client.libraryApi.getItem(itemId = seriesID.jellyfinUUID(), userId = userID).content.providerIds)
            }
          }.getOrNull()
        }
        episodeRequest.await() to seriesRequest.await()
      }
      if (series == null) return null
      JellyfinService.skipTimingQuery(
        kind = SkipTimingQuery.Kind.episode,
        ids = series,
        episodeIDs = ProviderIDs(episode?.providerIds),
        season = item.seasonNumber ?: episode?.parentIndexNumber,
        episode = item.episodeNumber ?: episode?.indexNumber,
        durationSeconds = durationSeconds,
      )
    }
    MediaKind.series -> null
  }
}

internal fun JellyfinService.Companion.skipTimingQuery(
  kind: SkipTimingQuery.Kind,
  ids: ProviderIDs,
  episodeIDs: ProviderIDs? = null,
  season: Int? = null,
  episode: Int? = null,
  durationSeconds: Double,
): SkipTimingQuery? {
  if (ids.isEmpty || !durationSeconds.isFinite() || durationSeconds <= 0) return null
  return when (kind) {
    SkipTimingQuery.Kind.movie -> SkipTimingQuery(
      kind = SkipTimingQuery.Kind.movie,
      imdbID = ids.imdb,
      tmdbID = ids.tmdb,
      tvdbID = ids.tvdb,
      durationSeconds = durationSeconds,
    )
    SkipTimingQuery.Kind.episode -> {
      if (season == null || season < 0 || episode == null || episode < 1) return null
      SkipTimingQuery(
        kind = SkipTimingQuery.Kind.episode,
        imdbID = ids.imdb,
        tmdbID = ids.tmdb,
        tvdbID = ids.tvdb,
        tvdbEpisodeID = episodeIDs?.tvdb,
        season = season,
        episode = episode,
        durationSeconds = durationSeconds,
      )
    }
  }
}
