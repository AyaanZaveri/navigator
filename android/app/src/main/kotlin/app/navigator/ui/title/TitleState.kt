package app.navigator.ui.title

import app.navigator.core.ArtworkSize
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogEpisode
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.EpisodeCoordinates
import app.navigator.core.EpisodeMetadata
import app.navigator.core.EpisodeShuffle
import app.navigator.core.HeroPresentation
import app.navigator.core.JellyfinService
import app.navigator.core.LibraryAvailability
import app.navigator.core.LibraryTitleSnapshot
import app.navigator.core.MediaItem
import app.navigator.core.MovieCollection
import app.navigator.core.MediaKind
import app.navigator.core.SeriesEpisode
import app.navigator.core.SeriesSeason
import app.navigator.core.TimeLeftLabel
import app.navigator.core.TitleDetails
import app.navigator.core.TitleFormat
import app.navigator.core.TitlePerson
import app.navigator.core.WatchProgress
import app.navigator.core.applying
import app.navigator.core.applyingTo
import app.navigator.core.catalogSeasons
import app.navigator.core.nextSeason
import app.navigator.core.playEpisode
import app.navigator.core.selectedSeason
import app.navigator.ui.components.ImagePipeline
import app.navigator.ui.components.PlainLogoTitle
import app.navigator.ui.components.mediaSummary
import app.navigator.ui.navigation.TitleArtwork
import java.time.Instant

// the title page's state and every rule that reads it, kept free of compose
// and android types so jvm tests cover them. TitleModel owns one of these in
// a StateFlow and replaces it with copies.

/**
 * Everything one title page shows, ported from the stored properties of
 * `TitleModel.swift`: the details, a show's seasons and episodes, saved
 * progress, related titles and the local like. The computed properties are
 * the Swift model's computed properties.
 */
