package app.navigator.ui.downloads

import app.navigator.core.DownloadArtwork
import app.navigator.core.DownloadPreviewSample
import app.navigator.core.DownloadState
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind

/**
 * Sample downloads for reviewing the Downloads design without a server,
 * ported from `DownloadDemo.swift`. Start a debug build with
 * `adb shell am start -n app.navigator.android.debug/app.navigator.MainActivity --ez NavigatorDemoDownloads true`.
 * The samples live in memory only and use public Cinemeta artwork.
 * Transfers move on their own.
 */
object DownloadDemo {
  /** The intent extra that turns the samples on, as the swift launch argument. */
  const val EXTRA = "NavigatorDemoDownloads"

  private const val GIGABYTE = 1_000_000_000L

  // the same titles and states as swift, so both apps can be compared side by side.
  val samples: List<DownloadPreviewSample>
    get() = listOf(
      movie(
        "tt15398776", "Oppenheimer", year = 2023, genres = listOf("Drama", "History"), minutes = 180,
        bytes = 21 * GIGABYTE, watched = 0.64, version = "2160p HEVC Dolby Vision Atmos",
        overview = "The physicist who led the Manhattan Project faces what his work has made.",
      ),
      episode(
        "tt2297757", "Nathan for You", genres = listOf("Comedy"), season = 1, number = 1, name = "Yogurt Shop/Pizzeria",
        overview = "Nathan tries a bold menu idea to bring customers back to a frozen yogurt shop.", minutes = 22, bytes = 410_000_000, isPlayed = true,
      ),
      episode(
        "tt2297757", "Nathan for You", genres = listOf("Comedy"), season = 1, number = 2, name = "Santa/Petting Zoo",
        overview = "A mall Santa and a petting zoo each get an unusual plan to stand out.", minutes = 22, bytes = 395_000_000, watched = 0.3,
      ),
      movie(
        "tt16311594", "F1", year = 2025, genres = listOf("Action", "Drama"), minutes = 155,
        bytes = 14 * GIGABYTE, version = "2160p HEVC HDR10 Atmos",
        overview = "A veteran driver comes back to Formula 1 to race beside a young teammate.",
      ),
      episode(
        "tt11280740", "Severance", genres = listOf("Thriller", "Drama"), season = 2, number = 1, name = "Hello, Ms. Cobel",
        overview = "Mark returns to the severed floor and finds that much has changed.", minutes = 56, bytes = 2_400_000_000, isPlayed = true,
      ),
      episode(
        "tt11280740", "Severance", genres = listOf("Thriller", "Drama"), season = 2, number = 2, name = "Goodbye, Mrs. Selvig",
        overview = "The team starts a new project while questions about the reintegration grow.", minutes = 49, bytes = 2_100_000_000, watched = 0.42,
      ),
      episode(
        "tt14452776", "The Bear", genres = listOf("Comedy", "Drama"), season = 3, number = 1, name = "Tomorrow",
        overview = "Carmy looks back at the kitchens that shaped him as the restaurant opens.", minutes = 37, bytes = 1_300_000_000,
        state = DownloadState.paused, received = 0.48,
      ),
      episode(
        "tt11280740", "Severance", genres = listOf("Thriller", "Drama"), season = 2, number = 3, name = "Who Is Alive?",
        overview = "An off-site exercise tests the team in ways nobody expected.", minutes = 52, bytes = 2_300_000_000,
        state = DownloadState.transferring, received = 0.35, watched = 0.3,
      ),
      movie(
        "tt15239678", "Dune: Part Two", year = 2024, genres = listOf("Science Fiction", "Adventure"), minutes = 166,
        bytes = 18 * GIGABYTE, state = DownloadState.transferring, received = 0.62, version = "2160p HEVC Dolby Vision Atmos",
        overview = "Paul Atreides joins the Fremen and moves against the house that destroyed his family.",
      ),
    )

  private fun artwork(imdb: String): Map<DownloadArtwork, String> = listOf(
    DownloadArtwork.poster to "poster",
    DownloadArtwork.backdrop to "background",
    DownloadArtwork.logo to "logo",
  ).associate { (kind, path) -> kind to "https://images.metahub.space/$path/medium/$imdb/img" }

  private fun movie(
    imdb: String, name: String, year: Int, genres: List<String>, minutes: Int, bytes: Long,
    state: DownloadState = DownloadState.ready, received: Double = 1.0, watched: Double = 0.0,
    version: String, overview: String,
  ) = DownloadPreviewSample(
    item = MediaItem(id = "demo-$imdb", kind = MediaKind.movie, name = name, overview = overview, year = year, runtimeMinutes = minutes, genres = genres),
    state = state, expectedBytes = bytes, received = received, bytesPerSecond = bytes / 90.0,
    durationSeconds = minutes * 60.0, watched = watched, technicalLine = version, artwork = artwork(imdb),
  )

  private fun episode(
    imdb: String, show: String, genres: List<String>, season: Int, number: Int, name: String,
    overview: String, minutes: Int, bytes: Long, state: DownloadState = DownloadState.ready, received: Double = 1.0,
    watched: Double = 0.0, isPlayed: Boolean = false,
  ) = DownloadPreviewSample(
    item = MediaItem(
      id = "demo-$imdb-$season-$number", kind = MediaKind.episode, name = name, overview = overview, runtimeMinutes = minutes,
      genres = genres, seriesID = "demo-$imdb", seriesName = show, seasonNumber = season, episodeNumber = number,
    ),
    state = state, expectedBytes = bytes, received = received, bytesPerSecond = bytes / 90.0,
    durationSeconds = minutes * 60.0, watched = watched, isPlayed = isPlayed,
    technicalLine = "1080p H.264 AAC",
    artwork = artwork(imdb) + (DownloadArtwork.still to "https://episodes.metahub.space/$imdb/$season/$number/w780.jpg"),
  )
}
