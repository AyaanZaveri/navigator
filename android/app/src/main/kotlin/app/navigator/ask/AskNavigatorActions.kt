package app.navigator.ask

import app.navigator.core.AppModel
import app.navigator.core.AppSettings
import app.navigator.core.AppearancePreference
import app.navigator.core.ArtworkURL
import app.navigator.core.AskEpisodeMatcher
import app.navigator.core.AskTitleFacts
import app.navigator.core.AskTitleMatcher
import app.navigator.core.AskTitleQuery
import app.navigator.core.AskToolReply
import app.navigator.core.CardArtworkCache
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogKind
import app.navigator.core.CatalogTitle
import app.navigator.core.JellyfinService
import app.navigator.core.LibraryAvailability
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.MetadataClient
import app.navigator.core.MetadataSettings
import app.navigator.core.PlayerArtwork
import app.navigator.core.Route
import app.navigator.core.SeriesEpisode
import app.navigator.core.libraryAvailability
import app.navigator.core.loadEpisodes
import app.navigator.core.runCatchingCancellable
import app.navigator.core.searchTitles
import app.navigator.ui.components.catalogTitleArtwork
import app.navigator.ui.components.needsCardArtwork
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

// parity: ask.actions
/** Which part of a title to play. All null plays a movie, or continues a show where the person is. */
private data class AskPlayRequest(
  val season: Int?,
  val episode: Int?,
  val episodeTitle: String?,
)

/**
 * The app side of each tool, ported from `AskNavigatorActions.swift`. The
 * tools call in here for search, playback and navigation. Every reply is
 * short plain text for the model.
 *
 * The conversation calls the tools on its main-thread scope; the :core
 * network calls are main safe.
 */
