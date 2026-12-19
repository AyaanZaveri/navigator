package app.navigator.core.player

import java.math.BigInteger

/**
 * Builds a [KeyframeIndex] from a Matroska or MP4/MOV file and reads single
 * keyframes from it. A plain Kotlin port of `EBML` and `ContainerParser` in
 * `KeyframePreviewer.swift`; keep the two in step.
 *
 * Everything goes through [KeyframeByteReader], so the same code works over
 * HTTP range requests. Only H.264 and HEVC tracks are indexed.
 */
public object KeyframeIndexer {
  /**
   * The keyframe index of the file behind [reader], or null when the
   * container or codec is unsupported or the data is malformed. Errors that
   * [reader] throws (IO, cancellation) propagate.
   */
  public suspend fun build(reader: KeyframeByteReader): KeyframeIndex? = try {
    parse(reader)
  } catch (_: IndexFailure) {
    null
  } catch (_: IndexOutOfBoundsException) {
    // a length that slipped past a guard is still malformed data, never a crash.
    null
  }

  /**
   * The sample bytes of keyframe [entry]: length-prefixed NAL units with any
   * Matroska header stripping put back, ready for a decoder configured with
   * the track's avcC or hvcC. [guessBytes] is how much to read for a Matroska
   * block in the first request; a larger block costs one more read. Null when
   * the block is malformed or laced.
   */
  public suspend fun frame(
    index: KeyframeIndex,
    entry: KeyframeEntry,
    guessBytes: Long,
    reader: KeyframeByteReader,
  ): ByteArray? = try {
    extractFrame(index, entry, guessBytes, reader)
  } catch (_: IndexFailure) {
    null
  } catch (_: IndexOutOfBoundsException) {
    null
  }

  // swift throws IndexError.unsupported or .malformed; both end as null here.
  private class IndexFailure(reason: String) : Exception(reason) {
    override fun fillInStackTrace(): Throwable = this
  }

  private fun malformed(): Nothing = throw IndexFailure("malformed")

  private fun unsupported(): Nothing = throw IndexFailure("unsupported")

  private const val HEAD_READ_SIZE = 256L * 1024

  private suspend fun KeyframeByteReader.fetch(position: Long, length: Long): ByteArray {
    // an overflowed offset from a bad size field is malformed data, not a reader bug.
    if (position < 0 || length < 0) malformed()
    if (length == 0L) return ByteArray(0)
    return read(position, length)
  }

  private suspend fun parse(reader: KeyframeByteReader): KeyframeIndex {
    val head = reader.fetch(0, HEAD_READ_SIZE)
    if (head.size < 12) malformed()
    val b = Bytes(head)
    if (b[0] == 0x1A && b[1] == 0x45 && b[2] == 0xDF && b[3] == 0xA3) {
      return parseMatroska(head, reader)
    }
    if (b[4] == 0x66 && b[5] == 0x74 && b[6] == 0x79 && b[7] == 0x70) {
      return parseMP4(head, reader)
    }
    unsupported()
  }

  // MARK: matroska

  private class Element(val id: Int, val body: Bytes)

  private suspend fun readElement(reader: KeyframeByteReader, pos: Long): Element {
    val buf = reader.fetch(pos, 128L * 1024)
    val h = Ebml.header(Bytes(buf), 0) ?: unsupported()
    if (h.size == Ebml.UNKNOWN_SIZE) unsupported()
    val total = h.headerLen + h.size
    if (total <= buf.size) return Element(h.id, Bytes(buf, h.headerLen, total.toInt()))
    // a body past 2 GiB cannot sit in one array; no real index is that large.
    if (total > Int.MAX_VALUE) malformed()
    val rest = reader.fetch(pos + buf.size, total - buf.size)
    val body = ByteArray(buf.size - h.headerLen + rest.size)
    buf.copyInto(body, 0, h.headerLen, buf.size)
    rest.copyInto(body, buf.size - h.headerLen)
    if (body.size < h.size) malformed()
    return Element(h.id, Bytes(body))
  }