data class TitleState(
  val summary: MediaItem,
  /** The public catalog entry, for a title with no library item. */
  val catalog: CatalogEntry? = null,
  val details: TitleDetails? = null,
  val loadFailed: Boolean = false,
  val seasons: List<SeriesSeason> = emptyList(),
  val episodesBySeason: Map<Int, List<SeriesEpisode>> = emptyMap(),
  val loadingSeasons: Set<Int> = emptySet(),
  /**
   * Seasons picked in the menu whose load has not started yet. Without
   * this the rail would show "not available" for a frame and the page
   * would jump.
   */
  val pendingSeasons: Set<Int> = emptySet(),
  /** The episode Jellyfin would resume or play next. */
  val resume: SeriesEpisode? = null,
  val seasonFacts: Map<Int, Map<Int, EpisodeMetadata>> = emptyMap(),
  /**
   * A show's seasons and first episodes are here, or could not load. Until
   * then the page keeps the place of what they decide.
   */
  val seriesLoaded: Boolean = false,
  val related: List<MediaItem> = emptyList(),
  /** Related catalog titles, for a catalog page. */
  val relatedCatalog: List<CatalogEntry> = emptyList(),
  /** The movie's TMDB collection with this movie left out, or null for none. */
  val collection: MovieCollection? = null,
  val loadingCatalog: Boolean = false,
  /** A catalog page's provider has not answered yet, so a logo may come. */
  val awaitsCatalog: Boolean = false,
  val liked: Boolean = false,
  /** The library title uses the server's details only (Jellyfin source). */
  val usesLibraryMetadata: Boolean = false,
  /** A season picked in the season menu. */
  val chosenSeason: Int? = null,
  /**
   * The episode the page was opened for (an episode route). Play starts it
   * until an episode plays; then it is the one that stopped, or the next
   * one after a finished episode.
   */
  val selectedEpisode: EpisodeCoordinates? = null,
  /** The card the rail scrolls to (episode route, Shuffle). Ordinary taps never move the rail. */
  val railFocus: EpisodeCoordinates? = null,
  /** A watched change shows at once and stays until the server's copy reloads. */
  val watchedOverride: Boolean? = null,
  /** The page was opened for one episode, which Seerr cannot request on its own. */
  val isEpisodeRoute: Boolean = false,
) {
  val item: MediaItem get() = details?.item ?: summary
  val isSeries: Boolean get() = summary.kind == MediaKind.series
  val isCatalog: Boolean get() = catalog != null

  /** Details are still on their way, and there is no synopsis yet. */
  val isLoadingDetails: Boolean
    get() = if (isCatalog) loadingCatalog else details == null && !loadFailed

  /**
   * A logo may still come, so the page leaves the name's place empty. The
   * text title is only for a title with no logo: text first and then a logo
   * reads as a jump.
   */
  val mayFindLogo: Boolean get() = if (isCatalog) awaitsCatalog else details == null && !loadFailed

  // MARK: seasons and episodes

  val season: Int get() = JellyfinService.selectedSeason(seasons, chosen = chosenSeason, resume = resume?.coordinates)

  val seasonEpisodes: List<SeriesEpisode> get() = episodesBySeason[season].orEmpty()

  val isLoadingEpisodes: Boolean
    get() {
      val shown = season
      return (shown in loadingSeasons || shown in pendingSeasons) && episodesBySeason[shown].isNullOrEmpty()
    }

  /**
   * The season Play continues in: the opened episode's, else the resume
   * episode's, else the first. Browsing seasons does not move it, so Play
   * always means "continue where I am".
   */
  val playSeason: Int
    get() = JellyfinService.selectedSeason(seasons, chosen = selectedEpisode?.season, resume = resume?.coordinates)

  /** The episode Play starts: the opened episode, else the resume episode, else the play season's first. */
  val playEpisode: SeriesEpisode?
    get() {
      val season = playSeason
      val episodes = episodesBySeason[season].orEmpty()
      return JellyfinService.playEpisode(episodes, season = season, requested = selectedEpisode ?: resume?.coordinates)
    }

  /** The season after the one on screen, once the page's own load is done. */
  val nextSeason: Int?
    get() = if (isSeries && (isCatalog || seriesLoaded)) JellyfinService.nextSeason(seasons, after = season) else null

  /** Provider facts for an episode, with TMDB season facts applied. */
  fun catalogEpisode(episode: SeriesEpisode): CatalogEpisode? {
    val coordinates = episode.coordinates
    val entry = details?.metadata?.episodes?.firstOrNull { it.coordinates == coordinates } ?: return null
    return entry.applying(seasonFacts[coordinates.season]?.get(coordinates.episode))
  }

  /** The state after a season menu choice. [loads] says an episode load for the season follows. */
  fun choosing(season: Int, loads: Boolean): TitleState {
    if (season == this.season) return this
    val pending = if (loads && !isCatalog && episodesBySeason[season] == null) pendingSeasons + season else pendingSeasons
    return copy(chosenSeason = season, pendingSeasons = pending, railFocus = null)
  }

  /** The name the season menu shows, or null to use the default "Season n". */
  fun seasonName(number: Int = season): String? = seasons.firstOrNull { it.number == number }?.name

  // MARK: play

  /** Saved progress for what Play starts, in seconds. */
  val resumeSeconds: Double?
    get() {
      if (isSeries) {
        val episode = playEpisode ?: return null
        return episode.userData.positionSeconds.takeIf { it > 0 }
      }
      return (details?.userData?.positionSeconds ?: 0.0).takeIf { it > 0 }
    }

  /** The movie or episode Play starts. */
  val playTarget: MediaItem?
    get() = if (isSeries) playEpisode?.item else details?.item ?: summary

  /** How far into what Play starts, and the time left, once started. */
  val resumeProgress: ResumeProgress?
    get() {
      val position = resumeSeconds ?: 0.0
      val duration = if (isSeries) playEpisode?.durationSeconds ?: 0.0 else details?.durationSeconds ?: 0.0
      if (position <= 0 || duration <= position) return null
      return ResumeProgress(position / duration, TimeLeftLabel(seconds = duration - position))
    }

  // MARK: watched

  /** True when the server marks the whole title played. */
  val isWatched: Boolean get() = watchedOverride ?: details?.userData?.isPlayed ?: false

  /** A library title with its details loaded can be marked watched. */
  val canMarkWatched: Boolean get() = !isCatalog && details != null

  // MARK: identity

  val tmdbID: Int? get() = details?.metadata?.tmdbID ?: details?.tmdbID

  /** The title's IMDb identity, for its plain light-mode logo. */
  val plainLogoTitle: PlainLogoTitle?
    get() {
      catalog?.let { return PlainLogoTitle(kind = it.title.kind, imdbID = it.title.id, tmdbID = it.title.tmdbID ?: tmdbID) }
      return PlainLogoTitle(
        kind = if (isSeries) CatalogKind.series else CatalogKind.movie,
        imdbID = details?.imdbID ?: details?.metadata?.id,
        tmdbID = tmdbID,
      )
    }

  /** The media type and up to two genres, as on the Home hero. */
  val identityLine: List<String>
    get() {
      val genres = details?.genres.orEmpty()
      val shown = if (genres.isNotEmpty()) item.copy(genres = genres) else item
      return HeroPresentation.metadata(shown, rating = false)
    }

  /** The media type alone, while the genres load. */
  val typeLine: List<String> get() = HeroPresentation.metadata(item.copy(genres = emptyList()), rating = false)

  /** The synopsis, or null when there is none. */
  val overview: String? get() = (details?.overview ?: item.overview)?.takeIf { it.isNotEmpty() }

  /**
   * The state after a player closed, before the server's copy reloads: Play
   * resumes the title or episode that stopped, or starts the next episode
   * after a finished one. Null when [progress] is not about this page.
   */
  fun stopping(progress: WatchProgress): TitleState? {
    if (isCatalog) return null
    if (!isSeries) {
      val details = details?.takeIf { summary.id == progress.itemID } ?: return null
      return copy(details = details.copy(userData = details.userData.applying(progress)))
    }
    val change = progress.applyingTo(episodesBySeason, seasons) ?: return null
    return copy(episodesBySeason = change.episodesBySeason, selectedEpisode = change.next?.coordinates)
  }

  // MARK: snapshots

  /** The state with a saved library page drawn on it. */
  fun restoring(snapshot: LibraryTitleSnapshot): TitleState {
    val restored = copy(
      details = snapshot.details,
      seasons = snapshot.seasons,
      episodesBySeason = snapshot.episodesBySeason,
      resume = snapshot.resume,
      related = snapshot.related.ifEmpty { related },
      collection = snapshot.collection ?: collection,
    )
    // an episode route can open a season the saved copy does not have.
    val episodes = restored.episodesBySeason
    return restored.copy(seriesLoaded = episodes[restored.season] != null && episodes[restored.playSeason] != null)
  }

  /** The state with related titles. The same titles in a new order keep the order on screen. */
  fun showingRelated(items: List<MediaItem>): TitleState {
    val fresh = items.associateBy { it.id }
    val same = related.map { it.id }.toSet() == fresh.keys
    return copy(related = if (same) related.mapNotNull { fresh[it.id] } else items)
  }

  /** What a library page saves for the next visit. */
  fun snapshot(): LibraryTitleSnapshot? {
    val details = details ?: return null
    if (isCatalog) return null
    return LibraryTitleSnapshot(
      details = details,
      seasons = seasons,
      episodesBySeason = episodesBySeason,
      resume = resume,
      related = related,
      collection = collection,
    )
  }

  /** The state filled from a catalog title: its details, and a show's seasons and episodes. */
  fun applying(title: CatalogTitle): TitleState {
    // the score can arrive before the title it belongs to.
    val score = details?.rottenTomatoesRating
    val filled = copy(details = TitleDetails(catalog = title, item = title.mediaSummary).copy(rottenTomatoesRating = score))
    if (!isSeries) return filled
    val grouped = SeriesEpisode.catalogSeasons(title)
    val listed = title.seasons.orEmpty().filter { grouped[it.number]?.isNotEmpty() == true }
    return filled.copy(episodesBySeason = grouped, seasons = listed.ifEmpty { title.seasons.orEmpty() })
  }

  /** A random released episode of the shown season, for Shuffle. */
  fun shufflePick(now: Instant = Instant.now(), random: (Int) -> Int = { kotlin.random.Random.nextInt(0, it) }): SeriesEpisode? =
    EpisodeShuffle.choose(
      episodes = seasonEpisodes,
      current = playEpisode?.coordinates,
      coordinates = { it.coordinates },
      releaseDate = { it.releaseDate },
      now = now,
      random = random,
    )

  companion object {
    /** The first state of a page, before anything loads. */
    fun initial(summary: MediaItem, episode: EpisodeCoordinates?, catalog: CatalogEntry?, liked: Boolean): TitleState {
      val state = TitleState(
        summary = summary,
        catalog = catalog,
        liked = liked,
        chosenSeason = episode?.season,
        selectedEpisode = episode,
        railFocus = episode,
        isEpisodeRoute = episode != null,
        awaitsCatalog = catalog != null,
      )
      if (catalog == null) return state
      // the first frame waits for the description, not "none available".
      return state.applying(catalog.title).let { it.copy(loadingCatalog = it.details?.overview.isNullOrEmpty()) }
    }
  }
}

