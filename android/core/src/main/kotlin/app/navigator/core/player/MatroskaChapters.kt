package app.navigator.core.player

import app.navigator.core.PlaybackChapter

/**
 * Reads the chapter list stored inside a Matroska (MKV or WebM) file.
 *
 * media3 does not read Matroska chapters, and many servers (the owner's
 * AIOMetadata server among them) send no chapters of their own. The iOS
 * player gets these from AVFoundation or FFmpeg; this is the Android
 * counterpart. It reads only the few kilobytes it needs, through [reader],
 * so it also works over HTTP range requests.
 */
public object MatroskaChapters {
  /** Reads up to [length] bytes at [position]; fewer only at the end of the file. */
  public fun interface Reader {
    public fun read(position: Long, length: Int): ByteArray
  }

  /** Chapters of the default edition, sorted, or empty when the file has none or is not Matroska. */
  public fun read(reader: Reader): List<PlaybackChapter> = try {
    parse(Cursor(reader))
  } catch (_: MalformedException) {
    emptyList()
  }

  private const val ID_EBML = 0x1A45DFA3L
  private const val ID_SEGMENT = 0x18538067L
  private const val ID_SEEK_HEAD = 0x114D9B74L
  private const val ID_SEEK = 0x4DBBL
  private const val ID_SEEK_ID = 0x53ABL
  private const val ID_SEEK_POSITION = 0x53ACL
  private const val ID_CHAPTERS = 0x1043A770L
  private const val ID_CLUSTER = 0x1F43B675L
  private const val ID_EDITION = 0x45B9L
  private const val ID_EDITION_DEFAULT = 0x45DBL
  private const val ID_EDITION_HIDDEN = 0x45BDL
  private const val ID_EDITION_ORDERED = 0x45DDL
  private const val ID_ATOM = 0xB6L
  private const val ID_TIME_START = 0x91L
  private const val ID_FLAG_HIDDEN = 0x98L
  private const val ID_FLAG_ENABLED = 0x4598L
  private const val ID_DISPLAY = 0x80L
  private const val ID_STRING = 0x85L

  /** Top-level elements walked before giving up on finding the chapters. */
  private const val MAX_TOP_LEVEL = 64

  /** A chapters element larger than this is not a real chapter list. */
  private const val MAX_CHAPTERS_BYTES = 1 shl 20

  private class MalformedException : Exception()

  private data class Header(val id: Long, val dataStart: Long, val size: Long) {
    val end: Long get() = if (size < 0) Long.MAX_VALUE else dataStart + size
  }

  private fun parse(cursor: Cursor): List<PlaybackChapter> {
    val ebml = cursor.header(0) ?: return emptyList()
    if (ebml.id != ID_EBML || ebml.size < 0) return emptyList()
    val segment = cursor.header(ebml.end) ?: return emptyList()
    if (segment.id != ID_SEGMENT) return emptyList()

    // chapters usually sit before the first cluster. when they come later
    // (some muxers write them at the end), the seek head says where.
    var position = segment.dataStart
    var seekTarget: Long? = null
    for (step in 0 until MAX_TOP_LEVEL) {
      if (position >= segment.end) break
      val element = cursor.header(position) ?: break
      if (element.id == ID_CHAPTERS) return chapters(cursor, element)
      if (element.id == ID_CLUSTER || element.size < 0) break
      if (element.id == ID_SEEK_HEAD) {
        seekTarget = seekTarget ?: seekPosition(cursor, element)?.let { segment.dataStart + it }
      }
      position = element.end
    }
    val target = seekTarget ?: return emptyList()
    val chapters = cursor.header(target)?.takeIf { it.id == ID_CHAPTERS } ?: return emptyList()
    return chapters(cursor, chapters)
  }

  private fun seekPosition(cursor: Cursor, seekHead: Header): Long? {
    val body = cursor.body(seekHead) ?: return null
    for (seek in children(body)) {
      if (seek.id != ID_SEEK) continue
      var id: Long? = null
      var target: Long? = null
      for (field in children(seek.data)) {
        when (field.id) {
          ID_SEEK_ID -> id = unsigned(field.data)
          ID_SEEK_POSITION -> target = unsigned(field.data)
        }
      }
      if (id == ID_CHAPTERS && target != null) return target
    }
    return null
  }

  private fun chapters(cursor: Cursor, element: Header): List<PlaybackChapter> {
    val body = cursor.body(element) ?: return emptyList()
    val editions = children(body).filter { it.id == ID_EDITION }.mapNotNull { edition(it.data) }
    // ordered editions point into other files or reorder this one, so their
    // times are not the playback clock.
    val usable = editions.filter { !it.ordered }
    val chosen = usable.firstOrNull { it.default && !it.hidden } ?: usable.firstOrNull { !it.hidden } ?: usable.firstOrNull()
    return chosen?.chapters.orEmpty().sortedBy { it.startSeconds }.distinctBy { it.startSeconds }
  }

