package app.navigator.ui.settings

import androidx.compose.foundation.layout.fillMaxSize
import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.navigator.BuildConfig
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.appContainer
import app.navigator.ask.AskAvailability
import app.navigator.core.AppModel
import app.navigator.core.AppSettings
import app.navigator.core.AppearancePreference
import app.navigator.core.HapticFeedback
import app.navigator.core.InMemorySecureStore
import app.navigator.core.InMemorySettingsStore
import app.navigator.core.JellyfinService
import app.navigator.core.KeychainStore
import app.navigator.core.MetadataPreferences
import app.navigator.core.MetadataProvider
import app.navigator.core.MetadataSettings
import app.navigator.core.PlaybackPreferences
import app.navigator.core.Route
import app.navigator.core.SeerrAccount
import app.navigator.core.SeerrSessionStore
import app.navigator.core.StoredSession
import app.navigator.core.TrackPreferences
import app.navigator.platform.HapticsService
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.AccountAvatarView
import app.navigator.ui.components.GroupedList
import app.navigator.ui.components.liquidGlassAvailable
import app.navigator.ui.components.JellyfinMark
import app.navigator.ui.components.blurTarget
import app.navigator.ui.components.groupedSection
import app.navigator.ui.components.rememberBlurTarget
import app.navigator.ui.downloads.downloadsSettingsSection
import app.navigator.ui.downloads.rememberDownloadsStorage
import app.navigator.ui.navigation.AppRouter
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.navigation.LocalTabBarClearance
import app.navigator.ui.signin.SignInSheet
import app.navigator.ui.signin.personFacingMessage
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import app.navigator.ui.theme.rememberLayoutMetrics
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * The Settings tab, ported from `SettingsView.swift`: a grouped list as in
 * the iOS Settings app. The Jellyfin account comes first, then general
 * preferences, playback, metadata and About, and Sign out at the end, as
 * on an Apple Account page. Signed out, the account row opens the sign-in
 * sheet.
 */
@Composable
fun SettingsScreen() {
  val container = LocalAppContainer.current
  val viewModel: SettingsViewModel = viewModel { SettingsViewModel(appContainer.appModel, appContainer.settingsStore, appContainer.seerr) }
  val autoplay by viewModel.server.autoplay.collectAsStateWithLifecycle()
  val tracks by viewModel.server.tracks.collectAsStateWithLifecycle()
  val quickConnectEnabled by viewModel.server.quickConnectEnabled.collectAsStateWithLifecycle()
  // parity: account.sign-out
  val signOut by viewModel.signOut.collectAsStateWithLifecycle()
  SettingsContent(
    appModel = container.appModel,
    appSettings = container.appSettings,
    metadataSettings = container.metadataSettings,
    seerr = container.seerr,
    playbackPreferences = container.playbackPreferences,
    server = viewModel.server,
    autoplay = autoplay,
    tracks = tracks,
    quickConnectEnabled = quickConnectEnabled,
    signOut = signOut,
    onSignOut = viewModel::signOut,
    ask = collectAskSettings(container),
    askActions = remember(container) { askSettingsActions(container) },
  )
}

