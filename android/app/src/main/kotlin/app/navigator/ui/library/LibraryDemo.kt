package app.navigator.ui.library

import app.navigator.core.CatalogKind
import app.navigator.core.ImageRef
import app.navigator.core.LibraryBrowseSource
import app.navigator.core.LibraryContent
import app.navigator.core.LibraryFilterOptions
import app.navigator.core.LibraryGridItem
import app.navigator.core.LibraryLetterIndex
import app.navigator.core.LibraryPage
import app.navigator.core.LibraryQuery
import app.navigator.core.LibrarySort
import app.navigator.core.LibrarySortOrder
import app.navigator.core.LibraryView
import app.navigator.core.LibraryWatchFilter
import kotlin.random.Random
import kotlinx.coroutines.delay

/**
 * A synthetic library for design review and scroll tests, as Swift's
 * `-NavigatorFakeLibrary 10000`. Debug builds only: start the app with an
 * integer extra,
 *
 *     adb shell am start -n app.navigator.android.debug/app.navigator.MainActivity --ei app.navigator.FAKE_LIBRARY 10000
 *
 * and the Library tab shows that many titles from memory, signed in or not.
 * Names are the same on every run, art is a flat color from the title's
 * number, and each page takes 120ms to arrive, so skeleton cells show.
 * Opening a title from it shows an error: the titles are not on a server.
 */
object LibraryDemo {
  const val EXTRA = "app.navigator.FAKE_LIBRARY"
  const val USER = "fake-user"

  /** Titles in the sample library; 0 turns it off. Set once by the activity in debug builds. */
  @Volatile var count: Int = 0

  fun source(): LibraryBrowseSource = FakeLibrarySource(count)
}

/** The color a sample title's flat art draws, from its id: a hue between 0 and 360. */
internal fun fakeHue(id: String): Float = (id.hashCode().toLong().and(0x7fffffff) % 360).toFloat()

private class FakeTitle(
  val number: Int,
  val name: String,
  val year: Int,
  val genre: String,
  val rating: String,
  val series: Boolean,
  /** A box set: its id starts with "fake-box-", and the titles under it are those whose number leaves its number mod 400. */
  val box: Boolean = false,
) {
  val id: String get() = if (box) "fake-box-${number - 100_000}" else "fake-$number"
  val played: Boolean get() = number % 7 == 0
  val favorite: Boolean get() = number % 13 == 0
  val progress: Double? get() = if (number % 11 == 0) 0.2 + (number % 5) * 0.15 else null
  val decade: Int get() = year - year % 10
}

private class FakeLibrarySource(count: Int) : LibraryBrowseSource {
  private val genres = listOf("Action", "Comedy", "Drama", "Horror", "Science Fiction", "Thriller", "Western", "Animation")
  private val ratings = listOf("G", "PG", "PG-13", "R", "TV-14", "TV-MA")
  private val first = listOf("Silent", "Golden", "Last", "Broken", "Hidden", "Iron", "Crimson", "Paper", "Wild", "Distant", "Burning", "Quiet", "Electric", "Hollow", "Midnight")
  private val second = listOf("River", "Empire", "Garden", "Signal", "Harbor", "Winter", "Machine", "Orchard", "Station", "Kingdom", "Letter", "Horizon", "Mirror", "Voyage", "Shadow")
  private val digits = listOf("2", "3", "4", "Returns", "Rising", "Origins")

  /** Every title, in title order. A generator seeded by the position keeps each run the same. */
  private val titles: List<FakeTitle> = run {
    val random = Random(42)
    List(count) { number ->
      val a = first[random.nextInt(first.size)]
      val b = second[random.nextInt(second.size)]
      val suffix = if (random.nextInt(5) == 0) " ${digits[random.nextInt(digits.size)]}" else ""
      // a few titles start with "The", which the server sorts under their next word, as the sort name does.
      val name = if (random.nextInt(6) == 0) "The $a $b$suffix" else "$a $b$suffix"
      val year = 1950 + random.nextInt(75)
      val genre = genres[random.nextInt(genres.size)]
      val rating = ratings[random.nextInt(ratings.size)]
      FakeTitle(
        number = number,
        name = name,
        year = year,
        // no horror film is rated G, so Horror with G is a filter set that matches nothing.
        genre = if (genre == "Horror" && rating == "G") "Comedy" else genre,
        rating = rating,
        series = random.nextInt(4) == 0,
      )
    }.sortedBy { sortName(it.name) }
  }

  /** Box sets for the collections chip, in title order: 40 of them, named after their number's words. */
  private val boxes: List<FakeTitle> = List(40) { index ->
    FakeTitle(
      number = 100_000 + index,
      name = "${first[index % first.size]} ${second[(index * 7) % second.size]} Collection",
      year = 2000 + index % 20,
      genre = "Drama",
      rating = "PG",
      series = false,
      box = true,
    )
  }.sortedBy { sortName(it.name) }

