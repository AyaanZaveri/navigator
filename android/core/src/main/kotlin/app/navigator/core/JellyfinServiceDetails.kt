package app.navigator.core

import java.text.Normalizer
import java.time.Instant
import kotlin.math.roundToInt
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.userDataApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.LocationType
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto

@Serializable
public data class TitlePerson(
  val id: String,
  val name: String,
  val role: String? = null,
  val credit: String? = null,
  val image: ImageRef? = null,
  val publicImage: String? = null,
) {
  public companion object {
    public fun mergeCast(
      aggregate: List<TitlePerson> = emptyList(),
      regular: List<TitlePerson> = emptyList(),
      names: List<String> = emptyList(),
    ): List<TitlePerson> {
      val ids = mutableMapOf<String, Int>()
      val people = mutableListOf<TitlePerson>()
      for (person in aggregate + regular) {
        val index = ids[person.id]
        if (index != null) {
          val existing = people[index]
          people[index] = existing.copy(
            role = existing.role ?: person.role,
            publicImage = existing.publicImage ?: person.publicImage,
            image = existing.image ?: person.image,
          )
        } else {
          ids[person.id] = people.size
          people.add(person)
        }
      }
      val seen = people.map { it.name.nonBlank?.lowercase() ?: "" }.toMutableSet()
      for (value in names) {
        val name = value.nonBlank ?: continue
        if (!seen.add(name.lowercase())) continue
        people.add(TitlePerson(id = "name:${name.lowercase()}", name = name))
      }
      return people
    }
  }
}

@Serializable
public data class TitleCompany(
  val id: String,
  val name: String,
  val logo: String? = null,
) {
  val logoMark: String?
    get() = Companion.logoMark(name)

  val networkLogo: NetworkLogo?
    get() = NetworkLogo.matching(name)

  public companion object {
    /**
     * The bundled mark key for a credited network name. Hand-picked
     * aliases win; otherwise the names listed in `NetworkMarks.json` match.
     */
    public fun logoMark(name: String): String? {
      val key = matchKey(name)
      if (key.isEmpty()) return null
      return aliases[key] ?: NetworkLogo.markKey(key)
    }

    /**
     * The comparable form of a network name: no case, accents, spaces or
     * punctuation except `+`. "Ici Radio-Canada Télé" becomes
     * "iciradiocanadatele".
     */
    // swift folds case and diacritics with String.folding; decomposing and dropping the
    // combining marks does the same for accented latin letters.
    internal fun matchKey(name: String): String =
      Normalizer.normalize(name, Normalizer.Form.NFD)
        .replace(combiningMarks, "")
        .lowercase()
        .replace(nonKeyCharacters, "")

    private val combiningMarks = Regex("\\p{M}+")
    private val nonKeyCharacters = Regex("[^a-z0-9+]")

    private val aliases: Map<String, String> = mapOf(
      "netflix" to "netflix", "appletv" to "appletvcurrent", "appletvplus" to "appletv", "appletv+" to "appletv",
      "primevideo" to "primevideo", "amazonprimevideo" to "primevideo", "amazonvideo" to "primevideo", "amazon" to "primevideo",
      "hulu" to "hulu", "disney+" to "disneyplus", "disneyplus" to "disneyplus", "hbo" to "hbo", "hbomax" to "hbomaxwordmark",
      "max" to "hbomax",
      "paramount+" to "paramountwordmark", "paramountplus" to "paramountwordmark", "peacock" to "peacockcurrent",
      "peacockpremium" to "peacockcurrent",
      "abc" to "abc", "americanbroadcastingcompany" to "abc", "cbs" to "cbs", "nbc" to "nbc", "fox" to "fox",
      "amc" to "amc", "fx" to "fx", "showtime" to "showtime", "starz" to "starz", "thecw" to "cw", "cw" to "cw",
      "tnt" to "tnt", "mtv" to "mtv", "aande" to "aande", "ae" to "aande",
      "bbc" to "bbc", "bbcone" to "bbc", "bbc1" to "bbc",
      "pbs" to "pbs", "usanetwork" to "usa", "adultswim" to "adultswim", "cartoonnetwork" to "cartoonnetwork",
      "channel4" to "channel4", "itvx" to "itvx", "sky" to "sky", "crunchyroll" to "crunchyroll", "roku" to "roku",
      "therokuchannel" to "roku", "youtube" to "youtube", "youtubetv" to "youtubetv",
    )
  }
}

