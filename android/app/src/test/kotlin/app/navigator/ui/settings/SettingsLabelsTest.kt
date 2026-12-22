package app.navigator.ui.settings

import app.navigator.core.AppearancePreference
import app.navigator.core.SkipSegment
import app.navigator.core.SkipSegmentAction
import app.navigator.core.StillWatchingPreset
import app.navigator.core.StreamingQuality
import app.navigator.core.SubtitleColor
import app.navigator.core.SubtitleMode
import app.navigator.core.SubtitleBackground
import app.navigator.core.SubtitleOutline
import app.navigator.core.SubtitleSize
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class SettingsLabelsTest {
  private fun <T> assertDistinct(entries: List<T>, label: (T) -> Int) {
    val ids = entries.map(label)
    assertEquals(ids.size, ids.toSet().size, "every choice needs its own label: $entries")
  }

  @Test
  fun `every choice has its own label`() {
    assertDistinct(AppearancePreference.entries) { it.labelRes() }
    assertDistinct(StillWatchingPreset.entries) { it.labelRes() }
    assertDistinct(SkipSegment.Kind.entries) { it.labelRes() }
    assertDistinct(SkipSegmentAction.entries) { it.labelRes() }
    assertDistinct(SubtitleMode.entries) { it.labelRes() }
    assertDistinct(SubtitleSize.entries) { it.labelRes() }
    assertDistinct(SubtitleColor.entries) { it.labelRes() }
    assertDistinct(SubtitleOutline.entries) { it.labelRes() }
    assertDistinct(SubtitleBackground.entries) { it.labelRes() }
  }

  @Test
  fun `streaming quality keeps up to two decimals`() {
    assertNull(StreamingQuality.original.megabits(Locale.US))
    assertEquals("40", StreamingQuality.mbps40.megabits(Locale.US))
    assertEquals("1.5", StreamingQuality.mbps1_5.megabits(Locale.US))
    assertEquals("0.72", StreamingQuality.mbps0_72.megabits(Locale.US))
    assertEquals("0,42", StreamingQuality.mbps0_42.megabits(Locale.GERMANY))
  }

  @Test
  fun `the version adds the build number only when it differs`() {
    assertEquals("0.1.0 (12)", versionLabel("0.1.0", 12))
    assertEquals("12", versionLabel("12", 12))
  }

  @Test
  fun `the account line shows the server host`() {
    assertEquals("demo.jellyfin.org", hostOf("https://demo.jellyfin.org/jellyfin"))
    assertEquals("192.168.1.4", hostOf("http://192.168.1.4:8096"))
    assertNull(hostOf("not a url"))
  }
}
