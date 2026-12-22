package app.navigator.player

/**
 * Where each moment of a live MPEG-TS stream sits in its bytes, read from
 * the stream's own clock as it arrives. A transport stream has no index and
 * a live one no length, so without this the player could not go back.
 *
 * Not thread safe: [LiveRecording] calls it under its lock.
 */
internal class TransportStreamIndex {
  /** A place a decoder can start from, or a rough one when [key] is false. */
  private class Point(val seconds: Double, val offset: Long, val key: Boolean)

  private val points = ArrayDeque<Point>()
  private val carry = ByteArray(PACKET)
  private var carried = 0
  private var clockPid = -1
  private var lastClock = -1L

  /** Seconds from the first clock reading to the last one. */
  var edge: Double = 0.0
    private set

  /** The first moment that is still there. */
  val start: Double get() = points.firstOrNull()?.seconds ?: 0.0

  /** The clock jumped, so times after it no longer match the player's. */
  var broken: Boolean = false
    private set

  /** Reads the next bytes. [position] is where the first of them sits in the stream. */
  fun feed(bytes: ByteArray, count: Int, position: Long) {
    var at = 0
    if (carried > 0) {
      val needed = minOf(PACKET - carried, count)
      bytes.copyInto(carry, carried, 0, needed)
      carried += needed
      at = needed
      if (carried < PACKET) return
      read(carry, 0, position + at - PACKET)
      carried = 0
    }
    while (at < count) {
      // a damaged stream loses its place; every packet starts with the same byte.
      if (bytes[at] != SYNC) {
        at += 1
        continue
      }
      if (count - at < PACKET) {
        bytes.copyInto(carry, 0, at, count)
        carried = count - at
        return
      }
      read(bytes, at, position + at)
      at += PACKET
    }
  }

  private fun read(bytes: ByteArray, at: Int, offset: Long) {
    if (bytes[at] != SYNC) return
    fun byte(index: Int) = bytes[at + index].toInt() and 0xFF
    // only a packet with an adaptation field can carry the clock.
    if (byte(3) and 0x20 == 0 || byte(4) == 0) return
    val pid = (byte(1) and 0x1F shl 8) or byte(2)
    val flags = byte(5)
    if (flags and 0x10 != 0 && byte(4) >= 7) {
      if (clockPid < 0) clockPid = pid
      if (pid == clockPid) {
        advance((byte(6).toLong() shl 25) or (byte(7).toLong() shl 17) or (byte(8).toLong() shl 9) or (byte(9).toLong() shl 1) or (byte(10).toLong() shr 7))
      }
    }
    if (pid != clockPid) return
    // the clock usually travels with the video, whose keyframes carry this flag.
    val key = flags and 0x40 != 0
    val last = points.lastOrNull()
    if (last == null || key || edge - last.seconds >= SPACING) points.addLast(Point(edge, offset, key))
  }

  private fun advance(clock: Long) {
    if (lastClock >= 0) {
      // the clock has 33 bits and starts again after 26 hours.
      val step = Math.floorMod(clock - lastClock, 1L shl 33) / 90_000.0
      if (step <= MAX_STEP) edge += step else broken = true
    }
    lastClock = clock
  }

  /** Forgets what sits before [offset], which the recording no longer has. */
  fun dropBefore(offset: Long) {
    while (points.isNotEmpty() && points.first().offset < offset) points.removeFirst()
  }

  /** Where to read from to show [seconds]: the time and the byte of a point at or before it. */
  fun point(seconds: Double): Pair<Double, Long>? {
    // a picture's time runs up to a second ahead of the clock in the same place.
    val target = seconds - 0.5
    val before = points.lastOrNull { it.key && it.seconds <= target }
    val near = points.lastOrNull { it.seconds <= target - 4 }
    // a stream that does not mark its keyframes starts a little early and waits for one.
    val best = if (before != null && (near == null || seconds - before.seconds < 15)) before else near ?: points.firstOrNull()
    return best?.let { it.seconds to it.offset }
  }

  companion object {
    const val PACKET = 188
    const val SYNC: Byte = 0x47

    /** The gap between points that are not keyframes, in seconds. */
    private const val SPACING = 1.0

    /** The clock comes ten times a second; a longer gap means another program or a cut. */
    private const val MAX_STEP = 5.0

    /** Whether a file starts as a transport stream. */
    fun matches(head: ByteArray): Boolean =
      head.isNotEmpty() && head[0] == SYNC && (head.size <= PACKET || head[PACKET] == SYNC)
  }
}
