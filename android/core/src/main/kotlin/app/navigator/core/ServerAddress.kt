package app.navigator.core

import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

public object ServerAddress {
  /**
   * The URLs to try for what the user typed, in order. A bare host tries
   * HTTPS, then HTTP, then HTTP on Jellyfin's default port 8096, as the
   * mobile app does. A typed scheme or port is used as given. An address
   * copied from the browser loses its fragment, its query and the web
   * client's `/web` path first, and the full path is tried last.
   */
  public fun candidates(input: String): List<String> {
    // the browser's address bar shows the web client's route, such as
    // http://nas:8096/web/#/home.html, but the api lives above /web.
    var text = input.trim()
    val cut = text.indexOfFirst { it == '#' || it == '?' }
    if (cut >= 0) text = text.substring(0, cut)
    text = text.trimEnd('/')
    val server = withoutWebClient(text)
    // a reverse proxy can also put the server under a folder named web.
    return (urls(server) + urls(text)).distinct()
  }

  private fun urls(text: String): List<String> {
    if (text.isEmpty()) return emptyList()

    if (text.contains("://")) {
      return if (hasHost(text)) listOf(text) else emptyList()
    }

    // swift's split drops empty pieces, so its first piece is the first non-empty one.
    val hasPort = text.split("/").firstOrNull { it.isNotEmpty() }?.contains(":") ?: false
    val urls = mutableListOf("https://$text", "http://$text")
    if (!hasPort) {
      val parts = text.split("/", limit = 2)
      val path = if (parts.size > 1) "/" + parts[1] else ""
      urls.add("http://${parts[0]}:8096$path")
    }
    return urls.filter { hasHost(it) }
  }

  /** The address up to the last `/web` folder in its path, so a sub-path
   * server such as /jellyfin/web/index.html keeps /jellyfin. */
  private fun withoutWebClient(text: String): String {
    val authority = text.indexOf("://").let { if (it < 0) 0 else it + 3 }
    val slash = text.indexOf('/', authority)
    if (slash < 0) return text
    val segments = text.substring(slash).split("/")
    val web = segments.indexOfLast { it.lowercase() == "web" }
    if (web < 0) return text
    return (text.substring(0, slash) + segments.subList(0, web).joinToString("/")).trimEnd('/')
  }

  // swift's URL.host() accepts any scheme; okhttp only parses http and https, so other
  // schemes fall back to java.net.URI.
  private fun hasHost(text: String): Boolean {
    if (text.toHttpUrlOrNull() != null) return true
    val uri = runCatching { URI(text) }.getOrNull() ?: return false
    return !uri.host.isNullOrEmpty() || !uri.rawAuthority.isNullOrEmpty()
  }
}