  private fun sortName(name: String) = name.removePrefix("The ").lowercase()

  private fun matches(query: LibraryQuery): List<FakeTitle> {
    if (query.content == LibraryContent.boxSets) {
      val ordered = if (query.sort == LibrarySort.title) boxes else boxes.sortedBy { it.number }
      return if (query.order == LibrarySortOrder.ascending) ordered else ordered.reversed()
    }
    val filters = query.filters
    // a library, a merged chip or a box set holds its own slice of the titles, so the chips differ.
    val scope = when {
      query.libraryID == "fake-movies" || query.content == LibraryContent.movies -> titles.filter { !it.series }
      query.libraryID == "fake-movies-4k" -> titles.filter { !it.series && it.number % 9 == 0 }
      query.libraryID == "fake-shows" || query.content == LibraryContent.shows -> titles.filter { it.series }
      query.libraryID.startsWith("fake-box-") -> {
        val box = query.libraryID.removePrefix("fake-box-").toIntOrNull() ?: 0
        titles.filter { it.number % 400 == box }
      }
      else -> titles
    }
    val kept = scope.filter { title ->
      when (filters.watch) {
        LibraryWatchFilter.all -> true
        LibraryWatchFilter.unwatched -> !title.played
        LibraryWatchFilter.watched -> title.played
        LibraryWatchFilter.inProgress -> title.progress != null
      } &&
        (!filters.favoritesOnly || title.favorite) &&
        (filters.genres.isEmpty() || title.genre in filters.genres) &&
        (filters.decades.isEmpty() || title.decade in filters.decades) &&
        (filters.officialRatings.isEmpty() || title.rating in filters.officialRatings)
    }
    // the other sorts reorder the same titles by a number that does not follow the title.
    val ordered = when (query.sort) {
      LibrarySort.title -> kept
      LibrarySort.dateAdded, LibrarySort.lastPlayed -> kept.sortedBy { it.number }
      LibrarySort.releaseDate -> kept.sortedBy { it.year }
      LibrarySort.rating -> kept.sortedBy { (it.number * 7919) % 101 }
      LibrarySort.runtime -> kept.sortedBy { runtime(it) }
    }
    return if (query.order == LibrarySortOrder.ascending) ordered else ordered.reversed()
  }

  private fun runtime(title: FakeTitle) = 70 + (title.number * 31) % 90

  // two movie libraries, so the merged "Movies" chip shows; one show library, so "TV shows" does not.
  override suspend fun libraryViews(): List<LibraryView> = LibraryView.chips(
    listOf(
      LibraryView.Row("fake-movies", "Movies", "movies"),
      LibraryView.Row("fake-movies-4k", "4K movies", "movies"),
      LibraryView.Row("fake-shows", "Shows", "tvshows"),
      LibraryView.Row("fake-collections", "Collections", "boxsets"),
    ),
  )

  override suspend fun libraryPage(query: LibraryQuery, startIndex: Int, limit: Int): LibraryPage {
    delay(120)
    val all = matches(query)
    val page = all.drop(startIndex).take(limit).map { title ->
      LibraryGridItem(
        id = title.id,
        kind = if (title.series) CatalogKind.series else CatalogKind.movie,
        name = title.name,
        sortName = sortName(title.name),
        year = title.year,
        runtimeMinutes = if (title.series) null else runtime(title),
        officialRating = title.rating,
        image = ImageRef(itemID = title.id, kind = ImageRef.Kind.primary, tag = "fake"),
        isPlayed = title.played,
        progress = title.progress,
        isBoxSet = title.box,
      )
    }
    return LibraryPage(items = page, total = all.size)
  }

  override suspend fun libraryLetterIndex(query: LibraryQuery): LibraryLetterIndex {
    delay(200)
    val names = matches(query.copy(sort = LibrarySort.title, order = LibrarySortOrder.ascending)).map { sortName(it.name) }
    // the counts the server returns: titles whose sort name is below each bound.
    val before = LibraryLetterIndex.bounds.map { bound -> names.count { it < bound } }
    return LibraryLetterIndex(total = names.size, before = before)
  }

  override suspend fun libraryFilterOptions(libraryID: String, content: LibraryContent): LibraryFilterOptions =
    LibraryFilterOptions(genres = genres, years = (1950..2024).toList(), officialRatings = ratings)

  override suspend fun libraryServerVersion(): String? = "10.11.8"

  override fun libraryImageURL(image: ImageRef, maxWidth: Int, quality: Int): String? = "fake://${image.itemID}"
}
