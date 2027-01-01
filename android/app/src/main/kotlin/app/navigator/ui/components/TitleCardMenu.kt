package app.navigator.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.CatalogEntry
import app.navigator.core.CatalogTitle
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinService
import app.navigator.core.LibraryAvailability
import app.navigator.core.Lucide
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.PlayerArtwork
import app.navigator.core.Route
import app.navigator.core.libraryAvailability
import app.navigator.platform.LocalHaptics
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.signin.SignInSheet
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * What a held title card offers: Go to and Play for a title, Go to
 * collection for a box set, which has nothing of its own to play.
 */
@Immutable
data class TitleCardTarget(
  /** The title Play resolves and the Go to label names, or null for a collection. */
  val item: MediaItem?,
  /** A Search, catalog or Library title: Play checks that the server has it. */
  val catalog: CatalogEntry? = null,
  /** The art the player's loading screen shows. */
  val artworkTitle: CatalogTitle? = null,
) {
  companion object {
    val collection = TitleCardTarget(item = null)
  }
}

// parity: home.continue-watching-menu
/**
 * Press and hold on a title card, ported from `TitleCardMenu.swift`
 * (mobile DESIGN.md, "Press and hold"): the card lifts with Go to and Play
 * under it ([cardMenuButton]). Poster cards on Home, Search and title pages
 * and every Library cell use this one state, so a hold looks and works the
 * same on all of them. Draw [TitleCardMenuHost] once beside the card for
 * Play's error dialog and the sign-in sheet.
 */
@Stable
class TitleCardMenuState internal constructor() {
  var resolving by mutableStateOf(false)
    internal set
  internal var playError by mutableStateOf<String?>(null)
  internal var showsSignIn by mutableStateOf(false)
  internal var onPlay: () -> Unit = {}

  /** Resolves the title on the server and opens the player. */
  fun play() = onPlay()
}

/** The hold state for [target]; [onOpen] runs before a route opens, as a tap's does. */
@Composable
fun rememberTitleCardMenu(target: TitleCardTarget, onOpen: (() -> Unit)? = null): TitleCardMenuState {
  val inspection = LocalInspectionMode.current
  val container = if (inspection) null else LocalAppContainer.current
  val router = if (inspection) null else LocalAppRouter.current
  val context = LocalContext.current
  val haptics = LocalHaptics.current
  val scope = rememberCoroutineScope()
  val state = remember { TitleCardMenuState() }
  // the latest target and callback, so a recycled cell never plays the title it showed before.
  val currentTarget by rememberUpdatedState(target)
  val currentOnOpen by rememberUpdatedState(onOpen)
  state.onPlay = play@{
    val item = currentTarget.item ?: return@play
    val catalog = currentTarget.catalog
    if (state.resolving || container == null) return@play
    val current = container.appModel.service.value
    if (current == null) {
      currentOnOpen?.invoke()
      state.showsSignIn = true
      return@play
    }
    haptics.play(HapticFeedback.impact)
    state.resolving = true
    scope.launch {
      try {
        // search cards carry catalog ids even when the server has the title.
        val libraryItem = if (catalog == null) item else when (val found = current.libraryAvailability(catalog)) {
          is LibraryAvailability.Available -> catalog.copy(libraryItemID = found.itemID).homeItem
          LibraryAvailability.Missing -> {
            if (container.appModel.service.value?.session == current.session) {
              state.playError = context.getString(R.string.title_not_in_library)
            }
            return@launch
          }
          LibraryAvailability.Unknown -> throw JellyfinService.ServiceError.NoPlayableSource
        }
        val playTarget = current.playTarget(libraryItem)
        if (container.appModel.service.value?.session != current.session) return@launch
        // the player reads the current resume position as it opens the default version.
        // the backdrop already in memory, so the loading screen shows the art the card showed.
        val artwork = (catalog?.title ?: currentTarget.artworkTitle)?.let {
          PlayerArtwork(backdrop = catalogTitleArtwork(it, forPlayback = true).backdrop, logo = it.logo)
        }
        currentOnOpen?.invoke()
        router?.open(Route.Player(playTarget, artwork = artwork))
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (error: Exception) {
        if (container.appModel.service.value?.session == current.session) state.playError = error.message.orEmpty()
      } finally {
        state.resolving = false
      }
    }
  }
  return state
}

/**
 * A title card's press and hold: tap runs [onClick], a hold lifts the card
 * with Go to (the same as a tap) and, for a title, Play.
 */
@Composable
fun Modifier.titleCardMenu(
  state: TitleCardMenuState,
  target: TitleCardTarget,
  onClick: () -> Unit,
  label: String,
  holdScale: Float = CardMenuDefaults.posterHoldScale,
  bottomPadding: Float = CardMenuDefaults.posterBottomPadding,
  onPressBegan: (() -> Unit)? = null,
): Modifier {
  val goTo = stringResource(
    when (target.item?.kind) {
      MediaKind.movie -> R.string.media_card_go_to_movie
      MediaKind.series -> R.string.media_card_go_to_series
      MediaKind.episode -> R.string.media_card_go_to_episode
      null -> R.string.media_card_go_to_collection
    },
  )
  val playLabel = stringResource(R.string.media_card_play)
  return cardMenuButton(
    onClick = onClick,
    label = label,
    onLongClickLabel = stringResource(R.string.media_card_options),
    onClickLabel = stringResource(R.string.media_card_open_hint),
    holdScale = holdScale,
    bottomPadding = bottomPadding,
    onPressBegan = onPressBegan,
    menu = {
      MenuItem(goTo, icon = Lucide.info, onClick = onClick, modifier = Modifier.testTag("poster-menu-details"))
      if (target.item != null) {
        MenuItem(
          playLabel,
          icon = Lucide.play,
          enabled = !state.resolving,
          onClick = state::play,
          modifier = Modifier.testTag("poster-menu-play"),
        )
      }
    },
  )
}

/** Play's error dialog and the sign-in sheet for a held title card. */
@Composable
fun TitleCardMenuHost(state: TitleCardMenuState) {
  state.playError?.let { message ->
    AlertDialog(
      onDismissRequest = { state.playError = null },
      confirmButton = { TextButton(onClick = { state.playError = null }) { Text(stringResource(R.string.media_card_ok)) } },
      title = { Text(stringResource(R.string.media_card_play_failed)) },
      text = { Text(message) },
    )
  }
  SignInSheet(visible = state.showsSignIn, onDismiss = { state.showsSignIn = false })
}