  private suspend fun parseMatroska(head: ByteArray, reader: KeyframeByteReader): KeyframeIndex {
    val hb = Bytes(head)
    val ebml = Ebml.header(hb, 0)
    if (ebml == null || ebml.id != Ebml.EBML || ebml.size == Ebml.UNKNOWN_SIZE) unsupported()
    if (ebml.size > head.size) malformed()
    val segPos = ebml.headerLen + ebml.size.toInt()
    val seg = Ebml.header(hb, segPos)
    if (seg == null || seg.id != Ebml.SEGMENT) malformed()
    val ebmlEnd = segPos + seg.headerLen
    val dataStart = ebmlEnd.toLong()

    val seeks = mutableListOf<Pair<Int, Long>>()
    var infoBody: Bytes? = null
    var tracksBody: Bytes? = null
    var cuesBody: Bytes? = null

    fun collectSeeks(body: Bytes) {
      for ((eid, child) in Ebml.children(body)) {
        if (eid != Ebml.SEEK) continue
        val idBytes = Ebml.find(child, Ebml.SEEK_ID) ?: continue
        val posBytes = Ebml.find(child, Ebml.SEEK_POSITION) ?: continue
        seeks += Ebml.uint(idBytes).toInt() to (dataStart + Ebml.uint(posBytes))
      }
    }

    // walk the top level up to the first cluster; what sits past the head
    // read is fetched only for the four elements the index needs.
    var cursor = ebmlEnd
    while (cursor < head.size) {
      val h = Ebml.header(hb, cursor) ?: break
      if (h.id == Ebml.CLUSTER || h.size == Ebml.UNKNOWN_SIZE) break
      val end = cursor.toLong() + h.headerLen + minOf(h.size, Long.MAX_VALUE / 2)
      val body = if (end <= head.size) {
        hb.slice(cursor + h.headerLen, end.toInt())
      } else if (h.id == Ebml.INFO || h.id == Ebml.TRACKS || h.id == Ebml.SEEK_HEAD || h.id == Ebml.CUES) {
        readElement(reader, cursor.toLong()).body
      } else {
        break
      }
      when (h.id) {
        Ebml.SEEK_HEAD -> collectSeeks(body)
        Ebml.INFO -> infoBody = body
        Ebml.TRACKS -> tracksBody = body
        Ebml.CUES -> cuesBody = body
      }
      if (end >= head.size) break
      cursor = end.toInt()
    }

    // a seek head may point to a second seek head (mkvmerge does this for cues at the end).
    val secondarySeeks = seeks.filter { it.first == Ebml.SEEK_HEAD }.map { it.second }
    for (pos in secondarySeeks) {
      // swift ignores any error here with try?; reader errors still propagate in this port.
      val element = try {
        readElement(reader, pos)
      } catch (_: IndexFailure) {
        null
      }
      if (element != null && element.id == Ebml.SEEK_HEAD) collectSeeks(element.body)
    }

    if (infoBody == null) {
      seeks.firstOrNull { it.first == Ebml.INFO }?.let { infoBody = readElement(reader, it.second).body }
    }
    if (tracksBody == null) {
      seeks.firstOrNull { it.first == Ebml.TRACKS }?.let { tracksBody = readElement(reader, it.second).body }
    }
    val infoBytes = infoBody ?: malformed()
    val tracksBytes = tracksBody ?: malformed()

    val scaleNs = Ebml.find(infoBytes, Ebml.TIMESTAMP_SCALE)?.let(Ebml::uint) ?: 1_000_000L
    val durationTicks = Ebml.find(infoBytes, Ebml.DURATION)?.let(Ebml::float) ?: 0.0
    val durationMs = maxOf(0.0, durationTicks * unsignedDouble(scaleNs) / 1_000_000.0).toLong()

    var videoTrack: KeyframeTrack? = null
    for ((eid, entry) in Ebml.children(tracksBytes)) {
      if (eid != Ebml.TRACK_ENTRY) continue
      if (Ebml.find(entry, Ebml.TRACK_TYPE)?.let(Ebml::uint) != 1L) continue
      val number = Ebml.find(entry, Ebml.TRACK_NUMBER)?.let(Ebml::uint) ?: continue
      val codecName = Ebml.find(entry, Ebml.CODEC_ID)?.let(Ebml::string) ?: continue
      val priv = Ebml.find(entry, Ebml.CODEC_PRIVATE) ?: continue
      if (priv.isEmpty()) continue
      val video = Ebml.find(entry, Ebml.VIDEO) ?: continue
      val codec = when (codecName) {
        "V_MPEG4/ISO/AVC" -> KeyframeCodec.h264
        "V_MPEGH/ISO/HEVC" -> KeyframeCodec.hevc
        else -> continue
      }
      // dolby vision profile 5, 20 and 10.0 have no sdr or hdr10 base layer, so a
      // plain hevc decode shows wrong colours. the whole file is unsupported.
      var dvNoBase = false
      for ((mid, map) in Ebml.children(entry)) {
        if (mid != Ebml.BLOCK_ADDITION_MAPPING) continue
        val kind = Ebml.find(map, Ebml.BLOCK_ADD_ID_TYPE)?.let(Ebml::uint)
        if (kind == 0x64766343L || kind == 0x64767643L) {
          val rec = Ebml.find(map, Ebml.BLOCK_ADD_ID_EXTRA_DATA)
          if (rec != null && Ebml.isDolbyVisionNoBaseLayer(rec)) dvNoBase = true
        }
      }
      if (dvNoBase) unsupported()

      // header stripping (compression algo 3) removes bytes shared by every
      // frame; they go back in front of each block.
      var headerStrip = ByteArray(0)
      val encs = Ebml.find(entry, Ebml.CONTENT_ENCODINGS)
      if (encs != null) {
        for ((ceid, enc) in Ebml.children(encs)) {
          if (ceid != Ebml.CONTENT_ENCODING) continue
          val comp = Ebml.find(enc, Ebml.CONTENT_COMPRESSION) ?: continue
          if (Ebml.find(comp, Ebml.CONTENT_COMP_ALGO)?.let(Ebml::uint) != 3L) continue
          val settings = Ebml.find(comp, Ebml.CONTENT_COMP_SETTINGS) ?: continue
          headerStrip = settings.copy()
        }
      }

      val pw = clampInt(Ebml.find(video, Ebml.PIXEL_WIDTH)?.let(Ebml::uint) ?: 0)
      val ph = clampInt(Ebml.find(video, Ebml.PIXEL_HEIGHT)?.let(Ebml::uint) ?: 0)
      if (pw <= 0 || ph <= 0) continue
      val dw = clampInt(Ebml.find(video, Ebml.DISPLAY_WIDTH)?.let(Ebml::uint) ?: pw.toLong())
      val dh = clampInt(Ebml.find(video, Ebml.DISPLAY_HEIGHT)?.let(Ebml::uint) ?: ph.toLong())
      val colour = Ebml.find(video, Ebml.COLOUR)
      fun colourField(id: Int, fallback: Long): Int =
        clampInt(colour?.let { Ebml.find(it, id) }?.let(Ebml::uint) ?: fallback)

      videoTrack = KeyframeTrack(
        number = number,
        codec = codec,
        codecPrivate = priv.copy(),
        headerStrip = headerStrip,
        pixelWidth = pw,
        pixelHeight = ph,
        displayWidth = maxOf(1, dw),
        displayHeight = maxOf(1, dh),
        matrix = colourField(Ebml.MATRIX_COEFFICIENTS, 2),
        range = colourField(Ebml.RANGE, 0),
        transfer = colourField(Ebml.TRANSFER_CHARACTERISTICS, 2),
        primaries = colourField(Ebml.PRIMARIES, 2),
      )
      break
    }
    val track = videoTrack ?: unsupported()

    if (cuesBody == null) {
      val cuesPos = seeks.firstOrNull { it.first == Ebml.CUES }?.second ?: unsupported()
      cuesBody = readElement(reader, cuesPos).body
    }
    val cuesBytes = cuesBody ?: unsupported()

    val rawEntries = mutableListOf<KeyframeEntry>()
    for ((cid, point) in Ebml.children(cuesBytes)) {
      if (cid != Ebml.CUE_POINT) continue
      val timeTicks = Ebml.find(point, Ebml.CUE_TIME)?.let(Ebml::uint) ?: 0L
      val timeMs = mulDiv(timeTicks, scaleNs, 1_000_000)
      for ((pid, pos) in Ebml.children(point)) {
        if (pid != Ebml.CUE_TRACK_POSITIONS) continue
        val cueTrack = Ebml.find(pos, Ebml.CUE_TRACK)?.let(Ebml::uint) ?: continue
        if (cueTrack != track.number) continue
        val clusterRel = Ebml.find(pos, Ebml.CUE_CLUSTER_POSITION)?.let(Ebml::uint) ?: continue
        val rel = Ebml.find(pos, Ebml.CUE_RELATIVE_POSITION)?.let(Ebml::uint)
        rawEntries += KeyframeEntry(timeMs = timeMs, offset = dataStart + clusterRel, relative = rel, size = null)
      }
    }
    val deduped = sortAndDedupe(rawEntries)
    if (deduped.isEmpty()) unsupported()
    return KeyframeIndex(KeyframeContainer.matroska, track, durationMs, scaleNs, deduped)
  }