@Serializable
public data class TitleChapter(
  val index: Int,
  val name: String,
  val positionSeconds: Double,
  val imageTag: String?,
) {
  val id: Int
    get() = index
}

@Serializable
public data class TitleDetails(
  val item: MediaItem,
  val imdbID: String?,
  val tmdbID: Int?,
  @Serializable(with = JellyfinInstantSerializer::class)
  val releaseDate: Instant?,
  @Serializable(with = JellyfinInstantSerializer::class)
  val endDate: Instant?,
  val status: String?,
  val durationSeconds: Double,
  val criticRating: Int?,
  val taglines: List<String>,
  val studios: List<TitleCompany>,
  val people: List<TitlePerson>,
  val chapters: List<TitleChapter>,
  val userData: LibraryUserData,
  val isPlayable: Boolean,
  val metadata: CatalogTitle? = null,
  val rottenTomatoesRating: Int? = null,
) {
  val certification: String?
    get() = metadata?.certification ?: item.officialRating

  val runtimeLabel: String?
    get() = metadata?.runtimeLabel ?: item.runtimeMinutes?.let { "$it min" }

  val overview: String?
    get() = metadata?.overview ?: item.overview

  val genres: List<String>
    get() = metadata?.genres ?: item.genres

  val communityRating: Double?
    get() = metadata?.imdbRating ?: item.communityRating

  val networks: List<TitleCompany>
    get() = metadata?.networks ?: (if (item.kind == MediaKind.series) studios else emptyList())

  val cast: List<TitlePerson>
    get() {
      val libraryCast = people.filter { it.credit == "Actor" || it.credit == "GuestStar" }
      val providerCast = metadata?.people?.filter { it.credit == null || it.credit == "Actor" } ?: emptyList()
      val libraryByName = mutableMapOf<String, TitlePerson>()
      for (person in libraryCast) libraryByName.putIfAbsent(person.name.lowercase(), person)
      val preferred = providerCast.map { person ->
        val fallback = libraryByName[person.name.lowercase()]
        person.copy(role = person.role ?: fallback?.role, image = person.image ?: fallback?.image)
      }
      val providerNames = preferred.map { it.name.lowercase() }.toSet()
      return TitlePerson.mergeCast(
        regular = preferred + libraryCast.filter { it.name.lowercase() !in providerNames },
        names = metadata?.castNames ?: emptyList(),
      )
    }

  val crew: List<TitlePerson>
    get() {
      val libraryCrew = people.filter { it.credit != "Actor" && it.credit != "GuestStar" }
      return (metadata?.people ?: emptyList()).filter { it.credit != null && it.credit != "Actor" } + libraryCrew
    }

  public companion object {
    internal operator fun invoke(dto: BaseItemDto): TitleDetails? {
      val item = JellyfinService.mediaItem(dto) ?: return null
      return TitleDetails(
        item = item,
        imdbID = dto.imdbID,
        tmdbID = dto.providerIds?.entries?.firstOrNull { it.key.lowercase() == "tmdb" }?.value?.toIntOrNull(),
        releaseDate = dto.premiereDate?.jellyfinInstant(),
        endDate = dto.endDate?.jellyfinInstant(),
        status = dto.status,
        durationSeconds = secondsFromTicks(dto.runTimeTicks),
        criticRating = dto.criticRating?.let { value -> if (value in 0f..100f) value.roundToInt() else null },
        taglines = (dto.taglines ?: emptyList()).mapNotNull { it.nonBlank },
        studios = unique(
          (dto.studios ?: emptyList()).mapNotNull { studio ->
            val name = studio.name?.nonBlank ?: return@mapNotNull null
            // the kotlin sdk always has a studio id; swift falls back to the name.
            TitleCompany(id = studio.id.jellyfinId(), name = name)
          },
        ) { it.name.lowercase() },
        people = (dto.people ?: emptyList()).mapNotNull { person ->
          val name = person.name?.nonBlank ?: return@mapNotNull null
          val id = person.id.jellyfinId()
          val art = person.primaryImageTag?.let { ImageRef(itemID = id, kind = ImageRef.Kind.primary, tag = it) }
          TitlePerson(
            id = id,
            name = name,
            role = person.role?.nonBlank,
            // the kotlin sdk reads a missing type as Unknown where swift has nil; both count as crew.
            credit = person.type.serialName,
            image = art,
          )
        },
        chapters = (dto.chapters ?: emptyList()).mapIndexedNotNull { index, chapter ->
          val ticks = chapter.startPositionTicks
          if (ticks < 0) return@mapIndexedNotNull null
          TitleChapter(
            index = index,
            name = chapter.name?.nonBlank ?: "Chapter ${index + 1}",
            positionSeconds = secondsFromTicks(ticks),
            imageTag = chapter.imageTag,
          )
        }.sortedBy { it.positionSeconds },
        userData = LibraryUserData(dto.userData),
        isPlayable = dto.locationType != LocationType.VIRTUAL && item.kind != MediaKind.series,
      )
    }
  }
}

