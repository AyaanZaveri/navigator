package app.navigator.core

import kotlin.math.abs

// parity: search.tennis-portraits
/** The source ID is private to the roster. Image requests use the file hash. */
public data class TennisPortrait internal constructor(public val url: String, private val yaw: Double) {
  public fun mirrored(leading: Boolean): Boolean = if (leading) yaw < -0.2 else yaw > 0.2

  internal companion object {
    const val base = "https://raw.githubusercontent.com/AyaanZaveri/navigator/athlete-portraits"
    const val maxBytes = 3 * 1024 * 1024
    private val idPattern = Regex("Q[1-9][0-9]{0,11}")
    private val hashPattern = Regex("[0-9a-f]{64}")

    fun index(data: ByteArray): Map<String, TennisPortrait>? {
      if (data.size > maxBytes || data.lastOrNull() != 10.toByte()) return null
      val lines = data.decodeToString().dropLast(1).split('\n', limit = 30_002)
      if (lines.first() != "# navigator-portraits-v1" || lines.size > 30_001) return null
      val result = HashMap<String, TennisPortrait>()
      for (line in lines.drop(1)) {
        val fields = line.split('\t', limit = 4)
        if (fields.size != 3) return null
        val (id, hash, angle) = fields
        val yaw = angle.toDoubleOrNull() ?: return null
        if (!idPattern.matches(id) || !hashPattern.matches(hash) || id in result || !yaw.isFinite() || abs(yaw) > 1.57) return null
        result[id] = TennisPortrait("$base/portraits/$hash.webp", yaw)
      }
      return result
    }
  }
}