  private fun sortAndDedupe(entries: List<KeyframeEntry>): List<KeyframeEntry> {
    val sorted = entries.sortedBy { it.timeMs }
    val deduped = ArrayList<KeyframeEntry>(sorted.size)
    for (item in sorted) {
      if (deduped.lastOrNull()?.timeMs != item.timeMs) deduped += item
    }
    return deduped
  }

  // MARK: mp4 / mov

  /** Unsigned 16-bit big-endian at [i], or -1 when out of range. */
  private fun u16(b: Bytes, i: Long): Long {
    if (i < 0 || i + 2 > b.size) return -1
    val p = i.toInt()
    return ((b[p] shl 8) or b[p + 1]).toLong()
  }

  /** Unsigned 32-bit big-endian at [i], or -1 when out of range. */
  private fun u32(b: Bytes, i: Long): Long {
    if (i < 0 || i + 4 > b.size) return -1
    val p = i.toInt()
    return (b[p].toLong() shl 24) or (b[p + 1].toLong() shl 16) or (b[p + 2].toLong() shl 8) or b[p + 3].toLong()
  }

  /** 64-bit big-endian at [i], bit for bit (a value past Long.MAX_VALUE reads negative). */
  private fun u64(b: Bytes, i: Long): Long? {
    val hi = u32(b, i)
    val lo = u32(b, i + 4)
    if (hi < 0 || lo < 0) return null
    return (hi shl 32) or lo
  }

