package app.navigator.ui.components

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Imgur answers for a deleted picture with one that says so in words. This
 * turns that answer into a missing file, so the app draws its own stand-in.
 */
internal object DeletedImages : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    // an application interceptor, so this is the address after any redirect.
    val response = chain.proceed(chain.request())
    val url = response.request.url
    if (url.host != "i.imgur.com" || url.pathSegments.lastOrNull() != "removed.png") return response
    return response.newBuilder().code(404).message("Deleted").build()
  }
}