@Composable
private fun SettingsContent(
  appModel: AppModel,
  appSettings: AppSettings,
  metadataSettings: MetadataSettings,
  seerr: SeerrAccount,
  playbackPreferences: PlaybackPreferences,
  server: ServerSettingsController?,
  autoplay: ServerSettingsController.AutoplayState,
  tracks: ServerSettingsController.TracksState,
  quickConnectEnabled: Boolean,
  signOut: SettingsViewModel.SignOutState,
  onSignOut: () -> Unit,
  ask: AskSettingsState,
  askActions: AskSettingsActions,
) {
  val router = LocalAppRouter.current
  val haptics = LocalHaptics.current
  val resources = LocalResources.current
  val scope = rememberCoroutineScope()
  val menu = remember { SettingsMenuState() }
  var showsSignIn by rememberSaveable { mutableStateOf(false) }
  var showsSeerrConnect by rememberSaveable { mutableStateOf(false) }
  val seerrSession by seerr.session.collectAsStateWithLifecycle()
  val uriHandler = LocalUriHandler.current
  var linkFailed by remember { mutableStateOf(false) }

  val service by appModel.service.collectAsStateWithLifecycle()
  val homeLibraryOnly by appModel.homeLibraryOnly.collectAsStateWithLifecycle()
  // parity: settings.appearance
  val appearance by appSettings.appearance.collectAsStateWithLifecycle()
  val hapticsEnabled by appSettings.hapticsEnabled.collectAsStateWithLifecycle()
  // parity: settings.liquid-glass
  val liquidGlassEnabled by appSettings.liquidGlassEnabled.collectAsStateWithLifecycle()
  val subtitleSize by appSettings.subtitleSize.collectAsStateWithLifecycle()
  val subtitleColor by appSettings.subtitleColor.collectAsStateWithLifecycle()
  val subtitleOutline by appSettings.subtitleOutline.collectAsStateWithLifecycle()
  val subtitleBackground by appSettings.subtitleBackground.collectAsStateWithLifecycle()
  val secondaryPlacement by appSettings.secondarySubtitlePlacement.collectAsStateWithLifecycle()
  val secondarySize by appSettings.secondarySubtitleSize.collectAsStateWithLifecycle()
  val secondaryOpacity by appSettings.secondarySubtitleOpacity.collectAsStateWithLifecycle()
  // the logo choice shows only where there are channels.
  val live by appModel.liveTV.collectAsStateWithLifecycle()
  val hasLiveTV = live?.let { it.isAvailable.collectAsStateWithLifecycle().value } == true
  val checksLiveVersions by appSettings.checksLiveVersions.collectAsStateWithLifecycle()
  val showsLeagueGames by appSettings.showsLeagueGames.collectAsStateWithLifecycle()
  val channelLogoSource by appSettings.channelLogoSource.collectAsStateWithLifecycle()
  val playback = collectPlaybackValues(playbackPreferences)
  val providerReorder = remember { ProviderReorder() }
  val metadataStatus by metadataSettings.status.collectAsStateWithLifecycle()
  val metadataPreferences by metadataSettings.preferences.collectAsStateWithLifecycle()
  val metadataSaving by metadataSettings.isSaving.collectAsStateWithLifecycle()
  var pendingProvider by remember { mutableStateOf<MetadataProvider?>(null) }
  var metadataError by remember { mutableStateOf<String?>(null) }

  val session = service?.session
  val selectProvider: (MetadataProvider) -> Unit = { provider ->
    val current = metadataSettings.preferences.value
    if (current.provider != provider && !metadataSettings.isSaving.value) {
      haptics.play(HapticFeedback.selection)
      pendingProvider = provider
      metadataError = null
      scope.launch {
        try {
          metadataSettings.save(MetadataPreferences(provider = provider, tmdbToken = current.tmdbToken, mdbListKey = current.mdbListKey))
        } catch (cancel: CancellationException) {
          throw cancel
        } catch (error: Throwable) {
          metadataError = personFacingMessage(error) ?: resources.getString(R.string.metadata_save_failed)
        } finally {
          pendingProvider = null
        }
      }
    }
  }
  val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  // downloads: measured here because the section's rows are built outside composition.
  val downloadsStorage = rememberDownloadsStorage()

  // back stays pinned in a bar over the list, as the ios navigation bar keeps it. the large title scrolls
  // under the bar; once it is gone, the bar blurs the list and shows the title at its middle.
  val headerBlur = rememberBlurTarget()
  val density = LocalDensity.current
  val listState = rememberLazyListState()
  // the bar's measured height; the first frame uses its size at the default text size, so the list starts in place.
  val metrics = rememberLayoutMetrics()
  var barHeight by remember { mutableStateOf(SettingsBarMetrics.initialHeight(statusBarTop, metrics)) }
  // the edge comes in after 16dp of scroll, as on library, so the large title never slides under back unblurred.
  val scrolled = remember(listState) {
    { if (listState.firstVisibleItemIndex > 0) 1f else (listState.firstVisibleItemScrollOffset / with(density) { Spacing.l.toPx() }).coerceIn(0f, 1f) }
  }
  // how far the large title has slid under the bar, from 0 to 1.
  val titleHidden = remember(listState) {
    {
      if (listState.firstVisibleItemIndex > 0) {
        1f
      } else {
        val height = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "title" }?.size ?: 0
        if (height > 0) (listState.firstVisibleItemScrollOffset / height.toFloat()).coerceIn(0f, 1f) else 0f
      }
    }
  }
  val title = resources.getString(R.string.settings_title)
  Box(Modifier.fillMaxSize()) {
    GroupedList(
      modifier = Modifier.blurTarget(headerBlur),
      state = listState,
      // settings is pushed without the tab bar, so the last row clears the gesture bar, as its sub-pages do.
      contentPadding = PaddingValues(top = barHeight, bottom = max(LocalTabBarClearance.current + Spacing.l, metrics.endClearance(bottomInset))),
    ) {
      item(key = "title", contentType = "title") {
        Text(
          title,
          modifier = Modifier
            // 12dp under the bar, so the title does not crowd Back. it sits on the list cards' leading edge,
            // inside the readable column, so on a tablet the title and the list share one edge.
            .padding(start = Spacing.l, end = Spacing.l, top = Spacing.m)
            // it fades as it slides under the bar, where the bar's own title takes over.
            .graphicsLayer { alpha = 1f - titleHidden() }
            .semantics { heading() },
          style = TypeRole.largeTitle.style,
          color = NavigatorTheme.palette.foreground,
        )
      }

      jellyfinSection(
        resources = resources,
        session = session,
        quickConnectEnabled = quickConnectEnabled,
        homeLibraryOnly = homeLibraryOnly,
        onSignIn = {
          haptics.play(HapticFeedback.selection)
          showsSignIn = true
        },
        onAuthorize = { router.open(Route.AuthorizeDevice) },
        onHomeLibraryOnly = appModel::setHomeLibraryOnly,
      )

      groupedSection(
        key = "general",
        header = resources.getString(R.string.settings_general_header),
        footer = resources.getString(R.string.settings_haptics_footer),
      ) {
        pickerRow(
          key = "appearance",
          label = resources.getString(R.string.settings_appearance),
          options = AppearancePreference.entries,
          selected = appearance,
          optionLabel = { resources.getString(it.labelRes()) },
          menu = menu,
          onSelect = {
            haptics.play(HapticFeedback.selection)
            appSettings.setAppearance(it)
          },
        )
        toggleRow(
          key = "haptics",
          label = resources.getString(R.string.settings_haptics),
          checked = hapticsEnabled,
          onChange = appSettings::setHapticsEnabled,
        )
      }

      // only where the glass can draw (android 13 and later); elsewhere the bar is always frosted.
      if (liquidGlassAvailable) {
        groupedSection(
          key = "liquid-glass",
          footer = resources.getString(R.string.settings_glass_tab_bar_footer),
        ) {
          toggleRow(
            key = "liquid-glass",
            label = resources.getString(R.string.settings_glass_tab_bar),
            checked = liquidGlassEnabled,
            onChange = appSettings::setLiquidGlassEnabled,
          )
        }
      }

      // hidden without gemini nano, as swift hides it without apple intelligence.
      askNavigatorSettingsSection(
        resources = resources,
        state = ask,
        actions = askActions,
      )

      playbackSettingsSections(
        resources = resources,
        menu = menu,
        haptics = haptics,
        signedIn = session != null,
        preferences = playbackPreferences,
        values = playback,
        providerReorder = providerReorder,
        autoplay = autoplay,
        tracks = tracks,
        server = server,
        subtitles = SubtitleAppearanceValues(subtitleSize, subtitleColor, subtitleOutline, subtitleBackground, secondaryPlacement, secondarySize, secondaryOpacity),
        onSubtitleAppearance = SubtitleAppearanceActions(
          setSize = appSettings::setSubtitleSize,
          setColor = appSettings::setSubtitleColor,
          setOutline = appSettings::setSubtitleOutline,
          setBackground = appSettings::setSubtitleBackground,
          setSecondaryPlacement = appSettings::setSecondarySubtitlePlacement,
          setSecondarySize = appSettings::setSecondarySubtitleSize,
          setSecondaryOpacity = appSettings::setSecondarySubtitleOpacity,
          reset = appSettings::resetSubtitleAppearance,
        ),
      )

      // downloads: storage used and space left, where swift shows it (ui/downloads).
      downloadsSettingsSection(resources, downloadsStorage)

      if (hasLiveTV) {
        channelLogoSettingsSection(resources, channelLogoSource) { source ->
          haptics.play(HapticFeedback.selection)
          appSettings.setChannelLogoSource(source)
          // names and guide data follow the choice too.
          appModel.channelSource = source
        }
        // parity: settings.league-games
        groupedSection(key = "league-games", footer = resources.getString(R.string.settings_league_games_footer)) {
          toggleRow(
            key = "league-games",
            label = resources.getString(R.string.settings_league_games),
            checked = showsLeagueGames,
            onChange = appSettings::setShowsLeagueGames,
          )
        }
        // parity: settings.version-checks
        groupedSection(key = "version-checks", footer = resources.getString(R.string.settings_version_checks_footer)) {
          toggleRow(
            key = "version-checks",
            label = resources.getString(R.string.settings_version_checks),
            checked = checksLiveVersions,
            onChange = appSettings::setChecksLiveVersions,
          )
        }
      }

      metadataSettingsSection(
        resources = resources,
        state = MetadataSectionState(metadataStatus, metadataPreferences, metadataSaving, pendingProvider, metadataError, seerrConnected = seerrSession != null),
        onRetry = metadataSettings::restore,
        onSelect = selectProvider,
        onOpenCredential = { router.open(Route.MetadataCredential(it.rawValue)) },
      )

      seerrSettingsSection(
        resources = resources,
        session = seerrSession,
        onConnect = {
          haptics.play(HapticFeedback.selection)
          showsSeerrConnect = true
        },
        onDisconnect = {
          // disconnecting removes a saved sign-in, so it feels like the other deletions.
          haptics.play(HapticFeedback.remove)
          scope.launch { seerr.disconnect() }
        },
      )

      aboutSection(
        resources,
        onLicenses = { router.open(Route.Licenses) },
        onPrivacyPolicy = {
          haptics.play(HapticFeedback.selection)
          // no browser can handle the link on some devices; say so instead of failing silently.
          runCatching { uriHandler.openUri(PRIVACY_POLICY) }.onFailure { linkFailed = true }
        },
      )

      if (session != null) {
        signOutSection(resources, session, haptics, signOut, onSignOut)
      }
    }
    // settings opens from the account button, so it has a back control like any pushed page.
    SettingsBar(
      title = title,
      progress = scrolled,
      largeTitle = true,
      gutter = SettingsBarMetrics.gutter(metrics),
      topGap = SettingsBarMetrics.topGap(metrics),
      barHeight = barHeight,
      onBarHeight = { barHeight = it },
      onBack = { router.pop() },
      blur = headerBlur,
    )
  }

  if (linkFailed) {
    AlertDialog(
      onDismissRequest = { linkFailed = false },
      confirmButton = { TextButton(onClick = { linkFailed = false }) { Text(stringResource(R.string.licenses_ok)) } },
      title = { Text(stringResource(R.string.licenses_open_failed)) },
    )
  }
  SignInSheet(visible = showsSignIn && session == null, onDismiss = { showsSignIn = false })
  SeerrConnectSheet(
    visible = showsSeerrConnect && seerrSession == null,
    jellyfinUser = session?.userName,
    onDismiss = { showsSeerrConnect = false },
  )
}