class AskNavigatorActions(
  private val app: AppModel,
  private val settings: AppSettings,
  private val metadataSettings: MetadataSettings,
  override val context: AskContext,
) : AskConversationActions {
  /** Shows a status line, such as "Finding “Dune”", while a tool works. */
  override var onActivity: (String?) -> Unit = {}

  /**
   * Shows a title as soon as a tool picks it, so its card lands while the
   * model is still working, before the reply text below it.
   */
  override var onPicked: (CatalogEntry) -> Unit = {}

  /** Closes the overlay and goes to the destination. */
  override var onDestination: (AskDestination) -> Unit = {}

  /**
   * Titles the tools picked during one reply. The reply shows them as
   * result rows, as the web shows its search results.
   */
  private val picked = mutableListOf<CatalogEntry>()

  // swift reads `app.metadataSettings.client` on each use, so a source change applies at once
  private val metadata: MetadataClient get() = metadataSettings.client

  private val service: JellyfinService? get() = app.service.value

  override fun takePicked(): List<CatalogEntry> {
    val taken = picked.toList()
    picked.clear()
    return taken
  }

  // MARK: tools

  override suspend fun play(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String {
    if (service == null) return "notSignedIn: Playback needs a Jellyfin server. Say they can sign in from Settings."
    val intent = AskPlayRequest(season = season, episode = episode, episodeTitle = episodeTitle)
    val name = title?.trimmed
    if (name == null || isOnScreen(name, year)) {
      context.libraryItem?.let { return play(item = it, catalog = context.title, intent = intent) }
      context.name?.let { return "notInLibrary: $it is not in the library, so it cannot play." }
      return AskToolReply.noTitle
    }
    return when (val lookup = find(name, year, preferLibrary = true)) {
      is Lookup.Found -> play(lookup.entry, intent)
      Lookup.Missing -> AskToolReply.notFound(name)
      Lookup.Failed -> AskToolReply.searchFailed
    }
  }

  override suspend fun open(title: String?, year: Int?): String {
    val name = title?.trimmed
    if (name == null || isOnScreen(name, year)) {
      return context.name?.let { "alreadyOpen: $it is already on screen." } ?: "noTitle: Ask which title to open."
    }
    return when (val lookup = find(name, year, preferLibrary = false)) {
      is Lookup.Found -> {
        open(lookup.entry)
        AskToolReply.opened(lookup.entry.title.name)
      }
      Lookup.Missing -> AskToolReply.notFound(name)
      Lookup.Failed -> AskToolReply.searchFailed
    }
  }

  override suspend fun facts(title: String?, year: Int?, season: Int?, episode: Int?, episodeTitle: String?): String {
    val shown: CatalogTitle
    var entry: CatalogEntry? = null
    val name = title?.trimmed
    if (name != null && !isOnScreen(name, year)) {
      when (val lookup = find(name, year, preferLibrary = false)) {
        is Lookup.Found -> {
          shown = lookup.entry.title
          entry = lookup.entry
        }
        Lookup.Missing -> return AskToolReply.notFound(name)
        Lookup.Failed -> return AskToolReply.searchFailed
      }
    } else {
      shown = context.title ?: return AskToolReply.noTitle
    }
    val episodeName = episodeTitle?.trimmed
    if (shown.kind == CatalogKind.movie || (season == null && episode == null && episodeName == null)) {
      onActivity("Reading about ${shown.name}")
      return AskTitleFacts.sheet(details(shown))
    }
    onActivity("Reading about ${shown.name}")
    // the library first: its names match the files Play starts
    val library = libraryEpisodes(of = entry, onScreen = entry == null)
    AskEpisodeMatcher.pick(
      episodes = library,
      season = season,
      episode = episode,
      name = episodeName,
      title = { it.item.name },
      at = { it.coordinates },
      last = { it.lastEpisodeNumber },
    )?.let { return AskTitleFacts.episodeSheet(show = shown.name, episode = it) }
    // then the provider's list, for shows outside the library
    val full = details(shown)
    val found = AskEpisodeMatcher.pick(
      episodes = full.episodes ?: emptyList(),
      season = season,
      episode = episode,
      name = episodeName,
      title = { it.name },
      at = { it.coordinates },
      last = { it.coordinates.episode },
    ) ?: return AskToolReply.episodeNotFound(full.name, season = season, episode = episode, name = episodeName)
    return AskTitleFacts.episodeSheet(show = full, episode = found)
  }

  override suspend fun setAppearance(mode: String): String {
    val appearance = AppearancePreference.fromRawValue(mode) ?: return "unknownMode"
    settings.setAppearance(appearance)
    return "changed: The app now uses the ${appearance.title.lowercase()} appearance."
  }

  // MARK: search

  /**
   * True when the model named the title on screen instead of leaving the
   * title empty for "it". It often copies the name from the instructions,
   * and a search could then pick another title of that name.
   */
  private fun isOnScreen(raw: String, year: Int?): Boolean {
    val name = context.name ?: return false
    val query = AskTitleQuery.parse(raw, year = year)
    val shownYear = context.title?.year ?: context.libraryItem?.year
    val asked = query.year
    if (asked != null && shownYear != null && abs(asked - shownYear) > 1) return false
    return AskTitleMatcher.normalized(query.name) == AskTitleMatcher.normalized(name)
  }

  private sealed interface Lookup {
    data class Found(val entry: CatalogEntry) : Lookup

    data object Missing : Lookup

    data object Failed : Lookup
  }

  private suspend fun find(raw: String, year: Int?, preferLibrary: Boolean): Lookup {
    val query = AskTitleQuery.parse(raw, year = year)
    onActivity("Finding “${query.name}”")
    return try {
      val results = metadata.searchTitles(query = query.name, library = service)
      var tied = AskTitleMatcher.contenders(query, results.all, preferLibrary = preferLibrary)
      if (tied.size > 1) {
        // search lists movies before shows and has no ratings; the
        // ratings pick "severance" the show over a 2006 film
        tied = rated(tied.take(4))
      }
      val entry = AskTitleMatcher.match(query, tied, preferLibrary = preferLibrary) ?: return Lookup.Missing
      pick(entry)
      Lookup.Found(entry)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (_: Exception) {
      Lookup.Failed
    }
  }

  /** Shows the entry as a result card, once per reply. */
  private fun pick(entry: CatalogEntry) {
    if (picked.any { it.id == entry.id }) return
    picked += entry
    onPicked(entry)
  }

  /** The entries with their full titles, loaded in parallel, in order. */
  private suspend fun rated(entries: List<CatalogEntry>): List<CatalogEntry> = coroutineScope {
    val client = metadata
    entries.map { entry ->
      async {
        val full = runCatchingTitle { client.title(kind = entry.title.kind, imdbID = entry.title.id) }
        entry.copy(title = CatalogTitle.merge(entry.title, full) ?: entry.title)
      }
    }.awaitAll()
  }

  /**
   * The provider's full title, with credits and runtime. Search results
   * carry only a summary.
   */
  private suspend fun details(title: CatalogTitle): CatalogTitle {
    val full = runCatchingTitle { metadata.title(kind = title.kind, imdbID = title.id) }
    return CatalogTitle.merge(title, full) ?: title
  }

  // MARK: destinations

  override fun open(entry: CatalogEntry) {
    // the catalog page swaps itself for the library page when the server
    // has the title, as a Search result does
    onDestination(AskDestination(Route.CatalogTitle(entry), artwork = catalogTitleArtwork(entry.title)))
  }

  private suspend fun play(entry: CatalogEntry, intent: AskPlayRequest): String {
    val itemID = libraryItemID(entry) ?: return AskToolReply.notInLibrary(entry.title.name)
    val item = MediaItem(
      id = itemID,
      kind = if (entry.title.kind == CatalogKind.movie) MediaKind.movie else MediaKind.series,
      name = entry.title.name,
      overview = entry.title.overview,
      year = entry.title.year,
    )
    return play(item = item, catalog = entry.title, intent = intent)
  }

  private suspend fun play(item: MediaItem, catalog: CatalogTitle?, intent: AskPlayRequest): String {
    val service = service ?: return "notSignedIn"
    val season = intent.season
    val episode = intent.episode
    val episodeTitle = intent.episodeTitle
    onActivity("Starting ${item.name}")
    return try {
      coroutineScope {
        // search results carry no logo, so the loading screen showed the name
        // in plain text. look it up as home cards do, while the server
        // resolves what to play.
        val logo = async { logo(catalog) }
        val target: MediaItem
        var label = item.name
        if (item.kind == MediaKind.series && (season != null || episode != null || episodeTitle?.trimmed != null)) {
          // a show is a series id; the player needs the episode's own id
          val episodes = service.loadEpisodes(seriesID = seriesID(item)).filter { it.isPlayable }
          val found = AskEpisodeMatcher.pick(
            episodes = episodes,
            season = season,
            episode = episode,
            name = episodeTitle,
            title = { it.item.name },
            at = { it.coordinates },
            last = { it.lastEpisodeNumber },
          ) ?: return@coroutineScope AskToolReply.episodeNotFound(item.name, season = season, episode = episode, name = episodeTitle?.trimmed)
          target = found.item
          label = "${item.name} S${found.coordinates.season} E${found.coordinates.episode} “${found.item.name}”"
        } else {
          // a show without an episode continues where the person is
          target = service.playTarget(item)
          val s = target.seasonNumber
          val e = target.episodeNumber
          if (item.kind == MediaKind.series && s != null && e != null) label = "${item.name} S$s E$e"
        }
        val logoURL = logo.await()
        val artwork = catalog?.let { PlayerArtwork(backdrop = ArtworkURL.hero(it).firstOrNull(), logo = logoURL) }
        onDestination(AskDestination(Route.Player(target, artwork = artwork)))
        AskToolReply.playing(label)
      }
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (error: Exception) {
      "playFailed: ${item.name} could not start. ${error.localizedMessage.orEmpty()}".trim()
    }
  }

  /**
   * The title's logo, or the one a card lookup finds. The lookup shares
   * Home's cache, so a result card that already found it costs nothing.
   */
  private suspend fun logo(title: CatalogTitle?): String? {
    title ?: return null
    title.logo?.let { return it }
    val client = metadata
    if (!needsCardArtwork(title) || !client.findsCardArtwork) return null
    val key = CardArtworkCache.key(title.kind, title.id, metadataSettings.tmdbRevision.value)
    CardArtworkCache.shared.cached(key)?.let { return it.logo }
    return CardArtworkCache.shared.artwork(key) { runCatchingCancellable { client.cardArtwork(title) }.getOrNull() }?.logo
  }

  /**
   * The library copy of a search result. The cached library index can miss
   * a title the server has (some servers list only part of their library
   * there), so a miss asks the server by IMDb id, as the title page does
   * before it shows Play.
   */
  private suspend fun libraryItemID(entry: CatalogEntry): String? {
    entry.libraryItemID?.let { return it }
    val service = service ?: return null
    return (service.libraryAvailability(entry.title) as? LibraryAvailability.Available)?.itemID
  }

  /** The show's episodes on the server, when it is in the library. */
  private suspend fun libraryEpisodes(of: CatalogEntry?, onScreen: Boolean): List<SeriesEpisode> {
    val service = service ?: return emptyList()
    val series = when {
      of != null -> libraryItemID(of) ?: return emptyList()
      onScreen -> context.libraryItem?.let { seriesID(it) } ?: return emptyList()
      else -> return emptyList()
    }
    return try {
      service.loadEpisodes(seriesID = series)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun seriesID(item: MediaItem): String = if (item.kind == MediaKind.episode) item.seriesID ?: item.id else item.id
}

/** Swift's `try?` around a title load: null on any failure, cancellation still cancels. */
private suspend fun runCatchingTitle(load: suspend () -> CatalogTitle): CatalogTitle? =
  try {
    load()
  } catch (cancel: CancellationException) {
    throw cancel
  } catch (_: Exception) {
    null
  }

/** The text without surrounding spaces, or null when nothing is left. */
private val String.trimmed: String?
  get() = trim().ifEmpty { null }