/** How far into what Play starts, and the time left. */
data class ResumeProgress(val fraction: Double, val left: TimeLeftLabel)

// MARK: catalog access

/** What Play can do on a catalog title's page. */
enum class CatalogAccess {
  /** No server: Play and the episode cards offer sign in. */
  signedOut,

  /** Looking for the title in the signed-in library. */
  checking,

  /** The library does not have the title. */
  missing,

  /** The library could not be checked. Play tries again. */
  unknown,
  ;

  companion object {
    /** The access for a catalog page, from `CatalogTitleView.access` in Swift. */
    fun of(signedIn: Boolean, failed: Boolean, availability: LibraryAvailability?): CatalogAccess = when {
      !signedIn -> signedOut
      failed -> unknown
      availability == LibraryAvailability.Missing -> missing
      availability == LibraryAvailability.Unknown -> unknown
      else -> checking
    }
  }
}

// MARK: loading states

/**
 * What the page holds back while it loads, so it never shows one thing and
 * then another in its place (the loading states of `TitleScreen.swift`).
 */
data class TitleHold(
  /**
   * The text at hand is from another source than the text this page ends up
   * with, so the page waits instead of showing one and then the other:
   * - a library page whose Cinemeta or TMDB details are not here yet;
   * - a catalog page still checking a library that supplies its own text.
   */
  val text: Boolean = false,
  /**
   * The page does not know yet what Play starts. The buttons take their
   * final places at once and ignore taps until then.
   */
  val buttons: Boolean = false,
  /** Watched has its place before the details say what it shows. */
  val watched: Boolean = false,
  /** The episode rail and all under it wait for the text above them, so nothing is pushed down after it shows. */
  val sections: Boolean = false,
  /** The rails under the episodes also wait for the episodes. */
  val lowerSections: Boolean = false,
) {
  companion object {
    fun of(state: TitleState, access: CatalogAccess?, signedIn: Boolean, usesLibraryMetadata: Boolean): TitleHold {
      if (!signedIn) return TitleHold()
      val library = access == null
      val loading = library && state.isLoadingDetails
      val text = if (library) loading && !usesLibraryMetadata else access == CatalogAccess.checking && usesLibraryMetadata
      val episodes = library && state.isSeries && !state.seriesLoaded
      val sections = text || loading
      return TitleHold(
        text = text,
        buttons = access == CatalogAccess.checking || episodes,
        watched = access == CatalogAccess.checking || episodes || loading,
        sections = sections,
        lowerSections = sections || episodes,
      )
    }
  }
}

