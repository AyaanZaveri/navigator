package app.navigator.core

import java.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

// MARK: Libraries

/** The kind of video a library holds, from its Jellyfin collection type. */
@Serializable
public enum class LibraryKind(public val rawValue: String) {
  @SerialName("movies")
  movies("movies"),

  @SerialName("tvshows")
  tvshows("tvshows"),

  /**
   * A library of movies and shows together, or one with no collection
   * type set.
   */
  @SerialName("mixed")
  mixed("mixed"),

  /** A library of box sets (collections), which the browser lists as posters of their own. */
  @SerialName("boxsets")
  boxsets("boxsets"),
  ;

  public companion object {
    public fun fromRawValue(raw: String): LibraryKind? = entries.firstOrNull { it.rawValue == raw }

    /**
     * The kind for a `/UserViews` collection type, or null for a library the
     * browser does not show yet (music, books, photos, Live TV, playlists,
     * home videos). A box set library is not one of these: [LibraryView.collections] lists it.
     */
    public fun fromCollectionType(collectionType: String?): LibraryKind? =
      when (collectionType?.trim()?.lowercase() ?: "") {
        "movies" -> movies
        "tvshows" -> tvshows
        // a mixed movies and shows library reports no collection type, or
        // "mixed" on newer servers; "folders" is the plain folder library.
        "", "mixed", "unknown", "folders" -> mixed
        else -> null
      }
  }
}

/** One library the user can browse: a Jellyfin user view. */
@Serializable
public data class LibraryView(
  val id: String,
  val name: String,
  val kind: LibraryKind,
) {
  /** One `/UserViews` row, before it is checked. */
  public data class Row(val id: String?, val name: String?, val collectionType: String?)

  /** True for the chips that gather every movie or show across libraries. They have no `parentId`. */
  public val isMerged: Boolean get() = isMergedID(id)

  /** What this chip lists: titles, all movies, all shows, or box sets. */
  public val content: LibraryContent
    get() = when {
      id == allMoviesID -> LibraryContent.movies
      id == allShowsID -> LibraryContent.shows
      kind == LibraryKind.boxsets -> LibraryContent.boxSets
      else -> LibraryContent.titles
    }

  public companion object {
    /** The saved ID of the "Movies" chip, which lists every movie on the server. */
    public const val allMoviesID: String = "all-movies"

    /** The saved ID of the "TV shows" chip, which lists every show on the server. */
    public const val allShowsID: String = "all-shows"

    public fun isMergedID(id: String): Boolean = id == allMoviesID || id == allShowsID

    /**
     * The box set libraries, after [browsable]'s libraries: `/UserViews` rows with the "boxsets"
     * collection type, in the server's order, under the names the server gives them.
     */
    public fun collections(views: List<Row>): List<LibraryView> {
      val seen = mutableSetOf<String>()
      return views.mapNotNull { view ->
        if (view.collectionType?.trim()?.lowercase() != "boxsets") return@mapNotNull null
        val id = view.id?.nonBlank ?: return@mapNotNull null
        val name = view.name?.nonBlank ?: return@mapNotNull null
        if (!seen.add(id)) return@mapNotNull null
        LibraryView(id = id, name = name, kind = LibraryKind.boxsets)
      }
    }

    /**
     * Every chip the Library tab offers, in order: "Movies" and "TV shows" for all titles across libraries,
     * each only when the server has two or more libraries of that kind (one would repeat it), then the
     * libraries in the server's order, then the box set libraries.
     */
    public fun chips(views: List<Row>): List<LibraryView> {
      val libraries = browsable(views)
      val merged = buildList {
        if (libraries.count { it.kind == LibraryKind.movies } >= 2) add(LibraryView(allMoviesID, "Movies", LibraryKind.movies))
        if (libraries.count { it.kind == LibraryKind.tvshows } >= 2) add(LibraryView(allShowsID, "TV shows", LibraryKind.tvshows))
      }
      return merged + libraries + collections(views)
    }

    /**
     * The libraries to offer, in the server's order: movie, show and mixed
     * video libraries with an ID and a name.
     */
    public fun browsable(views: List<Row>): List<LibraryView> {
      val seen = mutableSetOf<String>()
      return views.mapNotNull { view ->
        val id = view.id?.nonBlank ?: return@mapNotNull null
        val name = view.name?.nonBlank ?: return@mapNotNull null
        val kind = LibraryKind.fromCollectionType(view.collectionType) ?: return@mapNotNull null
        if (!seen.add(id)) return@mapNotNull null
        LibraryView(id = id, name = name, kind = kind)
      }
    }
  }
}

// MARK: Content

/** What a query lists, which decides its item types and the choices that make sense for it. */
public enum class LibraryContent(public val itemTypes: String) {
  /** Movies and shows, in one library or in a box set. */
  titles("Movie,Series"),

