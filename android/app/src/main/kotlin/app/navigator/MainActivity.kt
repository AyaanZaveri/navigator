package app.navigator

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.navigator.platform.HapticsService
import app.navigator.platform.LocalHaptics
import app.navigator.platform.SplashReveal
import app.navigator.platform.ViewHapticPerformer
import app.navigator.ui.RootView
import app.navigator.ui.downloads.DownloadDemo
import app.navigator.ui.library.LibraryDemo
import app.navigator.ui.downloads.downloadManagerOrNull
import app.navigator.ui.navigation.AppRouter
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.isDark

/**
 * The single activity. It draws edge to edge, keeps phones in portrait and
 * lets tablets rotate, and hosts [RootView] inside the theme with the app
 * container, router and haptics provided.
 */
class MainActivity : ComponentActivity() {
  override fun onStart() {
    super.onStart()
    appContainer.appModel.liveTV.value?.prepareTennisArtwork()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    // phones stay in portrait, as netflix does; tablets (smallest width 600dp) keep every
    // orientation. the manifest locks portrait so phones never start sideways.
    if (resources.configuration.smallestScreenWidthDp >= TABLET_SMALLEST_WIDTH_DP) {
      requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    val container = appContainer
    // the splash mark opens into the app through its play cutout instead of fading out.
    SplashReveal.install(this, restoring = savedInstanceState != null, appearance = container.appSettings.appearance.value)
    // the floating tab bar draws over content; the system must not add its own scrim.
    window.isNavigationBarContrastEnforced = false

    // debug builds can show sample downloads for design review, as swift's -NavigatorDemoDownloads.
    if (BuildConfig.DEBUG && intent.getBooleanExtra(DownloadDemo.EXTRA, false)) {
      downloadManagerOrNull()?.showPreview(DownloadDemo.samples)
    }
    // debug builds can show a sample library of any size in the Library tab, as swift's -NavigatorFakeLibrary.
    if (BuildConfig.DEBUG) LibraryDemo.count = intent.getIntExtra(LibraryDemo.EXTRA, LibraryDemo.count)
    setContent {
      val appearance by container.appSettings.appearance.collectAsStateWithLifecycle()
      val dark = appearance.isDark(isSystemInDarkTheme())
      // the person's appearance can differ from the system's, so set the bar icons from it.
      DisposableEffect(dark) {
        val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        onDispose { }
      }
      // the next launch's splash follows an in-app light or dark choice too.
      LaunchedEffect(appearance) { SplashReveal.applyAppearance(this@MainActivity, appearance) }
      val view = LocalView.current
      val haptics = remember(view) { HapticsService(container.appSettings, ViewHapticPerformer(view)) }
      val router: AppRouter = viewModel { AppRouter() }
      CompositionLocalProvider(
        LocalAppContainer provides container,
        LocalAppRouter provides router,
        LocalHaptics provides haptics,
      ) {
        NavigatorTheme(darkTheme = dark) { RootView() }
      }
    }
  }

  private companion object {
    const val TABLET_SMALLEST_WIDTH_DP = 600
  }
}
