package app.navigator.core

public object HomeLayout {
  /** The hero holds at most this many titles, as in the mobile app. */
  public const val heroLimit: Int = 6

  /**
   * The newest movies and shows take turns in the hero, newest first.
   * Titles without a backdrop are left out, because the hero is artwork-led.
   */
  public fun featured(movies: List<MediaItem>, shows: List<MediaItem>, limit: Int = heroLimit): List<MediaItem> {
    val movieItems = movies.filter { it.backdrop != null }
    val showItems = shows.filter { it.backdrop != null }
    val featured = ArrayList<MediaItem>()
    var index = 0
    while (featured.size < limit && (index < movieItems.size || index < showItems.size)) {
      for (item in listOfNotNull(movieItems.getOrNull(index), showItems.getOrNull(index))) {
        if (featured.size < limit) featured += item
      }
      index += 1
    }
    return featured
  }
}

// swift's `array[safe: index]` is kotlin's `getOrNull(index)`, so no extension is needed here.
