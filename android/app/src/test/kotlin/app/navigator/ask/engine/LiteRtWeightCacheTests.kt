package app.navigator.ask.engine

import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LiteRtWeightCacheTests {
  private val model = File("/models/LFM2.5-1.2B-Instruct_int8_v0200.litertlm")
  private val modelBytes = 1_248_985_088L

  @Test
  fun `a new cache needs room for the model size`(@TempDir cacheDir: File) {
    assertTrue(weightCacheFits(cacheDir, model, modelBytes, freeBytes = modelBytes + 1))
    assertFalse(weightCacheFits(cacheDir, model, modelBytes, freeBytes = modelBytes - 1))
  }

  @Test
  fun `an existing cache loads with little free space`(@TempDir cacheDir: File) {
    // the emulator case: the cache was there, but free space was just under the model size
    File(cacheDir, "${model.name}_1797213425_1248985088.xnnpack_cache").writeBytes(ByteArray(16))
    assertTrue(weightCacheFits(cacheDir, model, modelBytes, freeBytes = 0))
  }

  @Test
  fun `another model's cache or an empty file does not count`(@TempDir cacheDir: File) {
    File(cacheDir, "gemma-4-E2B-it.litertlm_1_2588147712.xnnpack_cache").writeBytes(ByteArray(16))
    File(cacheDir, "${model.name}_1797213425_1248985088.xnnpack_cache").createNewFile()
    assertFalse(weightCacheFits(cacheDir, model, modelBytes, freeBytes = 0))
  }
}