  /** Every movie on the server: the "Movies" chip. */
  movies("Movie"),

  /** Every show on the server: the "TV shows" chip. */
  shows("Series"),

  /** The box sets of a box set library. */
  boxSets("BoxSet"),
  ;

  /** The sorts that fit: box sets have a name and a date added, nothing else. */
  public val sorts: List<LibrarySort>
    get() = if (this == boxSets) listOf(LibrarySort.title, LibrarySort.dateAdded) else LibrarySort.entries

  /** False for box sets, where watched state, genre, decade and rating filters say nothing. */
  public val offersFilters: Boolean get() = this != boxSets

  public companion object {
    /** The content a saved library ID lists when nothing says otherwise: the merged chips list one kind. */
    public fun of(libraryID: String): LibraryContent = when (libraryID) {
      LibraryView.allMoviesID -> movies
      LibraryView.allShowsID -> shows
      else -> titles
    }
  }
}

// MARK: Sort and filters

/** What the grid sorts by. */
@Serializable
public enum class LibrarySort(public val rawValue: String) {
  @SerialName("title")
  title("title"),

  @SerialName("dateAdded")
  dateAdded("dateAdded"),

  @SerialName("releaseDate")
  releaseDate("releaseDate"),

  @SerialName("rating")
  rating("rating"),

  @SerialName("runtime")
  runtime("runtime"),

  @SerialName("lastPlayed")
  lastPlayed("lastPlayed"),
  ;

  public val label: String
    get() = when (this) {
      title -> "Title"
      dateAdded -> "Date added"
      releaseDate -> "Release date"
      rating -> "Rating"
      runtime -> "Runtime"
      lastPlayed -> "Last played"
    }

  /**
   * The server's `sortBy` values. Ties fall back to the sort name, so a
   * page boundary never splits or repeats titles with equal values.
   */
  public val serverValues: List<String>
    get() = when (this) {
      title -> listOf("SortName")
      dateAdded -> listOf("DateCreated", "SortName")
      // a title with no premiere date still sorts by its year.
      releaseDate -> listOf("PremiereDate", "ProductionYear", "SortName")
      rating -> listOf("CommunityRating", "SortName")
      runtime -> listOf("Runtime", "SortName")
      lastPlayed -> listOf("DatePlayed", "SortName")
    }

  /**
   * The order a sort starts in: A to Z for titles, the newest, highest
   * or longest first for the rest.
   */
  public val defaultOrder: LibrarySortOrder
    get() = if (this == title) LibrarySortOrder.ascending else LibrarySortOrder.descending

  /** The menu label for an order under this sort. */
  public fun orderLabel(order: LibrarySortOrder): String {
    val ascending = order == LibrarySortOrder.ascending
    return when (this) {
      title -> if (ascending) "A to Z" else "Z to A"
      dateAdded, releaseDate, lastPlayed -> if (ascending) "Oldest first" else "Newest first"
      rating -> if (ascending) "Lowest first" else "Highest first"
      runtime -> if (ascending) "Shortest first" else "Longest first"
    }
  }

  /** The orders in menu order: the sort's default first. */
  public val orders: List<LibrarySortOrder>
    get() = if (defaultOrder == LibrarySortOrder.ascending) {
      listOf(LibrarySortOrder.ascending, LibrarySortOrder.descending)
    } else {
      listOf(LibrarySortOrder.descending, LibrarySortOrder.ascending)
    }

  public companion object {
    public fun fromRawValue(raw: String): LibrarySort? = entries.firstOrNull { it.rawValue == raw }
  }
}

@Serializable
public enum class LibrarySortOrder(public val rawValue: String) {
  @SerialName("ascending")
  ascending("ascending"),

  @SerialName("descending")
  descending("descending"),
  ;

  public val serverValue: String
    get() = if (this == ascending) "Ascending" else "Descending"