  private fun fourcc(b: Bytes, i: Int): String = String(b.array, b.start + i, 4, Charsets.ISO_8859_1)

  private class Box(val kind: String, val body: Bytes)

  private fun boxes(b: Bytes): List<Box> {
    val out = mutableListOf<Box>()
    var i = 0
    val count = b.size
    while (i + 8 <= count) {
      val rawSize = u32(b, i.toLong())
      val kind = fourcc(b, i + 4)
      val head: Int
      val size: Long
      if (rawSize == 1L) {
        size = u64(b, i + 8L) ?: break
        head = 16
      } else if (rawSize == 0L) {
        head = 8
        size = (count - i).toLong()
      } else {
        head = 8
        size = rawSize
      }
      if (size < head || size > count - i) break
      out += Box(kind, b.slice(i + head, i + size.toInt()))
      i += size.toInt()
    }
    return out
  }

  private fun child(b: Bytes, kind: String): Bytes? = boxes(b).firstOrNull { it.kind == kind }?.body

  private suspend fun parseMP4(head: ByteArray, reader: KeyframeByteReader): KeyframeIndex {
    // walk top-level boxes by their headers alone, so a moov after a large
    // mdat costs one 16-byte read per box and then the moov itself.
    var pos = 0L
    var moovBody: Bytes? = null
    while (true) {
      val hdr = if (pos + 16 <= head.size) {
        head.copyOfRange(pos.toInt(), pos.toInt() + 16)
      } else {
        reader.fetch(pos, 16)
      }
      if (hdr.size < 8) malformed()
      val slice = Bytes(hdr)
      val rawSize = u32(slice, 0)
      val kind = fourcc(slice, 4)
      val headLen: Int
      val size: Long
      if (rawSize == 1L) {
        size = u64(slice, 8) ?: malformed()
        headLen = 16
      } else if (rawSize == 0L) {
        malformed()
      } else {
        headLen = 8
        size = rawSize
      }
      // swift traps on these overflows; here they are malformed.
      if (size < 0 || size > Long.MAX_VALUE - pos) malformed()
      if (kind == "moov") {
        val raw = if (pos + size <= head.size) {
          Bytes(head, pos.toInt(), (pos + size).toInt())
        } else {
          if (size > Int.MAX_VALUE) malformed()
          Bytes(reader.fetch(pos, size))
        }
        if (raw.size < headLen) malformed()
        moovBody = raw.slice(headLen, raw.size)
        break
      }
      // fragmented files keep their samples in moof boxes, which the index does not read.
      if (kind == "moof") unsupported()
      pos += maxOf(8L, size)
    }
    val moov = moovBody ?: unsupported()
    if (child(moov, "mvex") != null) unsupported()

    for (box in boxes(moov)) {
      if (box.kind != "trak") continue
      val mdia = child(box.body, "mdia") ?: continue
      val hdlr = child(mdia, "hdlr") ?: continue
      if (hdlr.size < 12) continue
      if (fourcc(hdlr, 8) != "vide") continue
      return parseMP4VideoTrack(mdia)
    }
    unsupported()
  }

