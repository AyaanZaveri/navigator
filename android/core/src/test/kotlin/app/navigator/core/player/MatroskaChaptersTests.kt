package app.navigator.core.player

import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class MatroskaChaptersTests {
  @Test fun `reads the chapters ffmpeg writes`() {
    // made by ffmpeg 8 from an ffmetadata file: 64x36 h264, three chapters, about 10 KB.
    val file = requireNotNull(javaClass.getResourceAsStream("/chapters-ffmpeg.mkv")).use { it.readBytes() }
    val chapters = MatroskaChapters.read(reader(file))
    assertEquals(listOf("Cold open" to 0.0, "Café scene" to 1.5, "Credits" to 3.25), chapters.map { it.name to it.startSeconds })
  }

  @Test fun `reads chapters that come before the first cluster`() {
    val file = mkv(info(), chaptersElement(edition(atom(0, "Opening"), atom(312_500, "Heist"))), cluster())
    val chapters = MatroskaChapters.read(reader(file))
    assertEquals(listOf("Opening" to 0.0, "Heist" to 312.5), chapters.map { it.name to it.startSeconds })
  }

  @Test fun `follows the seek head to chapters written after the clusters`() {
    val head = info() + cluster(size = 200_000)
    val seekHeadSize = seekHead(0).size
    val target = (seekHeadSize + head.size).toLong()
    val file = mkv(seekHead(target), head, chaptersElement(edition(atom(0, null), atom(90_000, "Two"))))
    val chapters = MatroskaChapters.read(reader(file))
    assertEquals(listOf(null to 0.0, "Two" to 90.0), chapters.map { it.name to it.startSeconds })
  }

  @Test fun `skips hidden and disabled chapters and ordered editions`() {
    val ordered = edition(atom(0, "Elsewhere"), ordered = true)
    val main = edition(
      atom(0, "One"),
      atom(10_000, "Hidden", hidden = true),
      atom(20_000, "Off", enabled = false),
      atom(30_000, "Two"),
      default = true,
    )
    val chapters = MatroskaChapters.read(reader(mkv(chaptersElement(ordered, main), cluster())))
    assertEquals(listOf("One", "Two"), chapters.map { it.name })
  }

  @Test fun `sorts chapters and drops repeated starts`() {
    val file = mkv(chaptersElement(edition(atom(60_000, "B"), atom(0, "A"), atom(60_000, "B again"))))
    assertEquals(listOf("A", "B"), MatroskaChapters.read(reader(file)).map { it.name })
  }

  @Test fun `returns nothing for a file that is not matroska or has no chapters`() {
    assertTrue(MatroskaChapters.read(reader(ByteArray(4096) { 7 })).isEmpty())
    assertTrue(MatroskaChapters.read(reader(ByteArray(0))).isEmpty())
    assertTrue(MatroskaChapters.read(reader(mkv(info(), cluster()))).isEmpty())
  }

  @Test fun `reads in blocks instead of one request per element`() {
    var reads = 0
    val file = mkv(info(), chaptersElement(edition(atom(0, "Only"))), cluster())
    MatroskaChapters.read { position, length ->
      reads += 1
      file.copyOfRange(position.toInt().coerceAtMost(file.size), (position + length).toInt().coerceAtMost(file.size))
    }
    assertEquals(1, reads)
  }

  // MARK: a tiny matroska writer

  private fun reader(file: ByteArray) = MatroskaChapters.Reader { position, length ->
    val start = position.toInt().coerceAtMost(file.size)
    file.copyOfRange(start, (position + length).coerceAtMost(file.size.toLong()).toInt())
  }

  private fun mkv(vararg children: ByteArray): ByteArray =
    element(0x1A45DFA3, element(0x4282, "matroska".toByteArray())) + element(0x18538067, *children)

  private fun info() = element(0x1549A966, element(0x2AD7B1, uint(1_000_000)))

  private fun cluster(size: Int = 32) = element(0x1F43B675, ByteArray(size))

  private fun seekHead(position: Long) = element(
    0x114D9B74,
    element(0x4DBB, element(0x53AB, byteArrayOf(0x10, 0x43, 0xA7.toByte(), 0x70)), element(0x53AC, uint(position, width = 8))),
  )

  private fun chaptersElement(vararg editions: ByteArray) = element(0x1043A770, *editions)

  private fun edition(vararg atoms: ByteArray, default: Boolean = false, ordered: Boolean = false): ByteArray {
    val flags = (if (default) element(0x45DB, uint(1)) else ByteArray(0)) + (if (ordered) element(0x45DD, uint(1)) else ByteArray(0))
    return element(0x45B9, flags, *atoms)
  }

  private fun atom(startMillis: Long, name: String?, hidden: Boolean = false, enabled: Boolean = true): ByteArray {
    val parts = mutableListOf(element(0x73C4, uint(startMillis + 1)), element(0x91, uint(startMillis * 1_000_000)))
    if (hidden) parts += element(0x98, uint(1))
    if (!enabled) parts += element(0x4598, uint(0))
    if (name != null) parts += element(0x80, element(0x85, name.toByteArray()), element(0x437C, "eng".toByteArray()))
    return element(0xB6, *parts.toTypedArray())
  }

  private fun element(id: Long, vararg body: ByteArray): ByteArray {
    val data = body.fold(ByteArray(0)) { all, part -> all + part }
    val out = ByteArrayOutputStream()
    var shift = (java.lang.Long.numberOfLeadingZeros(id) / 8).let { (7 - it) * 8 }
    while (shift >= 0) {
      out.write(((id shr shift) and 0xFF).toInt())
      shift -= 8
    }
    // an 8-byte size keeps the writer simple; readers accept any length.
    out.write(0x01)
    for (index in 6 downTo 0) out.write(((data.size.toLong() shr (index * 8)) and 0xFF).toInt())
    out.write(data)
    return out.toByteArray()
  }

  private fun element(id: Int, vararg body: ByteArray) = element(id.toLong(), *body)

  private fun uint(value: Long, width: Int = 8): ByteArray = ByteArray(width) { index -> (value shr ((width - 1 - index) * 8)).toByte() }
}
