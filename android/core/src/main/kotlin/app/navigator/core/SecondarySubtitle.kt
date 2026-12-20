package app.navigator.core

import app.navigator.core.player.PlayerTextCue
import app.navigator.core.player.WebVTT

/**
 * The second subtitle track: which tracks can be one and which line shows
 * now. The engine draws one text track, so this one is fetched as WebVTT
 * and drawn by the host, which keeps it independent of the engine.
 */
public object SecondarySubtitle {
  /**
   * The text subtitle streams the viewer can pick as the second track, in
   * the server's order. Picture tracks (PGS, DVD, DVB) are left out, as is
   * the track that is the main subtitle, and a stream the session has no
   * WebVTT url for (an offline download keeps only the files it saved).
   */
  public fun choices(session: PlaybackSession, mainStreamIndex: Int?): List<PlaybackStream> =
    session.subtitleStreams.filter { it.isTextSubtitle && it.index != mainStreamIndex && url(session, it.index) != null }

  /** Where one text stream's WebVTT comes from: the server url, or the saved file of a download. */
  public fun url(session: PlaybackSession, streamIndex: Int): String? =
    session.textSubtitleURLs[streamIndex] ?: session.externalSubtitles.firstOrNull { it.streamIndex == streamIndex }?.url

  /**
   * The text showing at [position] on the playback clock. The subtitle
   * delay is positive for later, so the cue clock runs that far behind.
   */
  public fun activeText(cues: List<PlayerTextCue>, position: Double, delay: Double): String =
    WebVTT.activeText(cues, position - delay)
}