  private fun parseMP4VideoTrack(mdia: Bytes): KeyframeIndex {
    val mdhd = child(mdia, "mdhd") ?: malformed()
    if (mdhd.isEmpty()) malformed()
    val minf = child(mdia, "minf") ?: malformed()
    val stbl = child(minf, "stbl") ?: malformed()
    val stsd = child(stbl, "stsd") ?: malformed()
    if (stsd.size <= 8) malformed()
    val first = boxes(stsd.slice(8, stsd.size)).firstOrNull() ?: malformed()
    val entryKind = first.kind
    val entry = first.body

    val ver = mdhd[0]
    val timescale = if (ver == 1) u32(mdhd, 20) else u32(mdhd, 12)
    val duration: Long? = if (ver == 1) u64(mdhd, 24) else u32(mdhd, 16).takeIf { it >= 0 }
    if (timescale <= 0) malformed()
    val ts = timescale

    val codec = when (entryKind) {
      "avc1", "avc3" -> KeyframeCodec.h264
      "hvc1", "hev1", "dvh1", "dvhe" -> KeyframeCodec.hevc
      else -> unsupported()
    }
    val pw = maxOf(0L, u16(entry, 24)).toInt()
    val ph = maxOf(0L, u16(entry, 26)).toInt()
    if (pw <= 0 || ph <= 0) malformed()
    var dw = pw
    val dh = ph
    var priv = ByteArray(0)
    var primaries = 2
    var transfer = 2
    var matrix = 2
    var range = 0
    if (entry.size > 78) {
      for (box in boxes(entry.slice(78, entry.size))) {
        val b = box.body
        when {
          box.kind == "avcC" || box.kind == "hvcC" -> priv = b.copy()
          box.kind == "colr" && b.size >= 11 -> {
            if (fourcc(b, 0) == "nclx") {
              primaries = u16(b, 4).toInt()
              transfer = u16(b, 6).toInt()
              matrix = u16(b, 8).toInt()
              range = if ((b[10] and 0x80) != 0) 2 else 1
            }
          }
          box.kind == "pasp" -> {
            val h = u32(b, 0).let { if (it < 0) 1L else it }
            val v = u32(b, 4).let { if (it < 0) 1L else it }
            if (h > 0 && v > 0) dw = maxOf(1, clampInt(pw * h / v))
          }
          box.kind == "dvcC" || box.kind == "dvvC" -> {
            if (Ebml.isDolbyVisionNoBaseLayer(b)) unsupported()
          }
        }
      }
    }
    if (priv.isEmpty()) unsupported()
    val track = KeyframeTrack(
      number = 1,
      codec = codec,
      codecPrivate = priv,
      headerStrip = ByteArray(0),
      pixelWidth = pw,
      pixelHeight = ph,
      displayWidth = dw,
      displayHeight = dh,
      matrix = matrix,
      range = range,
      transfer = transfer,
      primaries = primaries,
    )

    val stsz = child(stbl, "stsz") ?: malformed()
    val fixed = u32(stsz, 4)
    val sampleCount = u32(stsz, 8)
    if (fixed < 0 || sampleCount < 0) malformed()
    val stsc = child(stbl, "stsc") ?: malformed()
    val stscCount = u32(stsc, 4)
    if (stscCount < 0) malformed()
    val stts = child(stbl, "stts") ?: malformed()

    // each table is checked against its box size up front, which fails the
    // same files the swift per-entry guard does without looping over a bad count.
    val stco = child(stbl, "stco")
    val co64 = child(stbl, "co64")
    val chunkOffsets: LongArray
    if (stco != null && u32(stco, 4) >= 0) {
      val n = u32(stco, 4)
      if (8 + 4 * n > stco.size) malformed()
      chunkOffsets = LongArray(n.toInt()) { u32(stco, 8 + 4L * it) }
    } else if (co64 != null && u32(co64, 4) >= 0) {
      val n = u32(co64, 4)
      if (8 + 8 * n > co64.size) malformed()
      chunkOffsets = LongArray(n.toInt()) { u64(co64, 8 + 8L * it) ?: malformed() }
    } else {
      malformed()
    }

    // the last stsc entry is read without its sample description index, as in swift.
    if (stscCount > 0 && 12 * stscCount + 4 > stsc.size) malformed()
    val runFirst = LongArray(stscCount.toInt()) { u32(stsc, 8 + 12L * it) }
    val runSamples = LongArray(stscCount.toInt()) { u32(stsc, 12 + 12L * it) }
    if (runFirst.isEmpty()) malformed()

    val ctts = child(stbl, "ctts")
    // no stss means every sample is a sync sample.
    val syncList: LongArray? = child(stbl, "stss")?.let { s ->
      val n = u32(s, 4)
      if (n < 0) return@let null
      val available = minOf(n, maxOf(0L, (s.size - 8L) / 4))
      val list = LongArray(available.toInt())
      var count = 0
      for (i in 0 until available.toInt()) {
        val idx = u32(s, 8 + 4L * i)
        if (idx > 0) list[count++] = idx - 1
      }
      list.copyOf(count)
    }

    val entries = mutableListOf<KeyframeEntry>()
    var sample = 0L
    var runIdx = 0
    var dts = 0L
    var sttsIdx = 0L
    var sttsLeft = 0L
    var sttsDelta = 0L
    var cttsIdx = 0L
    var cttsLeft = 0L
    var cttsOffset = 0L
    var nextSync = 0

    for (chunkIdx in chunkOffsets.indices) {
      while (runIdx + 1 < runFirst.size && runFirst[runIdx + 1] <= chunkIdx + 1L) runIdx += 1
      var at = chunkOffsets[chunkIdx]
      var k = 0L
      while (k < runSamples[runIdx]) {
        k += 1
        if (sample >= sampleCount) break
        while (sttsLeft == 0L) {
          val c = u32(stts, 8 + 8 * sttsIdx)
          val d = u32(stts, 12 + 8 * sttsIdx)
          if (c < 0 || d < 0) malformed()
          sttsLeft = c
          sttsDelta = d
          sttsIdx += 1
        }
        if (ctts != null) {
          while (cttsLeft == 0L) {
            val c = u32(ctts, 8 + 8 * cttsIdx)
            val o = u32(ctts, 12 + 8 * cttsIdx)
            if (c < 0 || o < 0) malformed()
            cttsLeft = c
            // read signed whatever the box version; some muxers write negative offsets in version 0.
            cttsOffset = o.toInt().toLong()
            cttsIdx += 1
          }
          cttsLeft -= 1
        }
        val sampleSize = if (fixed != 0L) {
          fixed
        } else {
          u32(stsz, 12 + 4 * sample).also { if (it < 0) malformed() }
        }
        val isSync = if (syncList != null) {
          if (nextSync < syncList.size && syncList[nextSync] == sample) {
            nextSync += 1
            true
          } else {
            false
          }
        } else {
          true
        }
        if (isSync) {
          // edit lists are ignored, as in swift, so times are media times.
          val pts = maxOf(0L, dts + cttsOffset)
          entries += KeyframeEntry(timeMs = mulDiv(pts, 1000, ts), offset = at, relative = null, size = sampleSize)
        }
        at += sampleSize
        dts += sttsDelta
        sttsLeft -= 1
        sample += 1
      }
    }
    val deduped = sortAndDedupe(entries)
    if (deduped.isEmpty()) unsupported()
    val durMs = mulDiv(duration ?: dts, 1000, ts)
    return KeyframeIndex(KeyframeContainer.mp4, track, durMs, 1_000_000, deduped)
  }

