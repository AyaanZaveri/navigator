package app.navigator.core

import java.time.Instant
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.Serializable
import org.jellyfin.sdk.api.client.extensions.showApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.UserItemDataDto

@Serializable
public data class EpisodeCoordinates private constructor(
  val season: Int,
  val episode: Int,
) : Comparable<EpisodeCoordinates> {
  val code: String
    get() = "S$season • E$episode"

  override fun compareTo(other: EpisodeCoordinates): Int =
    compareValuesBy(this, other, { it.season }, { it.episode })

  public companion object {
    /** Nil unless the season is 0...10000 and the episode 1...10000, like the failable Swift init. */
    // the constructor is private, so `EpisodeCoordinates(season, episode)` outside this class
    // resolves here and returns null for bad numbers.
    public operator fun invoke(season: Int, episode: Int): EpisodeCoordinates? {
      if (season !in 0..10_000 || episode !in 1..10_000) return null
      return EpisodeCoordinates(season = season, episode = episode)
    }
  }
}

@Serializable
public data class TimeLeftLabel(
  val label: String,
  val spoken: String,
) {
  public companion object {
    public operator fun invoke(seconds: Double): TimeLeftLabel {
      val minutes = if (seconds.isFinite()) max(0.0, ceil(seconds / 60)) else 0.0
      // Int(exactly:) gives up on values an Int cannot hold; those read as zero.
      val total = if (minutes <= Int.MAX_VALUE.toDouble()) minutes.toInt() else 0
      val hours = total / 60
      val remainder = total % 60
      val showMinutes = remainder != 0 || hours == 0
      val compact = listOf(if (hours > 0) "${hours}h" else null, if (showMinutes) "${remainder}m" else null)
      val expanded = listOf(
        if (hours > 0) "$hours hour${if (hours == 1) "" else "s"}" else null,
        if (showMinutes) "$remainder minute${if (remainder == 1) "" else "s"}" else null,
      )
      return TimeLeftLabel(
        label = compact.filterNotNull().joinToString(" ") + " left",
        spoken = expanded.filterNotNull().joinToString(" ") + " left",
      )
    }
  }
}

@Serializable
public data class LibraryUserData(
  val isPlayed: Boolean,
  val isFavorite: Boolean,
  val likes: Boolean?,
  val playCount: Int?,
  val unplayedCount: Int?,
  val positionSeconds: Double,
  val progress: Double?,
  @Serializable(with = JellyfinInstantSerializer::class)
  val lastPlayed: Instant?,
) {
  internal constructor(user: UserItemDataDto?) : this(
    isPlayed = user?.played == true,
    isFavorite = user?.isFavorite == true,
    likes = user?.likes,
    playCount = user?.playCount,
    unplayedCount = user?.unplayedItemCount,
    positionSeconds = secondsFromTicks(user?.playbackPositionTicks),
    progress = user?.playedPercentage?.let { min(1.0, max(0.0, it / 100)) },
    lastPlayed = user?.lastPlayedDate?.jellyfinInstant(),
  )
}

@Serializable
public data class SeriesSeason private constructor(
  val id: String,
  val number: Int,
  val name: String,
  val episodeCount: Int?,
  val poster: ImageRef? = null,
  val userData: LibraryUserData? = null,
) {
  public companion object {
    // public so the downloaded title page can list only its saved seasons
    // the constructor is private, so calls resolve here and a blank name gets the default.
    public operator fun invoke(
      id: String,
      number: Int,
      name: String?,
      episodeCount: Int?,
      poster: ImageRef? = null,
      userData: LibraryUserData? = null,
    ): SeriesSeason = SeriesSeason(
      id = id,
      number = number,
      name = name?.nonBlank ?: (if (number == 0) "Specials" else "Season $number"),
      episodeCount = episodeCount,
      poster = poster,
      userData = userData,
    )
  }
}

@Serializable
public data class SeriesEpisode(
  val item: MediaItem,
  val coordinates: EpisodeCoordinates,
  val lastEpisodeNumber: Int,
  val image: ImageRef?,
  @Serializable(with = JellyfinInstantSerializer::class)
  val releaseDate: Instant?,
  val userData: LibraryUserData,
  val durationSeconds: Double,
  val isPlayable: Boolean,
) {
  val id: String
    get() = item.id

  val timeLeft: TimeLeftLabel?
    get() {
      if (durationSeconds <= 0 || userData.positionSeconds <= 0) return null
      return TimeLeftLabel(seconds = durationSeconds - userData.positionSeconds)
    }

  public companion object {
    internal operator fun invoke(dto: BaseItemDto): SeriesEpisode? {
      if (dto.type != BaseItemKind.EPISODE) return null
      val item = JellyfinService.mediaItem(dto) ?: return null
      val coordinates = dto.episodeCoordinates ?: return null
      return SeriesEpisode(
        item = item,
        coordinates = coordinates,
        lastEpisodeNumber = max(coordinates.episode, dto.indexNumberEnd ?: coordinates.episode),
        image = dto.imageTags?.get(ImageType.PRIMARY)?.let { ImageRef(itemID = item.id, kind = ImageRef.Kind.primary, tag = it) },
        releaseDate = dto.premiereDate?.jellyfinInstant(),
        userData = LibraryUserData(dto.userData),
        durationSeconds = secondsFromTicks(dto.runTimeTicks),
        isPlayable = dto.locationType != LocationType.VIRTUAL,
      )
    }
  }
}

