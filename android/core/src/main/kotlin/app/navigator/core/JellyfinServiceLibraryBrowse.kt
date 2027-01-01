package app.navigator.core

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jellyfin.sdk.api.client.extensions.get
import org.jellyfin.sdk.api.client.extensions.systemApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.QueryFiltersLegacy

/**
 * `/UserViews` rows, read loosely: the SDK's collection type enum fails
 * the whole list on a type it does not know.
 */
@Serializable
internal class LibraryViewRows(
  @SerialName("Items") val items: List<Row>? = null,
) {
  @Serializable
  class Row(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
  )
}

/** A count-only `/Items` reply. */
@Serializable
internal class LibraryCount(
  @SerialName("TotalRecordCount") val total: Int? = null,
)

// Swift conforms JellyfinService to LibraryBrowseSource. A Kotlin extension cannot
// add an interface, so this wraps the service and forwards to the functions below.
public class JellyfinLibraryBrowseSource(private val service: JellyfinService) : LibraryBrowseSource {
  override suspend fun libraryViews(): List<LibraryView> = service.libraryViews()

  override suspend fun libraryPage(query: LibraryQuery, startIndex: Int, limit: Int): LibraryPage =
    service.libraryPage(query, startIndex = startIndex, limit = limit)

  override suspend fun libraryLetterIndex(query: LibraryQuery): LibraryLetterIndex = checkedLetterIndex(query, first = null)

  override suspend fun libraryLetterIndex(query: LibraryQuery, first: String?): LibraryLetterIndex = checkedLetterIndex(query, first)

  /**
   * The counts, vetted: a server that ignores `nameLessThan` returns one number for every letter, and one that
   * ignores the title sort returns a page out of order. Either way a jump would land in the wrong place.
   */
  private suspend fun checkedLetterIndex(query: LibraryQuery, first: String?): LibraryLetterIndex = coroutineScope {
    // the top of the title sort, read beside the counts so the check adds no wait. a page out of order settles it
    // alone and drops the counts: they can take several seconds, and until then the screen shows a rail that cannot jump.
    val ascending = query.copy(sort = LibrarySort.title, order = LibrarySortOrder.ascending)
    // undispatched, so it goes out before the counts take every connection to the server.
    val sample = async(start = CoroutineStart.UNDISPATCHED) {
      service.libraryPage(ascending, startIndex = 0, limit = LibraryLetterIndex.sortSampleMinimum * 3)
    }
    val counts = async { service.libraryLetterIndex(query, first) }
    val page = sample.await()
    if (!LibraryLetterIndex.sortsByName(page.items.map { it.sortName })) throw LibraryLettersUnavailable("The server ignores the title sort.", page.total)
    val index = counts.await()
    if (!index.honorsNameBounds) throw LibraryLettersUnavailable("The server ignores name bounds.", index.total)
    index
  }

  override suspend fun libraryFilterOptions(libraryID: String, content: LibraryContent): LibraryFilterOptions =
    service.libraryFilterOptions(libraryID, content)

  override suspend fun libraryServerVersion(): String? = service.libraryServerVersion()

  override fun libraryImageURL(image: ImageRef, maxWidth: Int, quality: Int): String? = service.libraryImageURL(image, maxWidth, quality)

  private val scope = StartupCache.Scope(service.session)

  override suspend fun savedLibraryViews(): List<LibraryView>? = StartupCache.shared.libraryViews(scope)

  override suspend fun saveLibraryViews(views: List<LibraryView>) {
    // a failed save only means the next visit waits for the server again.
    runCatchingCancellable { StartupCache.shared.saveLibraryViews(views, scope) }
  }

  override suspend fun savedLibraryPage(query: LibraryQuery): LibraryPage? = StartupCache.shared.libraryPage(query, scope)

  override suspend fun saveLibraryPage(page: LibraryPage, query: LibraryQuery) {
    runCatchingCancellable { StartupCache.shared.saveLibraryPage(page, query, scope) }
  }
}

/**
 * The chips the Library tab offers: the merged "Movies" and "TV shows" when there are two or more libraries of a
 * kind, then the movie, show and mixed libraries in the server's order, then the box set libraries.
 */
public suspend fun JellyfinService.libraryViews(): List<LibraryView> {
  val rows = client.get<LibraryViewRows>("/UserViews", queryParameters = mapOf("userId" to session.userID)).content.items.orEmpty()
  return LibraryView.chips(rows.map { LibraryView.Row(id = it.id, name = it.name, collectionType = it.collectionType) })
}

public suspend fun JellyfinService.libraryPage(query: LibraryQuery, startIndex: Int, limit: Int): LibraryPage {
  val items = query.pageQuery(userID = session.userID, startIndex = startIndex, limit = limit)
  val result = client.get<BaseItemDtoQueryResult>("/Items", queryParameters = items.toMap()).content
  val rows = result.items.mapNotNull { JellyfinService.gridItem(it, layout = query.layout) }
  return LibraryPage(items = rows, total = result.totalRecordCount ?: (startIndex + rows.size))
}

/** How many titles match [query]. */
public suspend fun JellyfinService.libraryCount(query: LibraryQuery, nameLessThan: String? = null): Int {
  val items = query.countQuery(userID = session.userID, nameLessThan = nameLessThan)
  return client.get<LibraryCount>("/Items", queryParameters = items.toMap()).content.total ?: 0
}

/**
 * The total and one count per letter, six requests at a time. With [first], the total and the two
 * counts that place that letter go first, so a jump to it waits for three requests, not 27.
 */