  // MARK: frames

  private suspend fun extractFrame(
    index: KeyframeIndex,
    entry: KeyframeEntry,
    guess: Long,
    reader: KeyframeByteReader,
  ): ByteArray {
    entry.size?.let { return reader.fetch(entry.offset, it) }
    val rel = entry.relative
    if (rel != null) {
      // a block near the cluster start comes in the same read as the cluster
      // header; a far one needs the header first to know where the block starts.
      val near = rel < 256 * 1024
      val buf = reader.fetch(entry.offset, if (near) 12 + rel + guess else 12)
      val ch = Ebml.header(Bytes(buf), 0)
      if (ch == null || ch.id != Ebml.CLUSTER) malformed()
      if (near) {
        return extractMkvBlock(index, entry.offset, buf, ch.headerLen + rel.toInt(), reader)
      }
      val base = entry.offset + ch.headerLen + rel
      val blockBuf = reader.fetch(base, guess)
      return extractMkvBlock(index, base, blockBuf, 0, reader)
    }
    // no CueRelativePosition: scan the first 512 KiB of the cluster for the
    // first block of the track at or after the cue time.
    val buf = reader.fetch(entry.offset, 512L * 1024)
    val b = Bytes(buf)
    val ch = Ebml.header(b, 0)
    if (ch == null || ch.id != Ebml.CLUSTER) malformed()
    var i = ch.headerLen
    var clusterTs = 0L
    while (i < buf.size) {
      val eh = Ebml.header(b, i) ?: break
      if (eh.size == Ebml.UNKNOWN_SIZE) break
      val start = i + eh.headerLen
      val end = start + minOf(eh.size, Long.MAX_VALUE / 2)
      if (eh.id == Ebml.CLUSTER_TIMESTAMP && end <= buf.size) {
        clusterTs = Ebml.uint(b.slice(start, end.toInt()))
      } else if (eh.id == Ebml.SIMPLE_BLOCK || eh.id == Ebml.BLOCK_GROUP) {
        val first = if (eh.id == Ebml.SIMPLE_BLOCK) start else start + (Ebml.header(b, start)?.headerLen ?: 0)
        val trackVint = Ebml.vint(b, first, marker = false)
        if (trackVint != null && trackVint.value == index.track.number && trackVint.next + 2 <= buf.size) {
          val j = trackVint.next
          val relTs = ((b[j] shl 8) or b[j + 1]).toShort().toLong()
          val ticks = maxOf(0L, clusterTs + relTs)
          val tMs = mulDiv(ticks, index.scaleNs, 1_000_000)
          if (tMs + 1 >= entry.timeMs) {
            return extractMkvBlock(index, entry.offset, buf, i, reader)
          }
        }
      }
      if (end >= buf.size) break
      i = end.toInt()
    }
    unsupported()
  }