internal fun secondsFromTicks(ticks: Long?): Double = max(0L, ticks ?: 0L).toDouble() / 10_000_000

internal val BaseItemDto.episodeCoordinates: EpisodeCoordinates?
  get() {
    val season = parentIndexNumber ?: return null
    val episode = indexNumber ?: return null
    return EpisodeCoordinates(season = season, episode = episode)
  }

public suspend fun JellyfinService.loadSeasons(seriesID: String): List<SeriesSeason> {
  val result = client.showApi.getSeasons(
    seriesId = seriesID.jellyfinUUID(),
    userId = session.userID.jellyfinUUID(),
    enableUserData = true,
    fields = listOf(ItemFields.CHILD_COUNT),
  ).content
  return JellyfinService.seasons(result.items)
}

public suspend fun JellyfinService.loadEpisodes(seriesID: String, season: Int? = null): List<SeriesEpisode> {
  val result = client.showApi.getEpisodes(
    seriesId = seriesID.jellyfinUUID(),
    userId = session.userID.jellyfinUUID(),
    season = season,
    enableUserData = true,
    fields = JellyfinService.listFields,
  ).content
  return JellyfinService.episodes(result.items, season = season)
}

public suspend fun JellyfinService.loadEpisode(seriesID: String, coordinates: EpisodeCoordinates): SeriesEpisode? =
  loadEpisodes(seriesID = seriesID, season = coordinates.season).firstOrNull {
    it.coordinates.episode <= coordinates.episode && coordinates.episode <= it.lastEpisodeNumber && it.isPlayable
  }

public suspend fun JellyfinService.loadNextUpEpisode(seriesID: String): SeriesEpisode? =
  loadNextUpItems(seriesID = seriesID, limit = 1).mapNotNull { SeriesEpisode(it) }.firstOrNull { it.isPlayable }

/**
 * Resuming a special never changes the default season. Explicit
 * navigation can still select a special.
 */
public fun JellyfinService.Companion.selectedSeason(
  seasons: List<SeriesSeason>,
  chosen: Int? = null,
  resume: EpisodeCoordinates? = null,
): Int {
  if (chosen != null) return chosen
  if (resume != null && resume.season > 0 && seasons.any { it.number == resume.season }) return resume.season
  return seasons.firstOrNull { it.number > 0 }?.number ?: seasons.firstOrNull()?.number ?: 1
}

/** The season after [season], which the title page loads ahead. Null after the last one. */
public fun JellyfinService.Companion.nextSeason(seasons: List<SeriesSeason>, after: Int): Int? =
  seasons.filter { it.number > after && it.episodeCount != 0 }.minOfOrNull { it.number }

public fun JellyfinService.Companion.selectedEpisode(
  episodes: List<SeriesEpisode>,
  season: Int,
  requested: EpisodeCoordinates? = null,
): EpisodeCoordinates? {
  if (requested != null && requested.season == season) return requested
  return episodes.firstOrNull { it.coordinates.season == season }?.coordinates
}

/** The requested episode's file, or the first episode of the play season. */
public fun JellyfinService.Companion.playEpisode(
  episodes: List<SeriesEpisode>,
  season: Int,
  requested: EpisodeCoordinates? = null,
): SeriesEpisode? {
  val target = selectedEpisode(episodes, season, requested) ?: return null
  return episodes.firstOrNull { it.coordinates.episode <= target.episode && target.episode <= it.lastEpisodeNumber }
    ?: episodes.firstOrNull()
}

internal suspend fun JellyfinService.loadNextUpItems(seriesID: String? = null, limit: Int = 24): List<BaseItemDto> =
  client.showApi.getNextUp(
    userId = session.userID.jellyfinUUID(),
    limit = limit,
    fields = JellyfinService.listFields,
    seriesId = seriesID?.jellyfinUUID(),
    enableUserData = true,
    enableTotalRecordCount = false,
    enableResumable = seriesID != null,
  ).content.items

internal fun JellyfinService.Companion.seasons(items: List<BaseItemDto>): List<SeriesSeason> =
  items.mapNotNull { dto ->
    if (dto.type != BaseItemKind.SEASON) return@mapNotNull null
    val id = dto.id.jellyfinId()
    val number = dto.indexNumber ?: return@mapNotNull null
    if (number !in 0..10_000) return@mapNotNull null
    val poster = dto.imageTags?.get(ImageType.PRIMARY)?.let { ImageRef(itemID = id, kind = ImageRef.Kind.primary, tag = it) }
    SeriesSeason(
      id = id,
      number = number,
      name = dto.name,
      episodeCount = dto.episodeCount ?: dto.childCount,
      poster = poster,
      userData = LibraryUserData(dto.userData),
    )
  }.sortedBy { it.number }

internal fun JellyfinService.Companion.episodes(items: List<BaseItemDto>, season: Int?): List<SeriesEpisode> =
  unique(items.mapNotNull { SeriesEpisode(it) }.filter { season == null || it.coordinates.season == season }) { it.id }
    .sortedBy { it.coordinates }
