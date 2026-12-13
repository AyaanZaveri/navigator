plugins {
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  jvmToolchain(17)
  compilerOptions {
    // data classes with a private constructor (swift failable inits) must not leak it through copy().
    freeCompilerArgs.add("-Xconsistent-data-class-copy-visibility")
  }
}

dependencies {
  api(libs.kotlinx.coroutines.core)
  api(libs.kotlinx.serialization.json)
  api(libs.okhttp)
  api(libs.jellyfin.core)

  testImplementation(kotlin("test"))
  testImplementation(platform(libs.junit.bom))
  testImplementation(libs.junit.jupiter)
  testImplementation(libs.kotlinx.coroutines.test)
  testRuntimeOnly(libs.junit.platform.launcher)
  // the jellyfin sdk logs through kotlin-logging-jvm, which needs slf4j on the jvm. android
  // resolves kotlin-logging-android instead, so only the jvm tests need it. nop keeps test output quiet.
  testRuntimeOnly("org.slf4j:slf4j-nop:2.0.17")
}

tasks.test {
  useJUnitPlatform()
  // live tests hit the public jellyfin demo server, like NAVIGATOR_LIVE_DEMO=1 swift test.
  environment("NAVIGATOR_LIVE_DEMO", System.getenv("NAVIGATOR_LIVE_DEMO") ?: "")
  testLogging {
    events("failed")
    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
  }
}