// parity: home.library-only
/**
 * The Jellyfin account: the server and user, Authorize a device when the
 * server offers Quick Connect, and the Home catalog choice. Signed out, one
 * row opens the sign-in sheet.
 */
private fun LazyListScope.jellyfinSection(
  resources: Resources,
  session: StoredSession?,
  quickConnectEnabled: Boolean,
  homeLibraryOnly: Boolean,
  onSignIn: () -> Unit,
  onAuthorize: () -> Unit,
  onHomeLibraryOnly: (Boolean) -> Unit,
) {
  val header = resources.getString(R.string.settings_jellyfin_header)
  if (session == null) {
    groupedSection(key = "jellyfin-signed-out", header = header, footer = resources.getString(R.string.settings_sign_in_footer)) {
      row(key = "sign-in", onClick = onSignIn) {
        JellyfinTile()
        Text(resources.getString(R.string.signin_title), Modifier.weight(1f), color = NavigatorTheme.palette.primary)
      }
    }
    return
  }
  val host = hostOf(session.server)
  val serverName = session.serverName ?: host ?: "Jellyfin"
  groupedSection(
    key = "jellyfin",
    header = header,
    footer = resources.getString(if (homeLibraryOnly) R.string.settings_home_library_only_on else R.string.settings_home_library_only_off),
  ) {
    val spoken = resources.getString(R.string.settings_signed_in_as, session.userName, session.server)
    row(key = "account") {
      AccountAvatarView(size = 44.dp)
      Column(
        Modifier
          .weight(1f)
          .padding(vertical = Spacing.xxs)
          .semantics(mergeDescendants = true) { contentDescription = "$serverName, $spoken" },
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(session.userName, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
          // the server's name and address, or the address alone when the server gave no other name.
          if (serverName != (host ?: session.server)) resources.getString(R.string.settings_account_detail, serverName, host ?: session.server) else serverName,
          style = TypeRole.rowDetail.style,
          color = NavigatorTheme.palette.mutedForeground,
          maxLines = 1,
          overflow = TextOverflow.MiddleEllipsis,
        )
      }
    }
    if (quickConnectEnabled) {
      navigationRow(key = "authorize", label = resources.getString(R.string.settings_authorize_device), onClick = onAuthorize)
    }
    toggleRow(
      key = "home-library-only",
      label = resources.getString(R.string.settings_home_library_only),
      checked = homeLibraryOnly,
      onChange = onHomeLibraryOnly,
    )
  }
}

