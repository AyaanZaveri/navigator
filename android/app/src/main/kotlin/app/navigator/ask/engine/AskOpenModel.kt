package app.navigator.ask.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * One open model the app can download and run with LiteRT-LM when the
 * system has no Gemini Nano that calls tools. [AskOpenModels.all] lists
 * them; swapping or adding a model is an edit there.
 */
data class AskOpenModelSpec(
  /** A short display name for Settings and the download prompt, such as "LFM2.5 350M". */
  val name: String,
  /** The direct download URL (Hugging Face `resolve/main`). */
  val url: String,
  /** The file name in `filesDir/ask-models/`. */
  val fileName: String,
  /** The exact file size, checked before the file is used. */
  val bytes: Long,
  /** The file's SHA-256 in lowercase hex, or null when it is not known. */
  val sha256: String?,
  /**
   * The least total memory the device reports (`ActivityManager.MemoryInfo.totalMem`)
   * for this model. Phones report less than their marketed size, so a "6 GB"
   * phone reports about 5.5 GiB.
   */
  val minimumRamBytes: Long,
  /**
   * The context to load the model with (prompt plus reply), in tokens, at
   * most what the file was built for. LiteRT-LM reserves memory for all of
   * it when the first conversation starts, so a larger context costs RAM
   * even when the chat is short.
   */
  val contextTokens: Int,
)

/** What decides whether this device can run an open model. */
data class AskDeviceProfile(
  /** Supported ABIs, most preferred first (`Build.SUPPORTED_ABIS`). */
  val abis: List<String>,
  /** Total memory the kernel reports, in bytes. */
  val totalRamBytes: Long,
) {
  companion object {
    fun current(context: Context): AskDeviceProfile {
      val memory = ActivityManager.MemoryInfo()
      context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
      return AskDeviceProfile(abis = Build.SUPPORTED_ABIS.toList(), totalRamBytes = memory.totalMem)
    }
  }
}

/** The downloadable open models and the rule that picks one for a device. */
object AskOpenModels {
  private const val GIB = 1024L * 1024L * 1024L

  // both run LiteRT-LM's LFM2 tool parser (calls look like [playTitle(title="Dune")]
  // between <|tool_call_start|> and <|tool_call_end|>). the v0200 builds fix the
  // short-convolution state that older LFM files kept between conversations.

  /** LFM2.5 1.2B Instruct, int8. About 1.9 GB peak memory on the CPU. */
  val lfm25_1_2b: AskOpenModelSpec =
    AskOpenModelSpec(
      name = "LFM2.5 1.2B",
      url = "https://huggingface.co/litert-community/LFM2.5-1.2B-Instruct/resolve/main/LFM2.5-1.2B-Instruct_int8_v0200.litertlm",
      fileName = "LFM2.5-1.2B-Instruct_int8_v0200.litertlm",
      bytes = 1_248_985_088L,
      sha256 = "1daff49ce91983f18e7f55eaa55e61e370ca960435d390dad2d962fb75bc8f30",
      // "6 GB" phones and up; a 4 GB phone leaves too little for a 1.9 GB model and the app
      minimumRamBytes = 5L * GIB,
      contextTokens = 4096,
    )

  /**
   * LFM2.5 350M, int8. On the arm64 emulator it uses about 0.9 GB of
   * anonymous memory once the conversation starts, plus the mapped model.
   */
  val lfm25_350m: AskOpenModelSpec =
    AskOpenModelSpec(
      name = "LFM2.5 350M",
      url = "https://huggingface.co/litert-community/LFM2.5-350M/resolve/main/LFM2.5-350M_int8_v0200.litertlm",
      fileName = "LFM2.5-350M_int8_v0200.litertlm",
      bytes = 406_388_736L,
      sha256 = "86ec4d2d36b3a3b982fc90ff7a95b673f85444d6cfc70d926320d9e460b66d53",
      // "2 GB" phones report about 1.8 GiB
      minimumRamBytes = 3L * GIB / 2,
      // this model is for low-memory phones. each 1,024 tokens of context cost about
      // 200 MB on the emulator, and 3,072 still leaves about 900 tokens of history
      // after the ~1,100 token preface and the reply reserve.
      contextTokens = 3072,
    )

  /**
   * Gemma 4 E2B (Apache 2.0), the open release of the model behind Gemini
   * Nano 4, with Google's mixed 2, 4 and 8 bit weights. The model card puts
   * its CPU peak at about 1.7 GB on a Galaxy S26 Ultra. LiteRT-LM reads its
   * tool calls with the Gemma 4 parser. Not in [all] until the eval runs.
   */
  val gemma4_e2b: AskOpenModelSpec =
    AskOpenModelSpec(
      name = "Gemma 4 E2B",
      url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
      fileName = "gemma-4-E2B-it.litertlm",
      bytes = 2_588_147_712L,
      sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
      minimumRamBytes = 5L * GIB,
      contextTokens = 4096,
    )

  /** Every model the eval can run, including ones the app does not pick yet. */
  val candidates: List<AskOpenModelSpec> get() = all + gemma4_e2b

  /** Largest first: a device gets the largest model it has the memory for. */
  val all: List<AskOpenModelSpec> = listOf(lfm25_1_2b, lfm25_350m)

  /**
   * The model this device should run, or null when it can run none. The
   * one place for the rule: a 64-bit Arm CPU (the LiteRT-LM CPU kernels
   * the files are tuned for) and enough total memory.
   */
  fun choose(device: AskDeviceProfile, models: List<AskOpenModelSpec> = all): AskOpenModelSpec? {
    if ("arm64-v8a" !in device.abis) return null
    return models.firstOrNull { device.totalRamBytes >= it.minimumRamBytes }
  }
}