  public companion object {
    public fun fromRawValue(raw: String): LibrarySortOrder? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** The watched state filter. */
@Serializable
public enum class LibraryWatchFilter(public val rawValue: String) {
  @SerialName("all")
  all("all"),

  @SerialName("unwatched")
  unwatched("unwatched"),

  @SerialName("watched")
  watched("watched"),

  @SerialName("inProgress")
  inProgress("inProgress"),
  ;

  public val label: String
    get() = when (this) {
      all -> "All"
      unwatched -> "Unwatched"
      watched -> "Watched"
      inProgress -> "In progress"
    }

  /** The server's `filters` value, or null for all titles. */
  public val serverValue: String?
    get() = when (this) {
      all -> null
      unwatched -> "IsUnplayed"
      watched -> "IsPlayed"
      inProgress -> "IsResumable"
    }

  public companion object {
    public fun fromRawValue(raw: String): LibraryWatchFilter? = entries.firstOrNull { it.rawValue == raw }
  }
}

/**
 * The filters on one library. Lists are kept sorted, so two equal
 * selections compare and save the same.
 */
@Serializable(with = LibraryFiltersSerializer::class)
public class LibraryFilters(
  public val watch: LibraryWatchFilter = LibraryWatchFilter.all,
  public val favoritesOnly: Boolean = false,
  genres: List<String> = emptyList(),
  decades: List<Int> = emptyList(),
  officialRatings: List<String> = emptyList(),
) {
  public val genres: List<String> = genres.toSet().sorted()

  /** Decade starts, such as 1990. A decade asks for its ten years. */
  public val decades: List<Int> = decades.map { decade(of = it) }.toSet().sorted()
  public val officialRatings: List<String> = officialRatings.toSet().sorted()

  /** True when any filter narrows the library. */
  public val isActive: Boolean get() = this != none

  /** How many filters are on, for the button's label. */
  public val activeCount: Int
    get() = (if (watch == LibraryWatchFilter.all) 0 else 1) + (if (favoritesOnly) 1 else 0) +
      genres.size + decades.size + officialRatings.size

  /** The years the selected decades cover, in order. */
  public val years: List<Int>
    get() = decades.flatMap { (it..it + 9).toList() }

  public fun copy(
    watch: LibraryWatchFilter = this.watch,
    favoritesOnly: Boolean = this.favoritesOnly,
    genres: List<String> = this.genres,
    decades: List<Int> = this.decades,
    officialRatings: List<String> = this.officialRatings,
  ): LibraryFilters = LibraryFilters(watch, favoritesOnly, genres, decades, officialRatings)

  /** Adds or removes one value, keeping the lists sorted. */
  public fun toggleGenre(genre: String): LibraryFilters = copy(genres = genres.toggling(genre))

  public fun toggleDecade(decade: Int): LibraryFilters = copy(decades = decades.toggling(decade(of = decade)))

  public fun toggleOfficialRating(rating: String): LibraryFilters = copy(officialRatings = officialRatings.toggling(rating))

  /**
   * Drops selections the library no longer offers, so a saved filter
   * for a removed genre cannot hide every title.
   */
  public fun keeping(options: LibraryFilterOptions): LibraryFilters {
    val decadeOptions = options.decades.toSet()
    return LibraryFilters(
      watch = watch,
      favoritesOnly = favoritesOnly,
      genres = genres.filter(options.genres::contains),
      decades = decades.filter(decadeOptions::contains),
      officialRatings = officialRatings.filter(options.officialRatings::contains),
    )
  }

  override fun equals(other: Any?): Boolean =
    other is LibraryFilters && watch == other.watch && favoritesOnly == other.favoritesOnly &&
      genres == other.genres && decades == other.decades && officialRatings == other.officialRatings

  override fun hashCode(): Int = listOf(watch, favoritesOnly, genres, decades, officialRatings).hashCode()

  override fun toString(): String =
    "LibraryFilters(watch=$watch, favoritesOnly=$favoritesOnly, genres=$genres, decades=$decades, officialRatings=$officialRatings)"

  public companion object {
    public val none: LibraryFilters = LibraryFilters()

    public fun decade(of: Int): Int = of - ((of % 10) + 10) % 10
  }
}

private fun <T> List<T>.toggling(value: T): List<T> = if (contains(value)) filter { it != value } else this + value

@Serializable
private class LibraryFiltersSurrogate(
  val watch: LibraryWatchFilter = LibraryWatchFilter.all,
  val favoritesOnly: Boolean = false,
  val genres: List<String> = emptyList(),
  val decades: List<Int> = emptyList(),
  val officialRatings: List<String> = emptyList(),
)

/** Writes the same keys Swift's synthesized Codable does, and sorts what it reads. */
internal object LibraryFiltersSerializer : KSerializer<LibraryFilters> {
  override val descriptor: SerialDescriptor = LibraryFiltersSurrogate.serializer().descriptor

  override fun serialize(encoder: Encoder, value: LibraryFilters) {
    encoder.encodeSerializableValue(
      LibraryFiltersSurrogate.serializer(),
      LibraryFiltersSurrogate(value.watch, value.favoritesOnly, value.genres, value.decades, value.officialRatings),
    )
  }

  override fun deserialize(decoder: Decoder): LibraryFilters {
    val saved = decoder.decodeSerializableValue(LibraryFiltersSurrogate.serializer())
    return LibraryFilters(saved.watch, saved.favoritesOnly, saved.genres, saved.decades, saved.officialRatings)
  }
}

/** The filter choices one library offers, from the server. */
public class LibraryFilterOptions(
  genres: List<String>,
  years: List<Int>,
  officialRatings: List<String>,
) {
  public val genres: List<String> = genres.mapNotNull { it.nonBlank }.toSet().sortedWith(StandardCollation)
  public val years: List<Int> = years.filter { it > 0 }.toSet().sorted()
  public val officialRatings: List<String> = officialRatings.mapNotNull { it.nonBlank }.toSet().sortedWith(StandardCollation)

  /** The decades the years fall in, newest first. */
  public val decades: List<Int>
    get() = years.map { LibraryFilters.decade(of = it) }.toSet().sortedDescending()

  override fun equals(other: Any?): Boolean =
    other is LibraryFilterOptions && genres == other.genres && years == other.years && officialRatings == other.officialRatings

  override fun hashCode(): Int = listOf(genres, years, officialRatings).hashCode()

  override fun toString(): String = "LibraryFilterOptions(genres=$genres, years=$years, officialRatings=$officialRatings)"

  public companion object {
    public val empty: LibraryFilterOptions = LibraryFilterOptions(genres = emptyList(), years = emptyList(), officialRatings = emptyList())

    /** "1990s". */
    public fun decadeLabel(decade: Int): String = "${decade}s"
  }
}

/**
 * Swift's `localizedStandardCompare`: case and accent blind, with digit
 * runs compared as numbers, so "PG-13" follows "PG" and "R" comes after both.
 */
internal object StandardCollation : Comparator<String> {
  private val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
  private val chunks = Regex("""\d+|\D+""")

  override fun compare(a: String, b: String): Int {
    val left = chunks.findAll(a).map { it.value }.toList()
    val right = chunks.findAll(b).map { it.value }.toList()
    for (index in 0 until minOf(left.size, right.size)) {
      val x = left[index]
      val y = right[index]
      val result = if (x[0].isDigit() && y[0].isDigit()) {
        x.toBigInteger().compareTo(y.toBigInteger())
      } else {
        collator.compare(x, y)
      }
      if (result != 0) return result
    }
    return left.size.compareTo(right.size)
  }
}

// MARK: Layout

/** How the grid draws each title. */
@Serializable
public enum class LibraryLayout(public val rawValue: String) {
  /** 2:3 posters with the title and year. */
  @SerialName("posters")
  posters("posters"),

  /** 16:9 art with the title under it. */
  @SerialName("landscape")
  landscape("landscape"),

  /** One row per title with a small poster. */
  @SerialName("list")
  list("list"),
  ;

  public val label: String
    get() = when (this) {
      posters -> "Posters"
      landscape -> "Landscape"
      list -> "List"
    }

  /** The image types a page asks for: only what this layout draws. */
  public val imageTypes: List<String>
    get() = when (this) {
      posters, list -> listOf("Primary")
      // landscape art prefers a thumb, then a backdrop, then the poster.
      landscape -> listOf("Thumb", "Backdrop", "Primary")
    }

  public companion object {
    public fun fromRawValue(raw: String): LibraryLayout? = entries.firstOrNull { it.rawValue == raw }
  }
}

// MARK: Query

/**
 * One library's sort, order and filters, and the view that decides which
 * images a page carries.
 */
@Serializable
public data class LibraryQuery(
  val libraryID: String,
  val sort: LibrarySort = LibrarySort.title,
  val order: LibrarySortOrder = LibrarySortOrder.ascending,
  val filters: LibraryFilters = LibraryFilters.none,
  val layout: LibraryLayout = LibraryLayout.posters,
  val content: LibraryContent = LibraryContent.of(libraryID),
) {
  public constructor(libraryID: String, preferences: LibraryPreferences, content: LibraryContent = LibraryContent.of(libraryID)) : this(
    libraryID = libraryID,
    sort = preferences.sort,
    order = preferences.order,
    filters = preferences.filters,
    layout = preferences.layout,
    content = content,
  )

  public constructor(view: LibraryView, preferences: LibraryPreferences) : this(view.id, preferences, view.content)

  /**
   * The parent the server lists under: the library, or the box set whose titles this is. The merged
   * chips have none, so the server lists every library at once.
   */
  public val parentID: String? get() = libraryID.takeUnless { LibraryView.isMergedID(it) }

  /**
   * The part of the query that decides which titles match and in what
   * order. Changing only the layout keeps the count and letter offsets.
   */
  public val resultKey: LibraryQuery
    get() = copy(layout = LibraryLayout.posters)

  /** The `/Items` query for one page. */
  public fun pageQuery(userID: String, startIndex: Int, limit: Int = pageSize): List<Pair<String, String>> =
    common(userID) + listOf(
      "startIndex" to maxOf(0, startIndex).toString(),
      "limit" to maxOf(0, limit).toString(),
      "enableTotalRecordCount" to "true",
      "enableUserData" to "true",
      "enableImages" to "true",
      "imageTypeLimit" to "1",
      "enableImageTypes" to layout.imageTypes.joinToString(","),
      // only box sets ask for a count: the server counts each row's titles, too slow for a page of movies or shows.
      "fields" to if (content == LibraryContent.boxSets) "$fields,ChildCount" else fields,
    )

  /**
   * The `/Items` query that counts matches, optionally only those whose
   * sort name sorts before [nameLessThan].
   */
  public fun countQuery(userID: String, nameLessThan: String? = null): List<Pair<String, String>> {
    val items = common(userID) + listOf(
      "limit" to "0",
      "enableTotalRecordCount" to "true",
      "enableUserData" to "false",
      "enableImages" to "false",
    )
    return if (nameLessThan != null) items + ("nameLessThan" to nameLessThan) else items
  }

  private fun common(userID: String): List<Pair<String, String>> {
    val items = mutableListOf("userId" to userID)
    parentID?.let { items.add("parentId" to it) }
    items += listOf(
      "recursive" to "true",
      "includeItemTypes" to content.itemTypes,
      // a movie library can group films into their collections; the
      // grid lists every film.
      "collapseBoxSetItems" to "false",
      "sortBy" to sort.serverValues.joinToString(","),
      "sortOrder" to order.serverValue,
    )
    // box sets have no watched state, genres, years or ratings of their own, so no saved filter reaches the server.
    if (!content.offersFilters) return items
    val filterValues = mutableListOf<String>()
    filters.watch.serverValue?.let { filterValues.add(it) }
    if (filters.favoritesOnly) filterValues.add("IsFavorite")
    if (filterValues.isNotEmpty()) items.add("filters" to filterValues.joinToString(","))
    // jellyfin splits list values on "|", so a genre with a comma stays whole.
    if (filters.genres.isNotEmpty()) items.add("genres" to filters.genres.joinToString("|"))
    if (filters.decades.isNotEmpty()) items.add("years" to filters.years.joinToString(","))
    if (filters.officialRatings.isNotEmpty()) items.add("officialRatings" to filters.officialRatings.joinToString("|"))
    return items
  }

  public companion object {
    /** The page size: about three screens of posters on a phone. */
    public const val pageSize: Int = 60
    public const val itemTypes: String = "Movie,Series"
    public const val fields: String = "SortName,PrimaryImageAspectRatio,ProviderIds"
  }
}

// MARK: Preferences

/** What one user chose for one library. Saved per user and library. */
@Serializable
public data class LibraryPreferences(
  val sort: LibrarySort = LibrarySort.title,
  val order: LibrarySortOrder = sort.defaultOrder,
  val filters: LibraryFilters = LibraryFilters.none,
  val layout: LibraryLayout = LibraryLayout.posters,
) {
  /** Picks a sort in its default order, as the menu does. */
  public fun select(sort: LibrarySort): LibraryPreferences =
    if (sort == this.sort) this else copy(sort = sort, order = sort.defaultOrder)

  public companion object {
    public val defaults: LibraryPreferences = LibraryPreferences()
  }
}

/**
 * Saves [LibraryPreferences] and the selected library in the settings
 * store. A value that cannot be read falls back to the defaults.
 */
public class LibraryPreferencesStore(private val defaults: SettingsStore) {
  public fun preferences(userID: String, libraryID: String): LibraryPreferences {
    val data = defaults.getBytes(key(userID, libraryID)) ?: return LibraryPreferences.defaults
    return runCatching { NavigatorJson.decodeFromString<LibraryPreferences>(data.decodeToString()) }
      .getOrDefault(LibraryPreferences.defaults)
  }

  public fun save(preferences: LibraryPreferences, userID: String, libraryID: String) {
    val text = runCatching { NavigatorJson.encodeToString(preferences) }.getOrNull() ?: return
    defaults.setBytes(key(userID, libraryID), text.encodeToByteArray())
  }

  public fun selectedLibraryID(userID: String): String? = defaults.getString("$selectedPrefix.$userID")

  public fun setSelectedLibraryID(id: String, userID: String) {
    defaults.setString("$selectedPrefix.$userID", id)
  }

  /**
   * The server version last seen for this user, so the first frame knows whether the A to Z rail
   * can count names without waiting on a request. Null before the first visit.
   */
  public fun serverVersion(userID: String): String? = defaults.getString("$versionPrefix.$userID")

  public fun setServerVersion(version: String?, userID: String) {
    if (version != null) defaults.setString("$versionPrefix.$userID", version)
  }

  /**
   * Whether this server answered the letter counts and the title sort honestly the last time it was
   * checked, by server address. Null before the first check, so the rail holds its place until then.
   */
  public fun honorsLetters(server: String): Boolean? = defaults.getString("$lettersPrefix.${server.trimEnd('/').lowercase()}")?.let { it == "1" }

  public fun setHonorsLetters(honors: Boolean, server: String) {
    defaults.setString("$lettersPrefix.${server.trimEnd('/').lowercase()}", if (honors) "1" else "0")
  }

  public companion object {
    // versioned, so a later shape change can start over instead of misreading.
    public const val prefix: String = "library.prefs.v1"
    public const val selectedPrefix: String = "library.selected.v1"
    public const val versionPrefix: String = "library.serverVersion.v1"
    public const val lettersPrefix: String = "library.letters.v1"

    public fun key(userID: String, libraryID: String): String = "$prefix.$userID.$libraryID"
  }
}

// MARK: Grid items

/**
 * A title as one grid cell draws it. Kept small, so a 10,000-title
 * library stays a few megabytes in memory.
 */
@Serializable(with = LibraryGridItemSerializer::class)
public class LibraryGridItem(
  public val id: String,
  public val kind: CatalogKind,
  public val name: String,
  sortName: String? = null,
  public val year: Int? = null,
  public val runtimeMinutes: Int? = null,
  public val communityRating: Double? = null,
  officialRating: String? = null,
  public val imdbID: String? = null,
  /**
   * The art the current layout asked for: the poster, or for landscape
   * the thumb, else the backdrop, else the poster.
   */
  public val image: ImageRef? = null,
  public val isPlayed: Boolean = false,
  progress: Double? = null,
  /**
   * The server's run time and resume point, in 100 ns ticks, for the
   * time left of a started title.
   */
  public val runTimeTicks: Long? = null,
  public val positionTicks: Long? = null,
  /** True for a box set: the cell opens a page of its titles, not a title page. */
  public val isBoxSet: Boolean = false,
  /** How many titles a box set holds, for its list row, or null when the server did not say. */
  public val titleCount: Int? = null,
) {
  public val sortName: String = sortName?.nonBlank ?: name
  public val officialRating: String? = officialRating?.nonBlank

  /** How far a started title is, from 0 to 1, or null when not started. */
  public val progress: Double? = progress?.takeIf { it > 0 && it < 1 }

  /**
   * "33m left" and "33 minutes left" for a started title, rounded up to
   * the minute as Continue Watching does, or null when it is not started
   * or its length is unknown.
   */
  public val timeLeft: TimeLeft.Label?
    get() {
      val total = runTimeTicks
      val position = positionTicks
      if (progress == null || total == null || position == null || total <= position) return null
      val seconds = (total - position) / 10_000_000.0
      return TimeLeft.format(maxOf(1, kotlin.math.ceil(seconds / 60).toInt()))
    }

  /**
   * The list row's second line: the year, then the runtime for a movie
   * or the age rating for a show (or a movie with no runtime).
   */
  public val listDetail: String
    get() {
      val parts = mutableListOf<String>()
      year?.let { parts.add(it.toString()) }
      val minutes = runtimeMinutes
      val rating = officialRating
      if (kind == CatalogKind.movie && minutes != null && minutes > 0) {
        parts.add(runtime(minutes))
      } else if (rating != null) {
        parts.add(rating)
      }
      return parts.joinToString(" · ")
    }

  override fun equals(other: Any?): Boolean =
    other is LibraryGridItem && id == other.id && kind == other.kind && name == other.name &&
      sortName == other.sortName && year == other.year && runtimeMinutes == other.runtimeMinutes &&
      communityRating == other.communityRating && officialRating == other.officialRating &&
      imdbID == other.imdbID && image == other.image && isPlayed == other.isPlayed && progress == other.progress &&
      runTimeTicks == other.runTimeTicks && positionTicks == other.positionTicks && isBoxSet == other.isBoxSet &&
      titleCount == other.titleCount

  override fun hashCode(): Int =
    listOf(id, kind, name, sortName, year, runtimeMinutes, communityRating, officialRating, imdbID, image, isPlayed, progress, runTimeTicks, positionTicks, isBoxSet, titleCount).hashCode()

  override fun toString(): String = "LibraryGridItem(id=$id, name=$name, kind=$kind)"

  public companion object {
    /** "2h 39m", "45m". */
    public fun runtime(minutes: Int): String {
      val hours = minutes / 60
      val rest = minutes % 60
      if (hours == 0) return "${rest}m"
      return if (rest == 0) "${hours}h" else "${hours}h ${rest}m"
    }
  }
}

@Serializable
private class LibraryGridItemSurrogate(
  val id: String,
  val kind: CatalogKind,
  val name: String,
  val sortName: String,
  val year: Int? = null,
  val runtimeMinutes: Int? = null,
  val communityRating: Double? = null,
  val officialRating: String? = null,
  val imdbID: String? = null,
  val image: ImageRef? = null,
  val isPlayed: Boolean = false,
  val progress: Double? = null,
  val runTimeTicks: Long? = null,
  val positionTicks: Long? = null,
  val isBoxSet: Boolean = false,
  val titleCount: Int? = null,
)

/** The cell's values under the keys Swift's synthesized Codable writes. */
internal object LibraryGridItemSerializer : KSerializer<LibraryGridItem> {
  override val descriptor: SerialDescriptor = LibraryGridItemSurrogate.serializer().descriptor

  override fun serialize(encoder: Encoder, value: LibraryGridItem) {
    encoder.encodeSerializableValue(
      LibraryGridItemSurrogate.serializer(),
      LibraryGridItemSurrogate(
        id = value.id, kind = value.kind, name = value.name, sortName = value.sortName, year = value.year,
        runtimeMinutes = value.runtimeMinutes, communityRating = value.communityRating, officialRating = value.officialRating,
        imdbID = value.imdbID, image = value.image, isPlayed = value.isPlayed, progress = value.progress,
        runTimeTicks = value.runTimeTicks, positionTicks = value.positionTicks, isBoxSet = value.isBoxSet, titleCount = value.titleCount,
      ),
    )
  }

  override fun deserialize(decoder: Decoder): LibraryGridItem {
    val saved = decoder.decodeSerializableValue(LibraryGridItemSurrogate.serializer())
    return LibraryGridItem(
      id = saved.id, kind = saved.kind, name = saved.name, sortName = saved.sortName, year = saved.year,
      runtimeMinutes = saved.runtimeMinutes, communityRating = saved.communityRating, officialRating = saved.officialRating,
      imdbID = saved.imdbID, image = saved.image, isPlayed = saved.isPlayed, progress = saved.progress,
      runTimeTicks = saved.runTimeTicks, positionTicks = saved.positionTicks, isBoxSet = saved.isBoxSet, titleCount = saved.titleCount,
    )
  }
}

/** One page of a library query. */
@Serializable
public data class LibraryPage(
  val items: List<LibraryGridItem>,
  val total: Int,
)

/** The first page of a library as it last loaded, with the query it answers. */
@Serializable
private class SavedLibraryPage(val query: LibraryQuery, val page: LibraryPage)

public suspend fun StartupCache.libraryViews(scope: StartupCache.Scope, now: Instant = Instant.now()): List<LibraryView>? =
  screen("library", ListSerializer(LibraryView.serializer()), scope, now)

public suspend fun StartupCache.saveLibraryViews(views: List<LibraryView>, scope: StartupCache.Scope, now: Instant = Instant.now()): Unit =
  saveScreen(views, "library", ListSerializer(LibraryView.serializer()), scope, now)

/** The first page saved for this library, when it answers the same query. */
// one page for each library: another sort or filter is another list, and its page takes the place of this one.
public suspend fun StartupCache.libraryPage(query: LibraryQuery, scope: StartupCache.Scope, now: Instant = Instant.now()): LibraryPage? =
  screen("library.${query.libraryID}", SavedLibraryPage.serializer(), scope, now)?.takeIf { it.query == query }?.page

public suspend fun StartupCache.saveLibraryPage(
  page: LibraryPage,
  query: LibraryQuery,
  scope: StartupCache.Scope,
  now: Instant = Instant.now(),
): Unit = saveScreen(SavedLibraryPage(query, page), "library.${query.libraryID}", SavedLibraryPage.serializer(), scope, now)

// MARK: Letter index

/**
 * Where each letter starts in a title-sorted library, from one count per
 * letter (`nameLessThan`). The server compares lowercased sort names, so
 * "The Matrix" counts under M.
 */
/**
 * The server answered, but its answers cannot place a letter: it ignores name bounds or the title
 * sort. The screen leaves the A to Z rail out rather than show one that jumps to the wrong place.
 */
public class LibraryLettersUnavailable(message: String, public val total: Int) : Exception(message)

public class LibraryLetterIndex(total: Int, before: List<Int>) {
  public val total: Int = maxOf(0, total)

  /** How many titles sort before each of A to Z, in order. */
  public val before: List<Int>

  // counts are clamped to the total and made non-decreasing, so a count that
  // changed between two requests cannot produce a jump backwards.
  init {
    var running = 0
    this.before = (0 until 26).map { index ->
      val value = if (index < before.size) before[index] else running
      running = maxOf(running, minOf(this.total, maxOf(0, value)))
      running
    }
  }

  /** Titles that sort before [letter]: 0 for "#". */
  private fun start(letter: String): Int {
    val position = letters.indexOf(letter)
    return if (position <= 0) 0 else before[position - 1]
  }

  /** Titles that sort before the letter after [letter]: the total for Z. */
  private fun end(letter: String): Int {
    val position = letters.indexOf(letter)
    if (position < 0) return total
    return if (position < 26) before[position] else total
  }

  /**
   * The index of the first title under [letter] in this order. Ascending,
   * "#" is 0; descending, Z is 0.
   */
  public fun offset(of: String, order: LibrarySortOrder): Int {
    val value = if (order == LibrarySortOrder.ascending) start(of) else total - end(of)
    return maxOf(0, minOf(maxOf(0, total - 1), value))
  }

  /**
   * False when the counts look like a server that ignores `nameLessThan`: with more than one title,
   * every bound returns the same number, and that number is 0 or the whole library. A real library
   * has letters that split its titles, so the counts differ somewhere.
   */
  public val honorsNameBounds: Boolean
    get() {
      if (total <= 1) return true
      val same = before.all { it == before.first() }
      return !(same && (before.first() == 0 || before.first() == total))
    }

  /** True when some title sorts under [letter]. */
  public fun hasTitles(letter: String): Boolean = end(letter) > start(letter)

  /** The letter the title at [index] sorts under, in this order. */
  public fun letter(at: Int, order: LibrarySortOrder): String {
    val position = if (order == LibrarySortOrder.ascending) at else total - 1 - at
    for (letter in letters.reversed()) {
      if (hasTitles(letter) && start(letter) <= position) return letter
    }
    return letters[0]
  }

  override fun equals(other: Any?): Boolean = other is LibraryLetterIndex && total == other.total && before == other.before

  override fun hashCode(): Int = 31 * total + before.hashCode()

  override fun toString(): String = "LibraryLetterIndex(total=$total, before=$before)"

  public companion object {
    /** "#" then A to Z. */
    public val letters: List<String> = listOf("#") + ('A'..'Z').map { it.toString() }

    /** The `nameLessThan` value for each count: "a" to "z". */
    public val bounds: List<String> get() = letters.drop(1).map { it.lowercase() }

    /**
     * Jellyfin 10.11.0 to 10.11.2 compare only the first character of a
     * name bound, so their counts land on the wrong titles. Other versions,
     * and an unknown one, are fine.
     */
    // a page this short says too little about the order, so it passes.
    public const val sortSampleMinimum: Int = 8

    // a few neighbors can swap on culture-aware ordering; a server that ignores the sort swaps most of them.
    private const val sortSampleTolerance: Double = 0.1

    /**
     * Whether a page asked for in title order came back in title order. [names] are the sort names of
     * a page read from the top. Pairs the wrong way round may be up to a tenth of all pairs. A page
     * under [sortSampleMinimum] titles is not judged.
     */
    public fun sortsByName(names: List<String>, order: LibrarySortOrder = LibrarySortOrder.ascending): Boolean {
      if (names.size < sortSampleMinimum) return true
      val lowered = names.map { it.lowercase() }
      val pairs = lowered.size - 1
      val reversed = (0 until pairs).count { index ->
        val compared = lowered[index].compareTo(lowered[index + 1])
        if (order == LibrarySortOrder.ascending) compared > 0 else compared < 0
      }
      return reversed <= pairs * sortSampleTolerance
    }

    public fun supportsNameBounds(serverVersion: String?): Boolean {
      val parts = serverVersion?.split(".")?.mapNotNull { it.toIntOrNull() } ?: return true
      if (parts.size < 3) return true
      return !(parts[0] == 10 && parts[1] == 11 && parts[2] in 0..2)
    }
  }
}

// MARK: Source

/**
 * Where the library browser reads from: the Jellyfin server, or a
 * synthetic library in debug builds.
 */
public interface LibraryBrowseSource {
  /** The libraries the user can browse. */
  public suspend fun libraryViews(): List<LibraryView>

  /** One page, with the total match count. */
  public suspend fun libraryPage(query: LibraryQuery, startIndex: Int, limit: Int): LibraryPage

  /** How many titles sort before each of A to Z under [query]. */
  public suspend fun libraryLetterIndex(query: LibraryQuery): LibraryLetterIndex

  /**
   * The same counts, asking for [first]'s two counts before the rest, so a jump to that letter
   * can run as soon as they land. A source with no order to change ignores [first].
   */
  public suspend fun libraryLetterIndex(query: LibraryQuery, first: String?): LibraryLetterIndex = libraryLetterIndex(query)

  /** The genres, years and ratings one library offers. A merged chip has no library: it asks for its [content] everywhere. */
  public suspend fun libraryFilterOptions(libraryID: String, content: LibraryContent = LibraryContent.of(libraryID)): LibraryFilterOptions

  /** The server's version, such as "10.11.3". */
  public suspend fun libraryServerVersion(): String?

  /** A sized image URL for a grid cell. */
  public fun libraryImageURL(image: ImageRef, maxWidth: Int, quality: Int): String?

  // a synthetic library has nothing to wait for, so it keeps nothing.
  /** The libraries of the last visit, to show until the server answers. */
  public suspend fun savedLibraryViews(): List<LibraryView>? = null

  public suspend fun saveLibraryViews(views: List<LibraryView>) {}

  /** The first page [query] had the last time. */
  public suspend fun savedLibraryPage(query: LibraryQuery): LibraryPage? = null

  public suspend fun saveLibraryPage(page: LibraryPage, query: LibraryQuery) {}
}