internal val BaseItemDto.imdbID: String?
  get() = providerIds?.entries?.firstOrNull { it.key.lowercase() == "imdb" && it.value?.isIMDbID == true }?.value

internal val BaseItemDto.catalogKind: CatalogKind?
  get() = when (type) {
    BaseItemKind.MOVIE -> CatalogKind.movie
    BaseItemKind.SERIES -> CatalogKind.series
    else -> null
  }

/**
 * Some servers, such as AIOStreams, also list each live channel as a
 * movie. It has nothing a movie has, not even a length, and its picture
 * is a square or wide logo in place of a tall poster.
 */
internal val BaseItemDto.looksLikeLiveChannel: Boolean
  get() = type == BaseItemKind.MOVIE && providerIds.isNullOrEmpty() && productionYear == null && premiereDate == null &&
    runTimeTicks == null && (primaryImageAspectRatio ?: 0.0) >= 1

/**
 * The server's details, with the provider's title, score and cast when
 * [metadata] is given. [hint] is the catalog title the item was found with:
 * its IMDb ID starts the provider's requests at once, instead of after the
 * server's answer.
 */
public suspend fun JellyfinService.loadTitleDetails(
  id: String,
  metadata: MetadataClient? = null,
  hint: CatalogTitle? = null,
): TitleDetails {
  if (metadata == null) return serverDetails(id).first
  val known = hint?.takeIf { it.id.isIMDbID }
  val details = coroutineScope {
    val early = known?.let { async { providerTitle(it.kind, it.id, metadata) } }
    val (server, serverKind) = serverDetails(id)
    val imdb = server.imdbID ?: known?.id
    val kind = serverKind ?: known?.kind
    if (imdb == null || kind == null) return@coroutineScope server
    val provider = if (early != null && imdb == known.id && kind == known.kind) {
      early.await()
    } else {
      early?.cancel()
      providerTitle(kind, imdb, metadata)
    }
    server.copy(metadata = provider.first, rottenTomatoesRating = provider.second)
  }
  currentCoroutineContext().ensureActive()
  return details
}

/** The provider's title with a show's full cast, and the Rotten Tomatoes score. */
private suspend fun providerTitle(kind: CatalogKind, imdbID: String, metadata: MetadataClient): Pair<CatalogTitle?, Int?> =
  coroutineScope {
    val rating = async { runCatchingCancellable { metadata.rottenTomatoesRating(kind = kind, imdbID = imdbID) }.getOrNull() }
    // the cast does not wait for the score, which can be the slower one.
    val title = runCatchingCancellable { metadata.title(kind = kind, imdbID = imdbID) }.getOrNull()
      ?.let { metadata.addingSeriesCast(it) }
    title to rating.await()
  }

