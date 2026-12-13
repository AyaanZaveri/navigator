package app.navigator.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class NetworkMarkSizingTests {
  private val maximum = Size(88.0, 32.0)

  private data class Entry(val key: String, val logo: NetworkLogo, val mark: MeasuredNetworkMark)

  private val marks: List<Entry>
    get() =
      NetworkLogo.keys.mapNotNull { key ->
        val logo = NetworkLogo.named(key) ?: return@mapNotNull null
        val mark = MeasuredNetworkMark.named(key) ?: return@mapNotNull null
        Entry(key, logo, mark)
      }

  @Test fun `every bundled mark measures`() {
    assertEquals(NetworkLogo.keys.size, marks.size)
    for (entry in marks) {
      assertTrue(entry.mark.bounds.width > 0 && entry.mark.bounds.height > 0, "${entry.key} bounds")
      assertTrue(entry.mark.coverage in 0.05..0.95, "${entry.key} coverage ${entry.mark.coverage}")
      val size = entry.mark.size(fitting = maximum)
      assertTrue(size.width <= maximum.width + 0.001 && size.height <= maximum.height + 0.001, "${entry.key} size")
      assertTrue(abs(size.width / size.height - entry.mark.aspect) < 0.001, "${entry.key} aspect")
    }
  }

  @Test fun `reference coverage matches the bundled median`() {
    val sorted = marks.map { it.mark.coverage }.sorted()
    val median = sorted[sorted.size / 2]
    assertTrue(abs(median - MeasuredNetworkMark.Sizing.referenceCoverage) < 0.08, "median $median")
  }

  @Test fun `trims empty canvas`() {
    val hbo = assertNotNull(MeasuredNetworkMark.named("hbo"))
    assertTrue(hbo.bounds.width * hbo.bounds.height < hbo.drawing.viewBox.width * hbo.drawing.viewBox.height * 0.97)
  }

  /**
   * Balanced sizing narrows the gap between the heaviest and lightest
   * marks compared with the old rule (34 points tall, 88 points wide at most).
   */
  @Test fun `balanced sizing evens out ink`() {
    fun spread(values: List<Double>): Double = (values.maxOrNull() ?: 1.0) / max(values.minOrNull() ?: 1.0, 1.0)
    val old =
      marks.map { entry ->
        val width = min(88.0, 34 * entry.logo.aspect)
        val scale = width / entry.mark.drawing.viewBox.width
        entry.mark.coverage * entry.mark.bounds.width * scale * entry.mark.bounds.height * scale
      }
    val balanced =
      marks.map { entry ->
        val size = entry.mark.size(fitting = maximum)
        entry.mark.coverage * size.width * size.height
      }
    assertTrue(spread(balanced) < spread(old) * 0.8, "old ${spread(old)}, balanced ${spread(balanced)}")
  }

  @Test fun `caches marks`() {
    val first = assertNotNull(MeasuredNetworkMark.matching("Netflix"))
    val second = assertNotNull(MeasuredNetworkMark.matching("netflix"))
    assertEquals(first.bounds, second.bounds)
    assertNull(MeasuredNetworkMark.matching("Not A Network"))
  }
}

class NetworkNameMatchingTests {
  @Test fun `match key folds case accents and punctuation`() {
    assertEquals("iciradiocanadatele", TitleCompany.matchKey("Ici Radio-Canada Télé"))
    assertEquals("disney+", TitleCompany.matchKey("Disney+"))
    assertTrue(TitleCompany.matchKey("日本放送協会").isEmpty())
  }

  @Test fun `names without latin letters match nothing`() {
    assertNull(TitleCompany.logoMark("日本放送協会"))
    assertNull(TitleCompany.logoMark("   "))
  }

  @Test fun `hand picked aliases still match`() {
    assertEquals("appletv", TitleCompany.logoMark("Apple TV+"))
    assertEquals("bbc", TitleCompany.logoMark("BBC One"))
  }

  @Test fun `channel marks from data win over the generic bbc mark`() {
    assertEquals("bbctwo", TitleCompany.logoMark("BBC Two"))
    assertEquals("cbcgem", TitleCompany.logoMark("CBC Gem"))
    assertEquals("sbskr", TitleCompany.logoMark("SBS"))
    assertEquals("abc", TitleCompany.logoMark("ABC"))
  }

  @ParameterizedTest
  @ValueSource(strings = ["Comedy Central", "Comedy Central Netherlands", "Comedy Central Latinoamérica"])
  fun `comedy central credits use the bundled mark`(name: String) {
    val credit = TitleCompany(id = "network", name = name)
    assertEquals("comedycentral", credit.logoMark)
    assertNotNull(credit.measuredNetworkMark)
  }

  @Test fun `every listed name finds its mark`() {
    for (key in NetworkLogo.keys) {
      for (name in NetworkLogo.named(key)?.names ?: emptyList()) {
        val found = TitleCompany.logoMark(name)
        assertNotNull(found, "$name for $key found nothing")
      }
    }
  }
}
