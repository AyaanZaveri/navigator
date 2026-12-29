package app.navigator.core

import java.time.Instant

/**
 * Where a movie or episode stopped, as the server will record it. Pages
 * draw it the moment the player closes, before the server's copy loads.
 */
public data class WatchProgress(
  val itemID: String,
  val positionSeconds: Double,
  val durationSeconds: Double,
  /** Counts as watched, so nothing is left to resume. */
  val played: Boolean,
) {
  public companion object {
    // jellyfin drops a resume point under 5% unless its owner changes that, and some servers keep every one.
    private const val MINIMUM_RATIO = 0.05

    /**
     * The progress after the player stopped at [position], or null when only
     * the server knows what it keeps. [markedPlayed] says the player also
     * marks the title played.
     */
    public fun stopped(
      itemID: String,
      position: Double,
      duration: Double,
      ended: Boolean = false,
      markedPlayed: Boolean = false,
    ): WatchProgress? {
      if (!duration.isFinite() || duration <= 0 || !position.isFinite() || position <= 0) return null
      val played = ended || markedPlayed || SkipSegmentPlan.completesItem(position = position, duration = duration)
      if (!played && position < duration * MINIMUM_RATIO) return null
      return WatchProgress(itemID, positionSeconds = if (played) 0.0 else position, durationSeconds = duration, played = played)
    }
  }
}

public fun LibraryUserData.applying(progress: WatchProgress): LibraryUserData = copy(
  isPlayed = isPlayed || progress.played,
  positionSeconds = progress.positionSeconds,
  progress = if (progress.played) null else progress.positionSeconds / progress.durationSeconds,
  lastPlayed = Instant.now(),
)

/** A show's episodes after one of them stopped, and the episode to continue with. */
public data class EpisodeProgress(
  val episodesBySeason: Map<Int, List<SeriesEpisode>>,
  /** The stopped episode, or the one after it when it was finished. Null when that one is not loaded or not out yet. */
  val next: SeriesEpisode?,
)

/** Null when none of the loaded episodes is the one that stopped. */
public fun WatchProgress.applyingTo(
  episodesBySeason: Map<Int, List<SeriesEpisode>>,
  seasons: List<SeriesSeason>,
  now: Instant = Instant.now(),
): EpisodeProgress? {
  val (season, episodes) = episodesBySeason.entries.firstOrNull { (_, list) -> list.any { it.id == itemID } } ?: return null
  val stopped = episodes.first { it.id == itemID }.let { it.copy(userData = it.userData.applying(this)) }
  val updated = episodesBySeason + (season to episodes.map { if (it.id == itemID) stopped else it })
  if (!played) return EpisodeProgress(updated, stopped)
  val later = episodes.filter { it.coordinates.episode > stopped.lastEpisodeNumber }
    .ifEmpty { JellyfinService.nextSeason(seasons, after = season)?.let(episodesBySeason::get).orEmpty() }
  val next = later.minByOrNull { it.coordinates }?.takeIf { it.isPlayable && it.releaseDate?.isAfter(now) != true }
  return EpisodeProgress(updated, next)
}

/** The saved page after [progress], or null when it is about another title. */
public fun LibraryTitleSnapshot.applying(progress: WatchProgress): LibraryTitleSnapshot? {
  if (details.item.id == progress.itemID) return copy(details = details.copy(userData = details.userData.applying(progress)))
  val change = progress.applyingTo(episodesBySeason, seasons) ?: return null
  // an episode out of order does not move the server's next up, so only the resume episode moves it here.
  return copy(episodesBySeason = change.episodesBySeason, resume = if (resume?.id == progress.itemID) change.next ?: resume else resume)
}