/** The Jellyfin mark on a rounded tile, the size of a Settings row icon. */
@Composable
private fun JellyfinTile() {
  val palette = NavigatorTheme.palette
  Box(
    Modifier
      .size(30.dp)
      .background(palette.foreground, RoundedCornerShape(7.dp)),
    contentAlignment = Alignment.Center,
  ) {
    JellyfinMark(size = 20.dp, color = palette.background)
  }
}

/** The host of a server address, for the account line ("demo.jellyfin.org"). */
internal fun hostOf(server: String): String? = runCatching { URI(server).host }.getOrNull()?.takeIf { it.isNotEmpty() }

// the page on main, so the app always shows the current policy.
private const val PRIVACY_POLICY = "https://github.com/AyaanZaveri/navigator/blob/main/PRIVACY.md"

// parity: settings.version
/** Licenses, the privacy policy, the app version and the TMDB attribution. */
private fun LazyListScope.aboutSection(resources: Resources, onLicenses: () -> Unit, onPrivacyPolicy: () -> Unit) {
  // TODO(tmdb-logo): show the TMDB logo above the attribution once it is added as a drawable.
  groupedSection(
    key = "about",
    header = resources.getString(R.string.settings_about_header),
    footer = resources.getString(R.string.settings_attribution),
  ) {
    navigationRow(key = "licenses", label = resources.getString(R.string.licenses_page_title), onClick = onLicenses)
    // parity: settings.privacy-policy
    linkRow(key = "privacy-policy", label = resources.getString(R.string.settings_privacy_policy), onClick = onPrivacyPolicy)
    valueRow(
      key = "version",
      label = resources.getString(R.string.settings_version),
      value = versionLabel(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong()),
    )
  }
}