// MARK: play action

/** The verb on the Play pill. */
enum class PlayVerb { play, resume, tryAgain }

/**
 * What the Play row shows, from `TitleScreen.actions` in Swift. The screen
 * turns the verb and the details into strings.
 */
data class PlayAction(
  val verb: PlayVerb,
  /** "S01E03" after the verb, when no progress bar shows. */
  val episodeCode: String? = null,
  /** "S1 E3" for TalkBack, when the progress bar replaces the code. */
  val spokenEpisode: String? = null,
  /** The resume time ("1:02:03") of a started movie with no progress bar. */
  val fromTime: String? = null,
  val progress: ResumeProgress? = null,
  val isLoading: Boolean = false,
  val canPlay: Boolean = true,
  val showsShuffle: Boolean = false,
  val canShuffle: Boolean = false,
  /** Whether the title is marked watched. Null hides the button. */
  val watched: Boolean? = null,
  /** The signed-in library does not have this title. */
  val missing: Boolean = false,
) {
  companion object {
    fun of(state: TitleState, access: CatalogAccess?, hold: TitleHold = TitleHold()): PlayAction {
      // the provider's first episode is not where this person stopped, so the button names none until the
      // library answers.
      val episode = if (hold.buttons) null else state.playEpisode
      val resume = if (hold.buttons) null else state.resumeSeconds
      // a started title shows its progress and time left instead of the resume time.
      val progress = if (access == CatalogAccess.unknown || hold.buttons) null else state.resumeProgress
      val unknown = access == CatalogAccess.unknown
      val coordinates = episode?.coordinates
      return PlayAction(
        verb = when {
          unknown -> PlayVerb.tryAgain
          resume == null -> PlayVerb.play
          else -> PlayVerb.resume
        },
        episodeCode = if (!unknown && coordinates != null && progress == null) {
          TitleFormat.episodeCode(season = coordinates.season, episode = coordinates.episode)
        } else {
          null
        },
        spokenEpisode = if (!unknown && coordinates != null && progress != null) "S${coordinates.season} E${coordinates.episode}" else null,
        fromTime = if (!unknown && coordinates == null && resume != null && progress == null) TitleFormat.playbackTime(resume) else null,
        progress = progress,
        isLoading = access == CatalogAccess.checking || hold.buttons,
        canPlay = hold.buttons || state.playTarget != null || access == CatalogAccess.signedOut || unknown,
        showsShuffle = state.isSeries,
        canShuffle = hold.buttons || state.seasonEpisodes.isNotEmpty(),
        watched = if (state.canMarkWatched || hold.watched) state.isWatched else null,
        missing = access == CatalogAccess.missing,
      )
    }
  }
}