private suspend fun JellyfinService.serverDetails(id: String): Pair<TitleDetails, CatalogKind?> {
  val dto = client.libraryApi.getItem(itemId = id.jellyfinUUID(), userId = session.userID.jellyfinUUID()).content
  return (TitleDetails(dto) ?: throw JellyfinService.ServiceError.NoPlayableSource) to dto.catalogKind
}

public suspend fun JellyfinService.loadTitleDetails(
  entry: CatalogEntry,
  metadata: MetadataClient? = null,
  index: JellyfinLibraryIndex? = null,
): TitleDetails? {
  val id = entry.libraryItemID
    ?: findLibraryItem(kind = entry.title.kind, imdbID = entry.title.id, index = index)
    ?: return null
  val details = loadTitleDetails(id = id, metadata = metadata)
  return details.copy(metadata = CatalogTitle.merge(entry.title, details.metadata))
}

public suspend fun JellyfinService.loadRelatedItems(id: String, limit: Int = 12): List<MediaItem> {
  if (limit <= 0) return emptyList()
  val itemUUID = id.jellyfinUUID()
  val result = client.libraryApi.getSimilarItems(
    itemId = itemUUID,
    userId = session.userID.jellyfinUUID(),
    limit = limit,
    fields = JellyfinService.listFields,
  ).content
  // compare in the server's id form, so a dashed id still drops the item itself.
  val ownID = itemUUID.jellyfinId()
  return unique(result.items.mapNotNull { JellyfinService.mediaItem(it) }.filter { it.id != ownID }) { it.id }
}

public fun JellyfinService.chapterImageURL(itemID: String, chapter: TitleChapter, maxWidth: Int): String? {
  val tag = chapter.imageTag ?: return null
  return jellyfinURL(
    session.server,
    "Items/$itemID/Images/Chapter/${chapter.index}",
    listOf("tag" to tag, "maxWidth" to maxWidth.toString()),
  )
}

public suspend fun JellyfinService.setPlayed(played: Boolean, itemID: String): LibraryUserData {
  val itemUUID = itemID.jellyfinUUID()
  val userUUID = session.userID.jellyfinUUID()
  val response = if (played) {
    client.userDataApi.markPlayedItem(itemId = itemUUID, userId = userUUID)
  } else {
    client.userDataApi.markUnplayedItem(itemId = itemUUID, userId = userUUID)
  }
  return LibraryUserData(response.content)
}

public suspend fun JellyfinService.setFavorite(favorite: Boolean, itemID: String): LibraryUserData {
  val itemUUID = itemID.jellyfinUUID()
  val userUUID = session.userID.jellyfinUUID()
  val response = if (favorite) {
    client.userDataApi.markFavoriteItem(itemId = itemUUID, userId = userUUID)
  } else {
    client.userDataApi.unmarkFavoriteItem(itemId = itemUUID, userId = userUUID)
  }
  return LibraryUserData(response.content)
}

public suspend fun JellyfinService.setLike(likes: Boolean?, itemID: String): LibraryUserData {
  val itemUUID = itemID.jellyfinUUID()
  val userUUID = session.userID.jellyfinUUID()
  val response = if (likes != null) {
    client.userDataApi.updateUserItemRating(itemId = itemUUID, userId = userUUID, likes = likes)
  } else {
    client.userDataApi.deleteUserItemRating(itemId = itemUUID, userId = userUUID)
  }
  return LibraryUserData(response.content)
}

/** Mirrors the store build's server-side reset of the saved resume point. */
public suspend fun JellyfinService.removeFromContinueWatching(itemID: String): LibraryUserData {
  val response = client.userDataApi.updateItemUserData(
    itemId = itemID.jellyfinUUID(),
    userId = session.userID.jellyfinUUID(),
    data = UpdateUserItemDataDto(playbackPositionTicks = 0),
  )
  return LibraryUserData(response.content)
}
