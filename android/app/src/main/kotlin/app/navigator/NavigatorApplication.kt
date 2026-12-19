package app.navigator

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader

/**
 * Creates the [AppContainer] once per process, before any activity. It is
 * also Coil's image loader factory, so every `AsyncImage` and
 * `ArtworkImage` shares the container's caches and OkHttp client.
 */
class NavigatorApplication : Application(), SingletonImageLoader.Factory {
  lateinit var container: AppContainer
    private set

  override fun onCreate() {
    super.onCreate()
    container = AppContainer.create(this)
  }

  override fun newImageLoader(context: PlatformContext): ImageLoader = container.imageLoader
}
