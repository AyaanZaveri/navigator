package app.navigator.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import java.nio.ByteBuffer

/**
 * The viewer's subtitle and audio timing for one engine, in microseconds,
 * positive for later. The main thread writes them and the playback thread
 * reads them each time it renders, so a change lands on the next frame
 * without a seek or a reload.
 */
// media3 1.9 has no offset of its own (1.12 adds one for sideloaded files
// only, and the jellyfin ffmpeg decoder keeps this app on 1.9), so the
// renderers' clock and the audio stream are moved instead.
@OptIn(UnstableApi::class)
internal class PlayerSyncOffsets {
  @Volatile var subtitleDelayUs: Long = 0L

  /** Runs in the audio sink, before the speed change, on decoded sound. */
  val audio: AudioDelayProcessor = AudioDelayProcessor()

  /**
   * The picture and sound renderers, set once the player builds them, so
   * a text renderer that runs behind can tell when the film is over.
   */
  @Volatile var mediaRenderers: List<Renderer> = emptyList()

  /** Read on the playback thread. */
  fun mediaEnded(): Boolean {
    val enabled = mediaRenderers.filter { it.state != Renderer.STATE_DISABLED }
    return enabled.isNotEmpty() && enabled.all { it.isEnded }
  }
}

// parity: player.subtitle-delay
/**
 * A text renderer that runs [PlayerSyncOffsets.subtitleDelayUs] behind the
 * picture. Cues leave media3's text renderer already timed, so the clock it
 * is handed is the one place to move them: told the picture is at
 * `position - delay`, it shows each line that much later. A negative delay
 * asks for lines ahead of the picture, which the text track has already
 * read. Works for embedded, sideloaded and picture (PGS) subtitles alike.
 */
// two limits, both short and both checked on the emulator:
// - after a seek, a positive delay shows nothing until the playhead passes
//   the seek point by the delay: the lines before the seek point were never
//   read.
// - a change that moves this clock back (a larger delay, or Reset from a
//   negative one) keeps the line on screen until the clock reaches its
//   start again; media3 updates text only at a cue change. later lines are
//   on time.
@OptIn(UnstableApi::class)
internal class DelayedTextRenderer(
  renderer: Renderer,
  private val offsets: PlayerSyncOffsets,
) : ForwardingRenderer(renderer) {
  override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
    super.render(shifted(positionUs, offsets.subtitleDelayUs), elapsedRealtimeUs)
  }

  // the player waits for every renderer before it ends. running behind,
  // the text still has lines left when the picture and sound end, and
  // media3 gives the final stream end only to a bare TextRenderer. once
  // the film is over, so are its subtitles.
  override fun isEnded(): Boolean = super.isEnded() || offsets.mediaEnded()

  companion object {
    /** The clock the text renderer sees for a playhead at [positionUs]. */
    fun shifted(positionUs: Long, delayUs: Long): Long = (positionUs - delayUs).coerceAtLeast(0L)
  }
}

// parity: player.audio-delay
/**
 * Moves the sound against the picture. The player's clock is the sound
 * played so far, so silence slipped into the stream holds the sound back
 * while the picture carries on (a positive delay), and dropped samples
 * bring it forward (a negative one). A flush, which is what a seek is to
 * an audio processor, starts the count again, so the offset is applied
 * once from the new position. Dolby or DTS sent to a receiver untouched
 * (passthrough) skips every audio processor, so the delay does nothing
 * there; decoded sound, most of it, is covered.
 */
@OptIn(UnstableApi::class)
internal class AudioDelayProcessor : BaseAudioProcessor() {
  /** The offset wanted, positive for later. Set from any thread. */
  @Volatile var delayUs: Long = 0L

  /** Frames of offset applied since the last flush, positive for silence. */
  private var appliedFrames = 0L

  override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
    // silence must be zero bytes, which 8 bit pcm is not (its zero is 128).
    // the track is passed through untouched; refusing it would fail the sink.
    if (inputAudioFormat.encoding == C.ENCODING_PCM_8BIT) return AudioProcessor.AudioFormat.NOT_SET
    return inputAudioFormat
  }

  override fun queueInput(inputBuffer: ByteBuffer) {
    val format = inputAudioFormat
    val frameBytes = format.bytesPerFrame
    val owed = framesFor(delayUs, format.sampleRate) - appliedFrames
    if (owed > 0) {
      // silence first, a slice per call: ten seconds of 7.1 float is 23 MB.
      // the input waits; the pipeline hands back what is left next call.
      val frames = minOf(owed, format.sampleRate.toLong() / SLICES_PER_SECOND)
      val bytes = (frames * frameBytes).toInt()
      val silence = replaceOutputBuffer(bytes)
      // a reused buffer can hold old sound past this slice, so write each byte.
      repeat(bytes) { silence.put(0) }
      silence.flip()
      appliedFrames += frames
      return
    }
    if (owed < 0) {
      val drop = minOf(-owed, (inputBuffer.remaining() / frameBytes).toLong())
      inputBuffer.position(inputBuffer.position() + (drop * frameBytes).toInt())
      appliedFrames -= drop
    }
    val remaining = inputBuffer.remaining()
    if (remaining == 0) return
    replaceOutputBuffer(remaining).put(inputBuffer).flip()
  }

  override fun onFlush() {
    appliedFrames = 0L
  }

  override fun onReset() {
    appliedFrames = 0L
  }

  companion object {
    /** At most a tenth of a second of silence per call. */
    const val SLICES_PER_SECOND: Int = 10

    fun framesFor(delayUs: Long, sampleRate: Int): Long = delayUs * sampleRate / 1_000_000L
  }
}
