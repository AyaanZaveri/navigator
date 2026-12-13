package app.navigator.ui.streams

import app.navigator.core.EpisodeCoordinates
import app.navigator.core.ImageRef
import app.navigator.core.MediaItem
import app.navigator.core.StreamSelection
import app.navigator.core.TitleFormat
import app.navigator.ui.components.PlainLogoTitle
import app.navigator.ui.title.TitleBadge
import app.navigator.ui.title.TitleBadges
import app.navigator.ui.title.TitleState

/**
 * What the stream page shows: the item that plays, its versions and the
 * identity at the top of the page (`StreamRequest` in `StreamScreen.swift`).
 */
data class StreamRequest(
  val item: MediaItem,
  val selection: StreamSelection,
  val title: String,
  val isMovie: Boolean,
  val episodeCode: String?,
  val episodeTitle: String?,
  /** The fact chips under the identity (`TitleFacts.Content` in Swift). */
  val facts: List<TitleBadge>,
  val synopsis: String?,
  /** The synopsis is the show's because the episode has none ("About the show"). */
  val synopsisIsShow: Boolean,
  /** A server image the page sizes for its window, such as the episode still. */
  val artwork: ImageRef?,
  /** The title page's own backdrop URL, used when [artwork] is null. */
  val fallbackArtworkURL: String? = null,
  val logoURL: String?,
  /** For the plain logo light mode draws (`PlainLogos`). */
  val plainTitle: PlainLogoTitle?,
  /** Play opens the player; download saves the chosen file. */
  val purpose: Purpose = Purpose.play,
  /** Replaces the server heading, as for a batch of episodes. */
  val heading: String? = null,
  /** A line under the heading that explains the choice. */
  val note: String? = null,
) {
  enum class Purpose { play, download }

  val id: String get() = item.id

  /** Whether the page has any artwork to draw behind its identity. */
  val hasArtwork: Boolean get() = artwork != null || fallbackArtworkURL != null

  companion object {
    /**
     * The movie, or the requested episode of the show on screen, from the
     * title page's state (`StreamRequest(target:model:selection:)` in Swift).
     * [fallbackArtworkURL] is the backdrop the title page shows, so a movie
     * keeps the same art from the title page to its streams.
     */
    fun of(
      target: MediaItem,
      state: TitleState,
      selection: StreamSelection,
      logoURL: String?,
      plainTitle: PlainLogoTitle?,
      fallbackArtworkURL: String?,
    ): StreamRequest {
      val show = state.item
      if (!state.isSeries) {
        return StreamRequest(
          item = target,
          selection = selection,
          title = show.name,
          isMovie = true,
          episodeCode = null,
          episodeTitle = null,
          facts = TitleBadges.of(state),
          synopsis = state.details?.overview ?: show.overview,
          synopsisIsShow = false,
          artwork = null,
          fallbackArtworkURL = fallbackArtworkURL,
          logoURL = logoURL,
          plainTitle = plainTitle,
        )
      }
      // play's episode can be in a season other than the one on screen.
      val episode = state.episodesBySeason.values.flatten().firstOrNull { it.id == target.id }
      val catalog = episode?.let { state.catalogEpisode(it) }
      val coordinates = episode?.coordinates ?: run {
        val season = target.seasonNumber
        val number = target.episodeNumber
        if (season != null && number != null) EpisodeCoordinates(season = season, episode = number) else null
      }
      val facts = mutableListOf<TitleBadge>()
      (TitleFormat.day(catalog?.releaseDate) ?: episode?.releaseDate)?.let { facts += TitleBadge.Release(TitleFormat.releaseDate(it)) }
      (TitleFormat.runtime(catalog?.runtimeLabel) ?: target.runtimeMinutes?.let { TitleFormat.runtime("$it") })
        ?.let { facts += TitleBadge.Runtime(it.text, it.spoken) }
      // android's fact chips have no generic star rating yet, so only the imdb score shows.
      TitleFormat.rating(catalog?.imdbRating)?.let { facts += TitleBadge.IMDb(it) }
      (state.details?.certification ?: show.officialRating)?.takeIf { it.isNotBlank() }?.let { facts += TitleBadge.Certification(it) }

      val own = (catalog?.overview ?: target.overview)?.trim()?.takeIf { it.isNotEmpty() }
      val showSynopsis = state.details?.overview ?: show.overview
      return StreamRequest(
        item = target,
        selection = selection,
        title = show.name,
        isMovie = false,
        episodeCode = coordinates?.let { TitleFormat.episodeCode(season = it.season, episode = it.episode) },
        episodeTitle = catalog?.name ?: target.name,
        facts = facts,
        synopsis = own ?: showSynopsis,
        synopsisIsShow = own == null && showSynopsis != null,
        // the page is about one episode, so it shows that episode's still.
        artwork = episode?.image ?: show.backdrop ?: show.poster,
        fallbackArtworkURL = fallbackArtworkURL,
        logoURL = logoURL,
        plainTitle = plainTitle,
      )
    }
  }
}
