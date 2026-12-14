// The Ask Navigator eval: the 49 cases ported from apple/Evals/AskNavigatorOnDevice,
// with the mock library and the iOS pass rule. The app's AskEvalTest runs them on a
// phone or the emulator. This module's test runs them on the Mac with LiteRT-LM's
// desktop build, for open models the emulator cannot run:
//
//   ./gradlew :askeval:test -PaskModelPath=/path/to/model.litertlm [-PaskContext=4096] [-PaskEvalFilter=episode]
//
// Without askModelPath the test skips, so `./gradlew test` stays fast.
plugins {
  alias(libs.plugins.kotlin.jvm)
}

kotlin {
  jvmToolchain(17)
  compilerOptions {
    freeCompilerArgs.add("-Xconsistent-data-class-copy-visibility")
  }
}

sourceSets {
  test {
    kotlin {
      // the app's tool-call helpers, so the mac run reads and runs calls as the phone does
      srcDir("../app/src/main/kotlin")
      include(
        "app/navigator/ask/eval/host/**",
        "app/navigator/ask/engine/AskToolCalls.kt",
        "app/navigator/ask/engine/LfmToolCallText.kt",
      )
    }
  }
}

dependencies {
  api(project(":core"))

  testImplementation(libs.litertlm.jvm)
  testImplementation(kotlin("test"))
  testImplementation(platform(libs.junit.bom))
  testImplementation(libs.junit.jupiter)
  testRuntimeOnly(libs.junit.platform.launcher)
  testRuntimeOnly("org.slf4j:slf4j-nop:2.0.17")
}

tasks.test {
  useJUnitPlatform()
  // litertlm-jvm is built for java 25 (class file 69); the code still compiles for 17
  javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
  for (name in listOf("askModelPath", "askContext", "askEvalFilter")) {
    providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
  }
  // a model run is a measurement, never a cached result
  outputs.upToDateWhen { false }
  testLogging {
    events("failed")
    showStandardStreams = true
    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
  }
}
