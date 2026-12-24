package app.navigator.core.player

import kotlin.math.abs

// a stream's stated rate is a guess from its first few frames: the same
// channel said 25 one minute and 50 the next. its time stamps do not guess.
/**
 * Counts the pictures in an MPEG transport stream, which is what nearly
 * every live channel is. Swift changes the struct in place; so does this.
 */
class TransportFrames {
  private var rest = ByteArray(0)
  private var used = 0
  private var tableID: Int? = null
  private var videoID: Int? = null
  private val stamps = ArrayList<Long>()

  /** No picture so far. */
  val isEmpty: Boolean get() = stamps.isEmpty()

  /** Enough pictures for a rate. */
  val isDone: Boolean
    get() {
      if (stamps.size < 48) return false
      return (stamps.max() - stamps.min()).toDouble() / clock >= 2
    }

  fun read(data: ByteArray, count: Int = data.size) {
    // keep what is left of the last piece, then add the new one.
    val kept = used
    val next = ByteArray(kept + count)
    System.arraycopy(rest, 0, next, 0, kept)
    System.arraycopy(data, 0, next, kept, count)
    var at = 0
    while (at + 2 * size <= next.size) {
      // two in a row, so a stray byte of video does not pass for the start of a packet.
      if (next[at] != SYNC || next[at + size] != SYNC) {
        at += 1
        continue
      }
      packet(next, at)
      at += size
    }
    rest = next.copyOfRange(at, next.size)
    used = rest.size
  }

  private fun packet(bytes: ByteArray, start: Int) {
    fun at(index: Int) = bytes[start + index].toInt() and 0xFF
    // only packets that begin something: a table, or a picture.
    if (at(1) and 0x40 == 0) return
    val id = (at(1) and 0x1F shl 8) or at(2)
    val control = at(3) shr 4 and 3
    if (control and 1 == 0) return
    val skip = if (control and 2 != 0) 5 + at(4) else 4
    if (skip >= size) return
    val load = bytes.copyOfRange(start + skip, start + size)
    if (id == 0) {
      programs(load)
    } else if (id == tableID) {
      streams(load)
    } else if (id == videoID) {
      picture(load)
    }
  }

  /** Where a table is in the load: from its first byte to its end. */
  private fun table(load: ByteArray, id: Int): IntRange? {
    val pointer = load.firstOrNull()?.let { it.toInt() and 0xFF } ?: return null
    if (load.size <= pointer + 4 || u(load, pointer + 1) != id) return null
    val end = pointer + 4 + ((u(load, pointer + 2) and 0x0F shl 8) or u(load, pointer + 3)) - 4
    // a table that goes on in the next packet still names its first streams here.
    return (pointer + 1) until maxOf(pointer + 1, minOf(end, load.size))
  }

  private fun programs(load: ByteArray) {
    if (tableID != null) return
    val table = table(load, 0) ?: return
    var at = table.first + 8
    while (at < table.last + 1 - 3) {
      if (load[at].toInt() != 0 || load[at + 1].toInt() != 0) {
        tableID = (u(load, at + 2) and 0x1F shl 8) or u(load, at + 3)
        return
      }
      at += 4
    }
  }

  private fun streams(load: ByteArray) {
    if (videoID != null) return
    val table = table(load, 2) ?: return
    if (table.last + 1 - table.first <= 12) return
    val end = table.last + 1
    var at = table.first + 12 + ((u(load, table.first + 10) and 0x0F shl 8) or u(load, table.first + 11))
    while (at + 4 < end) {
      if (u(load, at) in videoTypes) {
        videoID = (u(load, at + 1) and 0x1F shl 8) or u(load, at + 2)
        return
      }
      at += 5 + ((u(load, at + 3) and 0x0F shl 8) or u(load, at + 4))
    }
  }

  private fun picture(load: ByteArray) {
    if (load.size <= 13 || load[0].toInt() != 0 || load[1].toInt() != 0 || load[2].toInt() != 1 || u(load, 7) and 0x80 == 0) return
    val high = (u(load, 9) shr 1 and 7).toLong() shl 30
    val middle = (u(load, 10).toLong() shl 22) or ((u(load, 11) shr 1).toLong() shl 15)
    stamps.add(high or middle or (u(load, 12).toLong() shl 7) or (u(load, 13) shr 1).toLong())
  }

  /** Pictures each second, or null when there are too few to say. */
  val rate: Double?
    get() {
      if (stamps.size < 24) return null
      // pictures travel out of order.
      val sorted = stamps.sorted()
      val gaps = sorted.zipWithNext { one, other -> (other - one).toDouble() }.filter { it > 0 }.sorted()
      if (gaps.isEmpty()) return null
      // some providers round to milliseconds, so the middle gap alone is off; and a jump in the clock is no gap.
      val middle = gaps[gaps.size / 2]
      val usual = gaps.filter { abs(it - middle) < middle * 0.3 }
      val rate = clock * usual.size / usual.sum()
      val near = standardRates.minBy { abs(it - rate) }
      return if (abs(near - rate) < near * 0.02) near else rate
    }

  private fun u(bytes: ByteArray, index: Int): Int = bytes[index].toInt() and 0xFF

  private companion object {
    const val size = 188
    const val clock = 90_000.0
    const val SYNC: Byte = 0x47
    val videoTypes = setOf(0x01, 0x02, 0x10, 0x1B, 0x24, 0x33, 0x42, 0xEA)
    val standardRates = listOf(24_000 / 1001.0, 24.0, 25.0, 30_000 / 1001.0, 30.0, 50.0, 60_000 / 1001.0, 60.0, 100.0, 120_000 / 1001.0, 120.0)
  }
}