  private class Edition(val default: Boolean, val hidden: Boolean, val ordered: Boolean, val chapters: List<PlaybackChapter>)

  private fun edition(data: ByteArray): Edition? {
    var default = false
    var hidden = false
    var ordered = false
    val chapters = mutableListOf<PlaybackChapter>()
    for (field in children(data)) {
      when (field.id) {
        ID_EDITION_DEFAULT -> default = unsigned(field.data) == 1L
        ID_EDITION_HIDDEN -> hidden = unsigned(field.data) == 1L
        ID_EDITION_ORDERED -> ordered = unsigned(field.data) == 1L
        ID_ATOM -> atom(field.data)?.let(chapters::add)
      }
    }
    return Edition(default, hidden, ordered, chapters)
  }

  private fun atom(data: ByteArray): PlaybackChapter? {
    var start: Long? = null
    var hidden = false
    var enabled = true
    var name: String? = null
    for (field in children(data)) {
      when (field.id) {
        ID_TIME_START -> start = unsigned(field.data)
        ID_FLAG_HIDDEN -> hidden = unsigned(field.data) == 1L
        ID_FLAG_ENABLED -> enabled = unsigned(field.data) != 0L
        ID_DISPLAY -> if (name == null) {
          name = children(field.data).firstOrNull { it.id == ID_STRING }?.data?.toString(Charsets.UTF_8)?.trimEnd('\u0000')?.trim()
        }
      }
    }
    val nanos = start ?: return null
    if (hidden || !enabled || nanos < 0) return null
    return PlaybackChapter(name = name?.takeIf { it.isNotEmpty() }, startSeconds = nanos / 1_000_000_000.0)
  }

  private class Child(val id: Long, val data: ByteArray)

  /** The child elements of an element body already in memory. */
  private fun children(data: ByteArray): List<Child> {
    val result = mutableListOf<Child>()
    var offset = 0
    while (offset < data.size) {
      val id = vint(data, offset, keepMarker = true) ?: break
      val size = vint(data, offset + id.second, keepMarker = false) ?: break
      val start = offset + id.second + size.second
      if (size.first < 0 || start + size.first > data.size) break
      result += Child(id.first, data.copyOfRange(start, (start + size.first).toInt()))
      offset = (start + size.first).toInt()
    }
    return result
  }

  private fun unsigned(data: ByteArray): Long {
    if (data.size > 8) throw MalformedException()
    var value = 0L
    for (byte in data) value = (value shl 8) or (byte.toLong() and 0xFF)
    return value
  }

  /**
   * Reads an EBML variable-length integer: (value, length in bytes). A size
   * with every value bit set means unknown and reads as -1.
   */
  private fun vint(data: ByteArray, offset: Int, keepMarker: Boolean): Pair<Long, Int>? {
    if (offset >= data.size) return null
    val first = data[offset].toInt() and 0xFF
    if (first == 0) return null
    val length = Integer.numberOfLeadingZeros(first) - 23
    if (length > (if (keepMarker) 4 else 8) || offset + length > data.size) return null
    var value = if (keepMarker) first.toLong() else (first and (0xFF shr length)).toLong()
    var allOnes = !keepMarker && value == (0xFF shr length).toLong()
    for (index in 1 until length) {
      val byte = data[offset + index].toInt() and 0xFF
      if (byte != 0xFF) allOnes = false
      value = (value shl 8) or byte.toLong()
    }
    return (if (allOnes) -1L else value) to length
  }

  /** Reads element headers and bodies through [reader], one block at a time. */
  private class Cursor(private val reader: Reader) {
    private var blockStart = -1L
    private var block = ByteArray(0)

    fun header(position: Long): Header? {
      val bytes = bytes(position, 12) ?: return null
      val id = vint(bytes, 0, keepMarker = true) ?: return null
      val size = vint(bytes, id.second, keepMarker = false) ?: return null
      return Header(id.first, position + id.second + size.second, size.first)
    }

    fun body(element: Header): ByteArray? {
      if (element.size < 0 || element.size > MAX_CHAPTERS_BYTES) return null
      val bytes = bytes(element.dataStart, element.size.toInt()) ?: return null
      return bytes.takeIf { it.size.toLong() == element.size }
    }

    private fun bytes(position: Long, length: Int): ByteArray? {
      if (position < 0) return null
      val inBlock = position - blockStart
      if (blockStart >= 0 && inBlock >= 0 && inBlock + length <= block.size) {
        return block.copyOfRange(inBlock.toInt(), (inBlock + length).toInt())
      }
      block = reader.read(position, maxOf(length, BLOCK))
      blockStart = position
      if (block.isEmpty()) return null
      return block.copyOfRange(0, minOf(length, block.size))
    }

    private companion object {
      /** Header reads fetch this much, so a walk over small elements needs one request. */
      const val BLOCK = 64 * 1024
    }
  }
}
