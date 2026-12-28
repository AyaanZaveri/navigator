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
import app.navigator.core.MetadataClient
import app.navigator.ui.components.LibraryLookup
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
  val metadata = container.metadataSettings
  // the logo and backdrop the catalog page shows, often the provider's, which arrive after the card's art.
  var shownLogo by remember { mutableStateOf<String?>(null) }
  var shownBackdrop by remember { mutableStateOf<String?>(null) }

  // a title the card knows is in the library, or that prefetching found there, opens as the library page
  // from the first frame. opening the catalog page first drew another source's text, held play, and then
  // replaced the whole page.
  val known = if (service == null) null else entry.libraryPageItem
  LaunchedEffect(service) { if (known == null) resolver.resolve(service, metadata.client) }

  val libraryItem = known ?: (resolution as? LibraryLookup.Found)?.item ?: TitlePrefetch.shared.libraryItem(entry.title, service)
  // the card already found out, so the page does not start with a play button it then takes away.
  val missing = resolution == LibraryLookup.Missing ||
    (resolution == null && TitlePrefetch.shared.isMissing(entry.title, service))
  if (libraryItem != null) {
    // the library page is loaded before it takes over, and keeps the art on screen instead of starting
    // over from the server's.
    val shown = artwork ?: TitleArtwork(backdrop = null, logo = null)
    val handoff = shown.copy(logo = shownLogo ?: shown.logo, backdrop = shownBackdrop ?: shown.backdrop)
    LibraryTitleView(item = libraryItem, episode = null, artwork = handoff)
  } else {
    val model: TitleModel = viewModel(key = "title-catalog-${entry.id}") {
      TitleModel(summary = entry.title.mediaSummary, catalog = entry, settings = appContainer.settingsStore)
    }
    TitlePage(
      model = model,
      access = CatalogAccess.of(
        signedIn = service != null,
        failed = resolution == LibraryLookup.Failed,
        availability = if (missing) LibraryAvailability.Missing else null,
      ),
      artwork = artwork,
      onArtwork = { logo, backdrop ->
        shownLogo = logo
        shownBackdrop = backdrop
      },
      retry = { resolver.retry(service, metadata.client) },
    )
  }
}

/** Looks a catalog title up in the signed-in library (`resolveLibraryItem` in Swift). */
internal class CatalogResolver(private val entry: CatalogEntry) : ViewModel() {
  private val _state = MutableStateFlow<LibraryLookup?>(null)

  /** The library's answer. Null while it is looked up. */
  val state: StateFlow<LibraryLookup?> = _state.asStateFlow()

  private var resolvedFor: Int? = null
  private var job: Job? = null

  /** Checks once per server. */
  fun resolve(service: JellyfinService?, metadata: MetadataClient) {
    val key = service?.let { System.identityHashCode(it) } ?: 0
    if (key == resolvedFor) return
    resolvedFor = key
    run(service, metadata)
  }

  /** Checks the library again after a failed check. */
  fun retry(service: JellyfinService?, metadata: MetadataClient) {
    resolvedFor = service?.let { System.identityHashCode(it) } ?: 0
    run(service, metadata)
  }

  private fun run(service: JellyfinService?, metadata: MetadataClient) {
    job?.cancel()
    _state.value = null
    if (service == null) return
    job = viewModelScope.launch {
      _state.value = TitlePrefetch.shared.lookUp(entry.title, service, metadata)
    }
  }
}
