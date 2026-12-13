package app.navigator.core

/**
 * A title page for a title known only from the public catalog: signed
 * out, or signed in to a library that does not have it. Mobile draws the
 * same page from Cinemeta or TMDB in both cases, so the catalog title
 * fills the library shapes the page already reads.
 */
public fun TitleDetails(catalog: CatalogTitle, item: MediaItem): TitleDetails =
  TitleDetails(
    item = item,
    imdbID = if (catalog.id.isIMDbID) catalog.id else null,
    tmdbID = catalog.tmdbID,
    releaseDate = null,
    endDate = null,
    status = null,
    durationSeconds = 0.0,
    criticRating = null,
    taglines = emptyList(),
    studios = emptyList(),
    people = emptyList(),
    chapters = emptyList(),
    userData = LibraryUserData(null),
    isPlayable = false,
    metadata = catalog,
    rottenTomatoesRating = null,
  )

/**
 * A catalog episode. It has no library image or progress; the card
 * reads its still, facts and date from the catalog entry.
 */
public fun SeriesEpisode(catalog: CatalogEpisode, seriesID: String, seriesName: String): SeriesEpisode =
  SeriesEpisode(
    item = MediaItem(
      id = catalog.id,
      kind = MediaKind.episode,
      name = catalog.name,
      overview = catalog.overview,
      seriesID = seriesID,
      seriesName = seriesName,
      seasonNumber = catalog.coordinates.season,
      episodeNumber = catalog.coordinates.episode,
    ),
    coordinates = catalog.coordinates,
    lastEpisodeNumber = catalog.coordinates.episode,
    image = null,
    releaseDate = null,
    userData = LibraryUserData(null),
    durationSeconds = 0.0,
    isPlayable = false,
  )

/** A show's catalog episodes by season, in episode order. */
public fun SeriesEpisode.Companion.catalogSeasons(title: CatalogTitle): Map<Int, List<SeriesEpisode>> {
  val episodes = (title.episodes ?: emptyList())
    .sortedWith(compareBy<CatalogEpisode>({ it.coordinates.season }, { it.coordinates.episode }))
    .map { SeriesEpisode(catalog = it, seriesID = title.id, seriesName = title.name) }
  return unique(episodes) { it.coordinates }.groupBy { it.coordinates.season }
}