/** Sign out, alone at the end of the list in red, as on an Apple Account page. */
private fun LazyListScope.signOutSection(
  resources: Resources,
  session: StoredSession,
  haptics: HapticsService,
  state: SettingsViewModel.SignOutState,
  onSignOut: () -> Unit,
) {
  groupedSection(
    key = "sign-out",
    footer = if (state.failed) resources.getString(R.string.settings_sign_out_failed) else null,
    footerIsError = true,
  ) {
    buttonRow(
      key = "sign-out",
      label = resources.getString(R.string.settings_sign_out),
      color = { NavigatorTheme.palette.destructive },
      working = state.working,
      onClick = {
        // signing out removes this server's session, so it feels like the other deletions.
        haptics.play(HapticFeedback.remove)
        onSignOut()
      },
    )
  }
}

// MARK: Previews

@Composable
private fun SettingsPreview(signedIn: Boolean, dark: Boolean) {
  val store = remember { InMemorySettingsStore() }
  val secure = remember { InMemorySecureStore() }
  val metadata = remember { MetadataSettings(store = secure).apply { restore() } }
  val model = remember {
    val keychain = KeychainStore(store = secure)
    if (signedIn) {
      keychain.save(StoredSession("https://demo.jellyfin.org", "Living room", "u1", "ayaan", "token", "device"))
    }
    AppModel(
      keychain = keychain,
      clientInfo = JellyfinService.ClientInfo(name = "Navigator", version = "0.1.0", deviceName = "Preview"),
      defaults = store,
      metadataSettings = metadata,
    ).apply { restore() }
  }
  NavigatorTheme(darkTheme = dark) {
    CompositionLocalProvider(LocalAppRouter provides AppRouter()) {
      SettingsContent(
        appModel = model,
        appSettings = remember { AppSettings(store) },
        metadataSettings = metadata,
        seerr = remember { SeerrAccount(SeerrSessionStore(secure)) },
        playbackPreferences = model.playbackPreferences,
        server = null,
        autoplay = ServerSettingsController.AutoplayState(load = ServerSettingsController.Autoplay.Loaded(true)),
        tracks = ServerSettingsController.TracksState(value = TrackPreferences(audioLanguage = "eng", playDefaultAudio = false)),
        quickConnectEnabled = true,
        signOut = SettingsViewModel.SignOutState(),
        onSignOut = {},
        ask = AskSettingsState(
          enabled = true,
          availability = AskAvailability.Available,
        ),
        askActions = AskSettingsActions(setEnabled = {}),
      )
    }
  }
}

@Preview(heightDp = 1600)
@Composable
private fun SettingsSignedInPreview() = SettingsPreview(signedIn = true, dark = false)

@Preview(heightDp = 900)
@Composable
private fun SettingsSignedOutDarkPreview() = SettingsPreview(signedIn = false, dark = true)