  private suspend fun extractMkvBlock(
    index: KeyframeIndex,
    base: Long,
    initial: ByteArray,
    at: Int,
    reader: KeyframeByteReader,
  ): ByteArray {
    var buf = initial
    val hdr = Ebml.header(Bytes(buf), at) ?: malformed()
    if (hdr.size == Ebml.UNKNOWN_SIZE) malformed()
    val endLong = at.toLong() + hdr.headerLen + hdr.size
    // swift traps past Int.max; a block past 2 GiB is malformed here.
    if (endLong > Int.MAX_VALUE) malformed()
    val end = endLong.toInt()
    if (end > buf.size) {
      // the guessed first read was short: fetch only the rest of this block.
      val have = buf.size.toLong()
      val more = reader.fetch(base + have, endLong - have)
      buf += more
      if (buf.size < end) malformed()
    }
    val body = Bytes(buf, at + hdr.headerLen, end)
    val block = when (hdr.id) {
      Ebml.SIMPLE_BLOCK -> body
      Ebml.BLOCK_GROUP -> Ebml.find(body, Ebml.BLOCK) ?: malformed()
      else -> malformed()
    }
    val parsedTrack = Ebml.vint(block, 0, marker = false) ?: malformed()
    if (parsedTrack.value != index.track.number || parsedTrack.next + 3 > block.size) malformed()
    val flags = block[parsedTrack.next + 2]
    // laced blocks hold several frames; a keyframe block never needs lacing.
    if ((flags and 0x06) != 0) unsupported()
    val payloadStart = parsedTrack.next + 3
    val strip = index.track.headerStrip
    val frame = ByteArray(strip.size + block.size - payloadStart)
    strip.copyInto(frame)
    block.array.copyInto(frame, strip.size, block.start + payloadStart, block.end)
    return frame
  }

  // MARK: math

  private fun clampInt(value: Long): Int = value.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

  private val TWO_64: BigInteger = BigInteger.ONE.shiftLeft(64)

  private fun unsigned(value: Long): BigInteger =
    BigInteger.valueOf(value).let { if (value < 0) it.add(TWO_64) else it }

  private fun unsignedDouble(value: Long): Double = if (value >= 0) value.toDouble() else unsigned(value).toDouble()

  /** `a * b / d` on unsigned values without overflow, like the swift UInt128 math; clamped to Long.MAX_VALUE. */
  private fun mulDiv(a: Long, b: Long, d: Long): Long {
    if (a >= 0 && b >= 0 && d > 0 && (b == 0L || a <= Long.MAX_VALUE / b)) return a * b / d
    if (d == 0L) return 0
    val result = unsigned(a).multiply(unsigned(b)).divide(unsigned(d))
    return if (result.bitLength() > 63) Long.MAX_VALUE else result.toLong()
  }
}

/** A view into a byte array; [get] returns the unsigned byte at an index relative to [start]. */
private class Bytes(val array: ByteArray, val start: Int = 0, val end: Int = array.size) {
  val size: Int get() = end - start

  operator fun get(i: Int): Int {
    if (i < 0 || i >= size) throw IndexOutOfBoundsException("$i of $size")
    return array[start + i].toInt() and 0xFF
  }

  fun slice(from: Int, to: Int): Bytes {
    if (from < 0 || to < from || to > size) throw IndexOutOfBoundsException("$from..$to of $size")
    return Bytes(array, start + from, start + to)
  }

  fun isEmpty(): Boolean = size == 0

  fun copy(): ByteArray = array.copyOfRange(start, end)
}

private object Ebml {
  /** An all-ones size field. */
  const val UNKNOWN_SIZE: Long = -1

