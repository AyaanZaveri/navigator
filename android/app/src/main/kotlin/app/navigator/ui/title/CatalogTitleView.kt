package app.navigator.ui.title

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.navigator.LocalAppContainer
import app.navigator.appContainer
import app.navigator.core.CatalogEntry
import app.navigator.core.JellyfinService
import app.navigator.core.LibraryAvailability
import app.navigator.core.MediaItem
import app.navigator.core.libraryAvailability
import app.navigator.core.runCatchingCancellable
import app.navigator.ui.components.TitlePrefetch
import app.navigator.ui.components.libraryPageItem
import app.navigator.ui.components.mediaSummary
import app.navigator.ui.navigation.TitleArtwork
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// parity: title.catalog
/**
 * A Search or catalog title, ported from `CatalogTitleView.swift`. It need
 * not be in the library, and there need not be a signed-in server.
 *
 * A title the signed-in library has gets the library title page. Every
 * other title gets the same page from the public catalog: signed out, Play
 * offers sign in; signed in, it says the library does not have the title.
 */
@Composable
internal fun CatalogTitleView(entry: CatalogEntry, artwork: TitleArtwork?) {
  val container = LocalAppContainer.current
  val service by container.appModel.service.collectAsStateWithLifecycle()
  val resolver: CatalogResolver = viewModel(key = "catalog-resolver-${entry.id}") { CatalogResolver(entry) }
  val resolution by resolver.state.collectAsStateWithLifecycle()
  // the logo the catalog page shows, often the provider's, which arrives after the card's art.
  var shownLogo by remember { mutableStateOf<String?>(null) }

  // a title the card knows is in the library, or that prefetching found there, opens as the library page
  // from the first frame. opening the catalog page first drew another source's text, held play, and then
  // replaced the whole page.
  val known = if (service == null) null else entry.libraryPageItem
  LaunchedEffect(service) { if (known == null) resolver.resolve(service) }

  val libraryItem = known ?: resolution.libraryItem ?: TitlePrefetch.shared.libraryItem(entry.title, service)
  // the card already found out, so the page does not start with a play button it then takes away.
  val availability = resolution.availability
    ?: LibraryAvailability.Missing.takeIf { TitlePrefetch.shared.isMissing(entry.title, service) }
  if (libraryItem != null) {
    // the library page keeps the logo on screen instead of starting over from the server's, which would blink.
    val handoff = shownLogo?.let { logo -> (artwork ?: TitleArtwork(backdrop = null, logo = null)).copy(logo = logo) } ?: artwork
    LibraryTitleView(item = libraryItem, episode = null, artwork = handoff)
  } else {
    val model: TitleModel = viewModel(key = "title-catalog-${entry.id}") {
      TitleModel(summary = entry.title.mediaSummary, catalog = entry, settings = appContainer.settingsStore)
    }
    TitlePage(
      model = model,
      access = CatalogAccess.of(signedIn = service != null, failed = resolution.failed, availability = availability),
      artwork = artwork,
      onLogo = { shownLogo = it },
      retry = { resolver.retry(service) },
    )
  }
}

/** Where the library check for a catalog title stands. */
internal data class CatalogResolution(
  val availability: LibraryAvailability? = null,
  val libraryItem: MediaItem? = null,
  val failed: Boolean = false,
)

/** Looks a catalog title up in the signed-in library (`resolveLibraryItem` in Swift). */
internal class CatalogResolver(private val entry: CatalogEntry) : ViewModel() {
  private val _state = MutableStateFlow(CatalogResolution())
  val state: StateFlow<CatalogResolution> = _state.asStateFlow()

  private var resolvedFor: Int? = null
  private var job: Job? = null

  /** Checks once per server. */
  fun resolve(service: JellyfinService?) {
    val key = service?.let { System.identityHashCode(it) } ?: 0
    if (key == resolvedFor) return
    resolvedFor = key
    run(service)
  }

  /** Checks the library again after a failed check. */
  fun retry(service: JellyfinService?) {
    resolvedFor = service?.let { System.identityHashCode(it) } ?: 0
    run(service)
  }

  private fun run(service: JellyfinService?) {
    job?.cancel()
    if (service == null) {
      _state.value = CatalogResolution()
      return
    }
    _state.value = CatalogResolution()
    job = viewModelScope.launch {
      val result = runCatchingCancellable {
        val found = service.libraryAvailability(entry)
        _state.value = CatalogResolution(availability = found)
        (found as? LibraryAvailability.Available)?.let { service.loadItem(it.itemID) }
      }
      result
        .onSuccess { item -> if (item != null) _state.value = _state.value.copy(libraryItem = item) }
        .onFailure { _state.value = _state.value.copy(failed = true) }
    }
  }
}
