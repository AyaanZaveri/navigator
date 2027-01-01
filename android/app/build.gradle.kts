import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "app.navigator"
  // compose 1.13 needs the 37.1+ api surface, so compile against the 37.2 minor release.
  compileSdk {
    version = release(37) { minorApiLevel = 2 }
  }

  defaultConfig {
    // mirrors the apple prototype's app.navigator.apple.prototype bundle id.
    applicationId = "app.navigator.android"
    // android 10: the oldest release with the media codec and inset apis the player needs.
    minSdk = 29
    targetSdk = 37
    versionCode = 16
    versionName = "0.5.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // the release key lives outside the repo (default ~/.navigator-signing/android-release.properties,
  // or the path in NAVIGATOR_ANDROID_SIGNING). without it, release builds stay unsigned.
  val releaseSigning = (System.getenv("NAVIGATOR_ANDROID_SIGNING")
    ?: "${System.getProperty("user.home")}/.navigator-signing/android-release.properties")
    .let(::File)
    .takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }
  signingConfigs {
    if (releaseSigning != null) {
      create("release") {
        storeFile = File(releaseSigning.getProperty("storeFile"))
        storePassword = releaseSigning.getProperty("storePassword")
        keyAlias = releaseSigning.getProperty("keyAlias")
        keyPassword = releaseSigning.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    debug {
      // lets a debug build sit next to a release build on the same phone.
      applicationIdSuffix = ".debug"
    }
    // frame timing on a phone: not debuggable, so art compiles the app as it would a release, but it
    // keeps the debug id and key, so it installs over a debug build without losing the sign-in.
    // it also runs r8 as release does: compose is a library, so without r8 and the baseline
    // profiles compose ships (installed only for non-debuggable builds) its startup code runs
    // interpreted, and the first frames after launch drop. this is the build to hand out for testing.
    create("profiling") {
      initWith(getByName("debug"))
      isDebuggable = false
      isProfileable = true
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += listOf("debug")
    }
    release {
      if (releaseSigning != null) signingConfig = signingConfigs.getByName("release")
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  buildFeatures {
    compose = true
    // SkipTimingProviders.appVersion and the jellyfin client info read BuildConfig.VERSION_NAME.
    buildConfig = true
  }

  testOptions {
    unitTests.all {
      // the jvm tests use junit 5, like :core.
      it.useJUnitPlatform()
    }
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  implementation(project(":core"))

  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigationevent.compose)
  implementation(libs.coil.compose)
  implementation(libs.coil.network.okhttp)
  implementation(libs.haze)
  implementation(libs.haze.blur)
  // the jellyfin sdk logs through slf4j but its android build does not ship it; without these every request failed with NoClassDefFoundError.
  implementation(libs.slf4j.api)
  runtimeOnly(libs.slf4j.nop)
  // the player: exoplayer with hls for server transcodes, okhttp for the shared client and jellyfin headers,
  // the ui module for the surface and subtitle view, a media session for media keys, and jellyfin's ffmpeg audio decoder.
  implementation(libs.media3.exoplayer)
  implementation(libs.media3.exoplayer.hls)
  implementation(libs.media3.datasource.okhttp)
  implementation(libs.media3.ui)
  implementation(libs.media3.session)
  implementation(libs.jellyfin.media3.ffmpeg)
  // ask navigator: gemini nano through ml kit's prompt api. aicore ships the model, so the app
  // ships none, and phones without a nano that calls tools do not show ask navigator (as ios).
  implementation(libs.mlkit.genai.prompt)
  implementation(libs.mlkit.genai.schema)
  // Bundle the Latin recognizer so downloaded title pages can also check artwork offline.
  implementation(libs.mlkit.text.recognition)
  debugImplementation(libs.androidx.compose.ui.tooling)

  testImplementation(kotlin("test"))
  testImplementation(platform(libs.junit.bom))
  testImplementation(libs.junit.jupiter)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
  testRuntimeOnly(libs.junit.platform.launcher)

  // the on-device model smoke test runs on an emulator or a phone with the junit 4 runner.
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.kotlinx.coroutines.test)
}
