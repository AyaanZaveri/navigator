package app.navigator.core

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class LiveGroupIconTests {
  @ParameterizedTest
  @MethodSource("countries")
  fun `a group that names a country has its flag`(name: String, code: String) {
    assertEquals(LiveGroupIcon.Flag(code), LiveGroupIcon.named(name))
  }

  @ParameterizedTest
  @MethodSource("subjects")
  fun `any other group has an icon for its subject`(name: String, icon: Lucide) {
    assertEquals(LiveGroupIcon.Symbol(icon), LiveGroupIcon.named(name))
  }

  @Test fun `the fixed groups have their own`() {
    assertEquals(LiveGroupIcon.Symbol(Lucide.layoutGrid), LiveGroupIcon.all)
    assertEquals(LiveGroupIcon.Symbol(Lucide.star), LiveGroupIcon.favorites)
  }

  /** A flag without a picture would leave an empty circle in the list. */
  @Test fun `every flag is in the app`() {
    // the android drawables are converted from these, so every code needs its source here.
    val assets = File("../../apple/Navigator/Assets.xcassets/Flags")
    for (code in LiveGroupIcon.flags) {
      assertTrue(File(assets, "flag-$code.imageset/flag-$code.svg").exists(), code)
    }
  }

  companion object {
    @JvmStatic
    fun countries(): List<Arguments> = listOf(
      "USA SPORTS" to "us", "US PARAMOUNT+" to "us", "CA TSN+ EVENTS" to "ca", "CANADA FRENCH" to "ca", "UK SKY NETWORK" to "gb",
      "ESPAÑA" to "es", "LA LIGA ESPAÑOLA MOVISTAR⚽" to "es", "BRASIL" to "br", "REPUBLICA DOMINICANA" to "do", "FILIPINO" to "ph",
      "PERU DEPORTES EXCLUSIVO" to "pe", "CUBA/MIAMI" to "cu", "CARIBBEAN / CURACAO AMP" to "cw", "Scottish SPFL" to "gb-sct",
      "GR | SPORTS" to "gr", "IT: CINEMA" to "it", "English Canada" to "ca", "DAZN CANADA & UK" to "ca",
    ).map { Arguments.of(it.first, it.second) }

    @JvmStatic
    fun subjects(): List<Arguments> = listOf(
      "NETWORK TV" to Lucide.tv, "SPORTSNET+" to Lucide.trophy, "SEC+ / ACC extra" to Lucide.trophy, "NCAAF" to Lucide.trophy,
      "LAT DEPORTES" to Lucide.trophy, "PREMIUM MOVIE CHANNELS" to Lucide.clapperboard, "24/7 KIDS" to Lucide.toyBrick,
      "24/7 | A-D" to Lucide.repeat, "24/7 CHRISTMAS" to Lucide.treePine, "LAT NOTICIAS" to Lucide.newspaper, "LOCALS" to Lucide.radioTower,
      "PPV - EVENTS" to Lucide.ticket, "UHD/4K" to Lucide.ultraHd, "4K CHANNELS" to Lucide.ultraHd, "VIP" to Lucide.crown,
      "LATINO" to Lucide.globe, "FOR ADULTS" to Lucide.lock, "RELIGION" to Lucide.church, "IT CROWD" to Lucide.tv,
      "NO LIMITS" to Lucide.tv, "" to Lucide.tv,
    ).map { Arguments.of(it.first, it.second) }
  }
}
