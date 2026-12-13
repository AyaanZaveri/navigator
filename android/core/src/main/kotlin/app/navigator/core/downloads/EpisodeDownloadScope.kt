package app.navigator.core

import kotlin.math.max

/**
 * The episode selection for a bulk download. Filtering is independent of
 * file resolution: each selected episode still needs an authorized plan.
 */
public sealed interface EpisodeDownloadScope {
  /**
   * A number of episodes in order, starting with `from`. Specials are
   * included only when `from` is a special.
   */
  public data class Upcoming(val from: EpisodeCoordinates, val count: Int) : EpisodeDownloadScope

  public data class Season(val number: Int) : EpisodeDownloadScope

  public data object Unwatched : EpisodeDownloadScope

  public data object All : EpisodeDownloadScope

  public val seasonNumber: Int?
    get() = (this as? Season)?.number

  public fun select(episodes: List<SeriesEpisode>, existingItemIDs: Set<String> = emptySet()): List<SeriesEpisode> {
    val unique = mutableSetOf<String>()
    var selected = episodes.sortedBy { it.coordinates }.filter { episode ->
      if (!episode.isPlayable || !unique.add(episode.id)) return@filter false
      when (val scope = this) {
        is Upcoming ->
          episode.coordinates >= scope.from && (scope.from.season == 0) == (episode.coordinates.season == 0)
        is Season -> episode.coordinates.season == scope.number
        Unwatched -> !episode.userData.isPlayed
        All -> true
      }
    }
    // The window is fixed first, so episodes already in Downloads count
    // toward "next 3" instead of pulling in later ones.
    val scope = this
    if (scope is Upcoming) selected = selected.take(max(0, scope.count))
    return selected.filter { it.id !in existingItemIDs }
  }
}