/** What a play request does with the title's versions. */
enum class StreamIntent {
  /** Play the server's default version at once (Play). */
  playDefault,

  /** Always open the stream picker (the chevron beside Play). */
  choose,

  /** Open the stream picker only when there are several versions. */
  automatic,
}

// MARK: badges

/** One fact chip under the wordmark, in display order. */
sealed interface TitleBadge {
  data class Release(val text: String) : TitleBadge
  data class Seasons(val text: String) : TitleBadge
  data class Runtime(val text: String, val spoken: String) : TitleBadge
  data class IMDb(val rating: String) : TitleBadge
  data class RottenTomatoes(val score: Int) : TitleBadge
  data class Certification(val rating: String) : TitleBadge
}

/**
 * The title facts (`TitleFacts.Content` in Swift): the release, the season
 * count or runtime, the IMDb and Rotten Tomatoes scores and the age rating.
 */
object TitleBadges {
  fun of(state: TitleState, now: Instant = Instant.now()): List<TitleBadge> {
    val details = state.details
    val item = state.item
    val releaseDay = details?.releaseDate ?: TitleFormat.day(details?.metadata?.releaseDate)
    val badges = mutableListOf<TitleBadge>()
    TitleFormat.titleRelease(date = releaseDay, year = item.year ?: details?.metadata?.year, now = now)
      ?.let { badges += TitleBadge.Release(it) }
    if (state.isSeries) {
      (TitleFormat.seasonCount(state.seasons.map { it.number }) ?: TitleFormat.seasonCount(details?.metadata?.seasons.orEmpty().map { it.number }))
        ?.let { badges += TitleBadge.Seasons(it) }
    } else {
      (TitleFormat.runtime(details?.runtimeLabel) ?: item.runtimeMinutes?.let { TitleFormat.runtime("$it") })
        ?.let { badges += TitleBadge.Runtime(it.text, it.spoken) }
    }
    TitleFormat.rating(details?.communityRating ?: item.communityRating)?.let { badges += TitleBadge.IMDb(it) }
    details?.rottenTomatoesRating?.takeIf { it in 0..100 }?.let { badges += TitleBadge.RottenTomatoes(it) }
    (details?.certification ?: item.officialRating)?.takeIf { it.isNotBlank() }?.let { badges += TitleBadge.Certification(it) }
    return badges
  }
}

// MARK: episode facts