public suspend fun JellyfinService.libraryLetterIndex(query: LibraryQuery, first: String? = null): LibraryLetterIndex {
  val bounds = LibraryLetterIndex.bounds
  // six at a time: enough to finish fast, few enough to leave room for pages.
  val gate = Semaphore(6)
  // the counts that place a letter: the bound before it and its own. "#" needs only the first count, and Z only the last.
  val position = first?.let { LibraryLetterIndex.letters.indexOf(it) } ?: -1
  val priority = if (position < 0) emptyList() else listOf(position - 1, position).filter { it in bounds.indices }
  val order = priority + bounds.indices.filter { it !in priority }
  return coroutineScope {
    val total = async { gate.withPermit { libraryCount(query) } }
    val counts = arrayOfNulls<kotlinx.coroutines.Deferred<Int>>(bounds.size)
    for (index in order) counts[index] = async { gate.withPermit { libraryCount(query, nameLessThan = bounds[index]) } }
    LibraryLetterIndex(total = total.await(), before = counts.map { it!!.await() })
  }
}

/**
 * Genres, years and age ratings in one library, from the legacy filters
 * call, which lists all three.
 */
public suspend fun JellyfinService.libraryFilterOptions(libraryID: String, content: LibraryContent = LibraryContent.of(libraryID)): LibraryFilterOptions {
  val parameters = mutableMapOf("userId" to session.userID, "includeItemTypes" to content.itemTypes)
  // a merged chip has no library, so its choices come from every one.
  if (!LibraryView.isMergedID(libraryID)) parameters["parentId"] = libraryID
  val filters = client.get<QueryFiltersLegacy>("/Items/Filters", queryParameters = parameters).content
  return LibraryFilterOptions(
    genres = filters.genres.orEmpty(),
    years = filters.years.orEmpty(),
    officialRatings = filters.officialRatings.orEmpty(),
  )
}

public suspend fun JellyfinService.libraryServerVersion(): String? = client.systemApi.getPublicSystemInfo().content.version

public fun JellyfinService.libraryImageURL(image: ImageRef, maxWidth: Int, quality: Int): String? =
  imageURL(image, maxWidth = maxWidth, quality = quality)

/**
 * A page row as a grid cell. Landscape art is the thumb, else the
 * backdrop, else the poster.
 */
internal fun JellyfinService.Companion.gridItem(dto: BaseItemDto, layout: LibraryLayout): LibraryGridItem? {
  val id = dto.id.jellyfinId()
  val name = dto.name?.nonBlank ?: return null
  // a box set is a cell of its own: it opens a page of its titles, so it takes the movie kind only to have one.
  val boxSet = dto.type == BaseItemKind.BOX_SET
  val kind = if (boxSet) CatalogKind.movie else dto.catalogKind ?: return null
  val primary = dto.imageTags?.get(ImageType.PRIMARY)?.let { ImageRef(itemID = id, kind = ImageRef.Kind.primary, tag = it) }
  val image: ImageRef? = when (layout) {
    LibraryLayout.posters, LibraryLayout.list -> primary
    LibraryLayout.landscape ->
      dto.imageTags?.get(ImageType.THUMB)?.let { ImageRef(itemID = id, kind = ImageRef.Kind.thumb, tag = it) }
        ?: dto.backdropImageTags?.firstOrNull()?.let { ImageRef(itemID = id, kind = ImageRef.Kind.backdrop, tag = it) }
        ?: primary
  }
  val user = dto.userData
  val position = user?.playbackPositionTicks ?: 0L
  return LibraryGridItem(
    id = id,
    kind = kind,
    name = name,
    sortName = dto.sortName,
    year = dto.productionYear,
    runtimeMinutes = dto.runTimeTicks?.let { (it / 600_000_000).toInt() },
    communityRating = dto.communityRating?.toDouble(),
    officialRating = dto.officialRating,
    imdbID = dto.imdbID,
    image = image,
    isPlayed = user?.played ?: false,
    // a show reports how much of it is watched; only a started movie shows a bar.
    progress = if (kind == CatalogKind.movie && position > 0) user?.playedPercentage?.let { it / 100 } else null,
    runTimeTicks = dto.runTimeTicks,
    positionTicks = if (position > 0) position else null,
    isBoxSet = boxSet,
    titleCount = if (boxSet) dto.childCount else null,
  )
}

/**
 * The title page entry for a grid item, as Search builds one for a
 * library match: the catalog's art by IMDb ID, or the server's own
 * with Jellyfin as the metadata source or no IMDb ID.
 */
public fun JellyfinService.catalogEntry(item: LibraryGridItem, libraryArtwork: Boolean): CatalogEntry {
  var title = CatalogTitle(id = item.imdbID ?: item.id, kind = item.kind, name = item.name)
  val imdb = item.imdbID
  val image = item.image
  if (imdb != null && !libraryArtwork) {
    title = title.copy(
      poster = metahubArtwork("poster", size = "small", id = imdb),
      backdrop = metahubArtwork("background", id = imdb),
      logo = metahubArtwork("logo", id = imdb),
    )
  } else if (image != null && image.kind == ImageRef.Kind.primary) {
    title = title.copy(poster = imageURL(image, maxWidth = 780))
  }
  title = title.copy(year = item.year, releaseInfo = item.year?.toString(), certification = item.officialRating)
  return CatalogEntry(title = title, libraryItemID = item.id)
}
