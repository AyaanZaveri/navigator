package app.navigator.ask.engine

import app.navigator.ask.AskAvailability
import app.navigator.ask.AskEngineKind
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class AskAvailabilityOrderTests {
  private val spec = AskOpenModels.lfm25_350m
  private val downloaded = AskOpenModelState.Downloaded(spec)
  private val downloading = AskOpenModelState.Downloading(spec, 10, spec.bytes)
  private val needed = AskOpenModelState.NotDownloaded(spec, error = "failed")
  private val unsupported = AskOpenModelState.Unsupported

  private fun order(nano: AskNanoState, open: AskOpenModelState) = AskAvailabilityOrder.availability(nano, open)

  @Test
  fun `gemini nano that calls functions wins over everything`() {
    for (open in listOf(downloaded, downloading, needed, unsupported)) {
      assertEquals(AskAvailability.Available(AskEngineKind.geminiNano), order(AskNanoState.usable, open))
    }
  }

  @Test
  fun `a downloaded open model comes next, even while nano gets ready`() {
    assertEquals(AskAvailability.Available(AskEngineKind.openModel), order(AskNanoState.preparing, downloaded))
    assertEquals(AskAvailability.Available(AskEngineKind.openModel), order(AskNanoState.notUsable, downloaded))
  }

  @Test
  fun `nano getting ready comes before an open model download`() {
    assertEquals(AskAvailability.Preparing, order(AskNanoState.preparing, downloading))
    assertEquals(AskAvailability.Preparing, order(AskNanoState.preparing, needed))
    assertEquals(AskAvailability.Preparing, order(AskNanoState.preparing, unsupported))
  }

  @Test
  fun `then the download, then the download prompt, then nothing`() {
    assertEquals(AskAvailability.ModelDownloading(spec.name, 10, spec.bytes), order(AskNanoState.notUsable, downloading))
    assertEquals(AskAvailability.ModelNeeded(spec.name, spec.bytes, "failed"), order(AskNanoState.notUsable, needed))
    assertEquals(AskAvailability.Unsupported, order(AskNanoState.notUsable, unsupported))
  }

  @Test
  fun `a device gets the largest model its memory allows`() {
    val gib = 1024L * 1024L * 1024L
    val arm = listOf("arm64-v8a", "armeabi-v7a")
    assertEquals(AskOpenModels.lfm25_1_2b, AskOpenModels.choose(AskDeviceProfile(arm, totalRamBytes = 11 * gib)))
    // a "6 GB" phone reports about 5.5 GiB
    assertEquals(AskOpenModels.lfm25_1_2b, AskOpenModels.choose(AskDeviceProfile(arm, totalRamBytes = 5 * gib + gib / 2)))
    // a "4 GB" phone and the 2.4 GiB medium_phone emulator get the small model
    assertEquals(AskOpenModels.lfm25_350m, AskOpenModels.choose(AskDeviceProfile(arm, totalRamBytes = 3 * gib + gib / 2)))
    assertEquals(AskOpenModels.lfm25_350m, AskOpenModels.choose(AskDeviceProfile(arm, totalRamBytes = 2_592_632_832L)))
    // a "2 GB" phone reports about 1.8 GiB
    assertEquals(AskOpenModels.lfm25_350m, AskOpenModels.choose(AskDeviceProfile(arm, totalRamBytes = 1_900_000_000L)))
    assertNull(AskOpenModels.choose(AskDeviceProfile(arm, totalRamBytes = gib)))
  }

  @Test
  fun `only 64-bit arm devices run an open model`() {
    val gib = 1024L * 1024L * 1024L
    assertNull(AskOpenModels.choose(AskDeviceProfile(listOf("x86_64"), totalRamBytes = 16 * gib)))
    assertNull(AskOpenModels.choose(AskDeviceProfile(listOf("armeabi-v7a", "armeabi"), totalRamBytes = 8 * gib)))
  }

  @Test
  fun `the model list is ordered largest first with known sizes`() {
    assertEquals(AskOpenModels.all.sortedByDescending { it.minimumRamBytes }, AskOpenModels.all)
    for (model in AskOpenModels.all) {
      assert(model.url.endsWith(model.fileName)) { model.name }
      assertEquals(64, model.sha256?.length, model.name)
    }
  }
}
