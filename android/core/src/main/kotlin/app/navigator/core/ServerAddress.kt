package app.navigator.core

import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

public object ServerAddress {
  /**
   * The URLs to try for what the user typed, in order. A bare host tries
   * HTTPS, then HTTP, then HTTP on Jellyfin's default port 8096, as the
   * mobile app does. A typed scheme or port is used as given.
   */
  public fun candidates(input: String): List<String> {
    var text = input.trim()
    while (text.endsWith("/")) text = text.dropLast(1)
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

  // swift's URL.host() accepts any scheme; okhttp only parses http and https, so other
  // schemes fall back to java.net.URI.
  private fun hasHost(text: String): Boolean {
    if (text.toHttpUrlOrNull() != null) return true
    val uri = runCatching { URI(text) }.getOrNull() ?: return false
    return !uri.host.isNullOrEmpty() || !uri.rawAuthority.isNullOrEmpty()
  }
}