/** One fact on an episode card. */
data class EpisodeFact(
  val text: String,
  val mark: Mark? = null,
  /** What TalkBack reads. Null for a rating, which the card words from [mark] and [ratingSource]. */
  val spoken: String? = null,
  /** The provider of a star rating ("TMDB"), or null for a generic episode rating. */
  val ratingSource: String? = null,
) {
  enum class Mark { imdb, star }

  companion object {
    /** Time left (with progress) or the runtime, the rating and the date. */
    fun facts(episode: SeriesEpisode, catalog: CatalogEpisode?): List<EpisodeFact> {
      val facts = mutableListOf<EpisodeFact>()
      val left = episode.timeLeft
      if (left != null) {
        facts += EpisodeFact(text = left.label, spoken = left.spoken)
      } else {
        TitleFormat.runtime(catalog?.runtimeLabel)?.let { facts += EpisodeFact(text = it.text, spoken = it.spoken) }
      }
      val imdb = TitleFormat.rating(catalog?.imdbRating)
      if (imdb != null) {
        facts += EpisodeFact(text = imdb, mark = Mark.imdb)
      } else {
        TitleFormat.rating(catalog?.rating)?.let { facts += EpisodeFact(text = it, mark = Mark.star, ratingSource = catalog?.ratingSource?.rawValue) }
      }
      (TitleFormat.day(catalog?.releaseDate) ?: episode.releaseDate)?.let {
        val text = TitleFormat.releaseDate(it)
        facts += EpisodeFact(text = text, spoken = text)
      }
      return facts
    }
  }
}

// MARK: credits

/** The three crew credits the title page lists. */
enum class CreditKind(val credit: String) { creator("Creator"), director("Director"), writer("Writer") }

/** One credits row: the kind, which picks the singular or plural label, and the names. */
data class CreditRow(val kind: CreditKind, val names: List<String>)

object TitleCredits {
  /** Unique names for one credit, case ignored. */
  fun names(people: List<TitlePerson>, credit: String): List<String> {
    val seen = HashSet<String>()
    return people.filter { it.credit == credit }.map { it.name }.filter { seen.add(it.lowercase()) }
  }

  /** Creator, Director and Writer rows that have names, in that order. */
  fun rows(crew: List<TitlePerson>): List<CreditRow> =
    CreditKind.entries.map { CreditRow(it, names(crew, it.credit)) }.filter { it.names.isNotEmpty() }
}

// MARK: artwork

/**
 * The title page's artwork rules (`TitleScreen.logoSources` and
 * `TitleScreen.backdropSources` in Swift). `TitlePrefetch` finds the first
 * of each that loads ahead of time through [TitlePageRules].
 */
object TitleArtworkRules {
  /**
   * Every logo the page may draw, best first, without the ones known to be
   * missing: the handed-over logo, then the metadata source's, then the
   * server's. Metahub has none for many new titles.
   */
  fun logoSources(artwork: TitleArtwork?, details: TitleDetails?, item: MediaItem, service: JellyfinService?): List<String> =
    available(
      artwork?.logo,
      details?.metadata?.logo,
      item.logo?.let { service?.imageURL(it, maxWidth = 1280) },
    )

  /**
   * The page's backdrops for a header [pixels] wide, best first: the
   * handed-over one, then the metadata source's, then the server's backdrop
   * or poster, then the catalog poster. A handed-over Metahub backdrop asks
   * for the original size, which Metahub does not have for many new titles
   * (a 404), so the page moves on to the next one.
   */
  fun backdropSources(artwork: TitleArtwork?, details: TitleDetails?, item: MediaItem, service: JellyfinService?, pixels: Double): List<String> =
    available(
      artwork?.backdrop,
      details?.metadata?.backdrop,
      (item.backdrop ?: item.poster)?.let { service?.imageURL(it, maxWidth = ArtworkSize.tier(pixels)) },
      details?.metadata?.poster,
    )

  /** Each address one time, without the ones that are not there. */
  private fun available(vararg sources: String?): List<String> =
    sources.filterNotNull().distinct().filter { ImagePipeline.shared?.isMissing(it) != true }

  /** The title's identity for the light-mode plain logo: the hero's or card's first, then the details'. */
  fun plainLogoTitle(artwork: TitleArtwork?, state: TitleState): PlainLogoTitle? =
    PlainLogoTitle(kind = if (state.isSeries) CatalogKind.series else CatalogKind.movie, imdbID = artwork?.imdbID, tmdbID = artwork?.tmdbID)
      ?: state.plainLogoTitle
}
