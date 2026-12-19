package app.navigator.core

/**
 * Every place the app can navigate to. Stack pages push inside the current
 * tab; `Player` presents full screen over everything. Mirrors the mobile
 * app's routes (`movie/[id]`, `series/[id]`, `series/[id]/[season]/[episode]`,
 * `licenses`, `licenses/[id]`, `player`).
 */
public sealed interface Route {
  /**
   * A movie title page. The summary draws the first frame; the page loads
   * the full item by ID.
   */
  public data class Movie(override val item: MediaItem) : Route

  /** A show title page with its seasons and episodes. */
  public data class Series(override val item: MediaItem) : Route

  /**
   * The show page with one episode selected, as the mobile episode route
   * does. `series` is the show summary.
   */
  public data class Episode(val series: MediaItem, val season: Int, val episode: Int) : Route

  /** A public catalog title that may or may not be in the Jellyfin library. */
  public data class CatalogTitle(val entry: CatalogEntry) : Route

  /**
   * Settings and the signed-in account, opened from the account button.
   * It pushes on the current tab's stack, so Back returns to that tab.
   */
  public data object Settings : Route

  /** The open source licenses list. */
  public data object Licenses : Route

  /** One license, by its ID in the licenses list. */
  public data class License(val id: String) : Route

  /**
   * The editor for one metadata key in Settings, by its credential ID
   * (`tmdb` or `mdblist`).
   */
  public data class MetadataCredential(val id: String) : Route

  /**
   * A downloaded movie or show, drawn from the files on the device. The
   * ID is the movie's item ID or the show's series ID.
   */
  public data class DownloadedTitle(val id: String) : Route

  /**
   * A box set (collection) opened from the Library tab: a grid of its movies and shows with its own sort and
   * filters. [id] is the box set's item ID and [name] is the title in the top bar.
   */
  public data class Collection(val id: String, val name: String) : Route

  /**
   * The Quick Connect form in Settings that approves another device's
   * code for the signed-in user.
   */
  public data object AuthorizeDevice : Route

  /**
   * Full-screen playback of a movie or an episode. `mediaSourceID` picks
   * one version (media source) of a title that has several, as the
   * stream page does; nil lets the server choose. `artwork` is the
   * catalog backdrop and logo the opening screen already shows, for an
   * item that carries no library artwork (the Home hero and rails).
   */
  public data class Player(
    override val item: MediaItem,
    val mediaSourceID: String? = null,
    val artwork: PlayerArtwork? = null,
  ) : Route

  /** True when the route covers the whole window instead of pushing. */
  public val presentsFullScreen: Boolean
    get() = this is Player

  /** The library item the route shows, when it shows one. */
  public val item: MediaItem?
    get() = when (this) {
      is Movie -> item
      is Series -> item
      is Player -> item
      is Episode -> series
      is CatalogTitle, is Collection, Settings, Licenses, is License, is MetadataCredential, AuthorizeDevice, is DownloadedTitle -> null
    }

  public companion object {
    /**
     * The title page for a library item. An episode opens its show with the
     * episode selected.
     */
    public fun title(item: MediaItem, selectEpisode: Boolean = true): Route =
      when (item.kind) {
        MediaKind.movie -> Movie(item)
        MediaKind.series -> Series(item)
        MediaKind.episode -> {
          val seriesID = item.seriesID
          if (seriesID == null) {
            Movie(item)
          } else {
            val show = MediaItem(
              id = seriesID,
              kind = MediaKind.series,
              name = item.seriesName ?: item.name,
              backdrop = item.backdrop,
              poster = item.poster,
              logo = item.logo,
            )
            val season = item.seasonNumber
            val episode = item.episodeNumber
            if (!selectEpisode || season == null || episode == null) Series(show) else Episode(series = show, season = season, episode = episode)
          }
        }
      }
  }
}

/**
 * Catalog artwork for the player's loading screen when the item has no
 * library backdrop or logo.
 */
public data class PlayerArtwork(
  val backdrop: String?,
  val logo: String?,
  /**
   * The title's IMDb and TMDB IDs, when the hero or card knows them, so a
   * title page can draw the light-mode plain logo from its first frame.
   */
  val imdbID: String? = null,
  val tmdbID: Int? = null,
)
