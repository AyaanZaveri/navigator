package app.navigator.ui.title

import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.Route

/**
 * Reads a title route from a debug launch value, so UI checks reach a title
 * that Home does not show (`TitleLaunchRoute.swift`):
 * `movie:<item id>`, `series:<item id>` or
 * `episode:<series item id>:<season>:<episode>`. The page loads the rest of
 * the title itself.
 */
// todo(launch route): nothing reads a launch extra yet. wire it in MainActivity for debug builds.
internal object TitleLaunchRoute {
  const val KEY: String = "NavigatorOpenTitle"

  fun route(from: String?): Route? {
    val parts = from?.split(":") ?: return null
    if (parts.size < 2) return null
    val id = parts[1]
    return when (parts[0]) {
      "movie" -> Route.Movie(MediaItem(id = id, kind = MediaKind.movie, name = ""))
      "series" -> Route.Series(MediaItem(id = id, kind = MediaKind.series, name = ""))
      "episode" -> {
        if (parts.size != 4) return null
        val season = parts[2].toIntOrNull() ?: return null
        val episode = parts[3].toIntOrNull() ?: return null
        Route.Episode(series = MediaItem(id = id, kind = MediaKind.series, name = ""), season = season, episode = episode)
      }
      else -> null
    }
  }
}