  const val EBML: Int = 0x1A45DFA3
  const val SEGMENT: Int = 0x18538067
  const val SEEK_HEAD: Int = 0x114D9B74
  const val SEEK: Int = 0x4DBB
  const val SEEK_ID: Int = 0x53AB
  const val SEEK_POSITION: Int = 0x53AC
  const val INFO: Int = 0x1549A966
  const val TIMESTAMP_SCALE: Int = 0x2AD7B1
  const val DURATION: Int = 0x4489
  const val TRACKS: Int = 0x1654AE6B
  const val TRACK_ENTRY: Int = 0xAE
  const val TRACK_NUMBER: Int = 0xD7
  const val TRACK_TYPE: Int = 0x83
  const val CODEC_ID: Int = 0x86
  const val CODEC_PRIVATE: Int = 0x63A2
  const val VIDEO: Int = 0xE0
  const val PIXEL_WIDTH: Int = 0xB0
  const val PIXEL_HEIGHT: Int = 0xBA
  const val DISPLAY_WIDTH: Int = 0x54B0
  const val DISPLAY_HEIGHT: Int = 0x54BA
  const val COLOUR: Int = 0x55B0
  const val MATRIX_COEFFICIENTS: Int = 0x55B1
  const val RANGE: Int = 0x55B9
  const val TRANSFER_CHARACTERISTICS: Int = 0x55BA
  const val PRIMARIES: Int = 0x55BB
  const val CONTENT_ENCODINGS: Int = 0x6D80
  const val CONTENT_ENCODING: Int = 0x6240
  const val CONTENT_COMPRESSION: Int = 0x5034
  const val CONTENT_COMP_ALGO: Int = 0x4254
  const val CONTENT_COMP_SETTINGS: Int = 0x4255
  const val BLOCK_ADDITION_MAPPING: Int = 0x41E4
  const val BLOCK_ADD_ID_TYPE: Int = 0x41E7
  const val BLOCK_ADD_ID_EXTRA_DATA: Int = 0x41ED
  const val CUES: Int = 0x1C53BB6B
  const val CUE_POINT: Int = 0xBB
  const val CUE_TIME: Int = 0xB3
  const val CUE_TRACK_POSITIONS: Int = 0xB7
  const val CUE_TRACK: Int = 0xF7
  const val CUE_CLUSTER_POSITION: Int = 0xF1
  const val CUE_RELATIVE_POSITION: Int = 0xF0
  const val CLUSTER: Int = 0x1F43B675
  const val CLUSTER_TIMESTAMP: Int = 0xE7
  const val SIMPLE_BLOCK: Int = 0xA3
  const val BLOCK_GROUP: Int = 0xA0
  const val BLOCK: Int = 0xA1

  class VInt(val value: Long, val next: Int)

  class Header(val id: Int, val headerLen: Int, val size: Long)

  /** An EBML variable-length integer at [i]. With [marker] the length marker stays in (element ids). */
  fun vint(bytes: Bytes, i: Int, marker: Boolean): VInt? {
    if (i < 0 || i >= bytes.size) return null
    val first = bytes[i]
    if (first == 0) return null
    val len = Integer.numberOfLeadingZeros(first) - 23
    if (i + len > bytes.size) return null
    val mask = if (len >= 8) 0 else (0xFF ushr len)
    var value = if (marker) first.toLong() else (first and mask).toLong()
    var allOnes = !marker && (first and mask) == mask
    for (k in 1 until len) {
      val b = bytes[i + k]
      value = (value shl 8) or b.toLong()
      if (!marker && b != 0xFF) allOnes = false
    }
    if (!marker && allOnes) return VInt(UNKNOWN_SIZE, i + len)
    return VInt(value, i + len)
  }

  fun header(bytes: Bytes, i: Int): Header? {
    val id = vint(bytes, i, marker = true) ?: return null
    val size = vint(bytes, id.next, marker = false) ?: return null
    return Header(id.value.toInt(), size.next - i, size.value)
  }

  fun children(slice: Bytes): List<Pair<Int, Bytes>> {
    val result = mutableListOf<Pair<Int, Bytes>>()
    var i = 0
    while (true) {
      val h = header(slice, i) ?: break
      if (h.size == UNKNOWN_SIZE) break
      val start = i + h.headerLen
      val end = start + h.size
      if (end > slice.size) break
      result += h.id to slice.slice(start, end.toInt())
      i = end.toInt()
    }
    return result
  }

  fun find(slice: Bytes, id: Int): Bytes? = children(slice).firstOrNull { it.first == id }?.second

  fun uint(slice: Bytes): Long {
    var v = 0L
    for (k in 0 until slice.size) v = (v shl 8) or slice[k].toLong()
    return v
  }

  fun float(slice: Bytes): Double = when (slice.size) {
    4 -> Float.fromBits(uint(slice).toInt()).toDouble()
    8 -> Double.fromBits(uint(slice))
    else -> 0.0
  }

  fun string(slice: Bytes): String {
    var end = slice.size
    while (end > 0 && slice[end - 1] == 0) end -= 1
    return String(slice.array, slice.start, end, Charsets.UTF_8)
  }

  /** Dolby Vision profile 5, 20 or 10 with compatibility 0: no base layer another decoder can show. */
  fun isDolbyVisionNoBaseLayer(record: Bytes): Boolean {
    if (record.size < 4) return false
    val b2 = record[2]
    val b3 = record[3]
    val profile = (b2 shr 1) and 0x7F
    val compat = (b3 shr 4) and 0x0F
    if (profile == 5 || profile == 20) return true
    if (profile == 10 && compat == 0) return true
    return false
  }
}
