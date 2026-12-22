package app.navigator.ui.player

import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.SkipInterval
import app.navigator.core.SkipSegment
import app.navigator.core.player.PlayerInsets
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.core.player.PlayerTrackDisplay
import app.navigator.core.player.PlayerVideoFit
import app.navigator.player.PlayerChapterItem
import app.navigator.player.PlayerCountdown
import app.navigator.player.PlayerDrawer
import app.navigator.player.PlayerTitle
import app.navigator.player.PlayerTrack
import app.navigator.player.PlayerTrackRow
import app.navigator.player.PlayerUiState
import app.navigator.player.SeekFeedback
import app.navigator.player.SkipPrompt
import app.navigator.player.UpNextPhase
import app.navigator.ui.player.components.PlayerDrawerPanel
import app.navigator.ui.player.components.PlayerFraming
import app.navigator.ui.player.components.PlayerSeekFeedbackState
import app.navigator.ui.player.components.PlayerSyncKind
import app.navigator.ui.player.components.PlayerSyncUnavailable
import app.navigator.ui.player.components.PlayerUpNextMode
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PlayerChromeBindingTest {
  private val title = PlayerTitle(title = "Severance", episodeTitle = "Half Loop", episodeCode = "S1 E2")
  private val base = PlayerUiState(title = title, firstFrame = true, isPlaying = true, canSeek = true, duration = 3300.0)
  private val next = MediaItem(id = "e3", kind = MediaKind.episode, name = "In Perpetuity", seasonNumber = 1, episodeNumber = 3)

  private fun row(id: Int, label: String, flag: String? = null) = PlayerTrackRow(
    track = PlayerTrack(id = id, name = null, language = null, codec = null),
    display = PlayerTrackDisplay(label = label, detail = "AAC", language = "en", flag = flag),
  )

  @Test
  fun `metadata names the show and puts the code and episode above it`() {
    val metadata = title.toMetadata()
    assertEquals("Severance", metadata.title)
    assertEquals("S1 E2 · Half Loop", metadata.metadataLine)
    assertEquals("2019", PlayerTitle(title = "Arrival", releaseYear = 2019).toMetadata().metadataLine)
  }

  @Test
  fun `chrome is live only after the first frame and without a failure`() {
    val metadata = title.toMetadata()
    assertTrue(base.chromeState(metadata).live)
    assertFalse(base.copy(firstFrame = false).chromeState(metadata).live)
    assertFalse(base.copy(failed = true).chromeState(metadata).live)
  }

  @Test
  fun `chrome maps speed, framing, drawers, subtitles and the next episode`() {
    val metadata = title.toMetadata()
    val idle = base.copy(canChangeStreamingQuality = false).chromeState(metadata)
    assertNull(idle.speed)
    assertNull(idle.nextEpisodeName)
    assertFalse(idle.hasChapters)
    assertFalse(idle.hasTracks)
    assertFalse(idle.subtitlesOn)
    assertEquals(PlayerFraming.fit, idle.framing)

    val full = base.copy(
      canChangeSpeed = true, rate = 1.5, supportedSpeeds = listOf(1.0, 1.5, 2.0),
      videoFit = PlayerVideoFit.fill, drawer = PlayerDrawer.chapters, nextEpisode = next,
      chapters = listOf(PlayerChapterItem(0, "Cold open", 0.0)), selectedSubtitleTrackID = 4,
      speedBoost = true, isBuffering = true,
    ).chromeState(metadata, upNextCoversTransport = true)
    assertEquals(1.5, full.speed?.rate)
    assertEquals(listOf(1.0, 1.5, 2.0), full.speed?.speeds)
    assertEquals(PlayerFraming.fill, full.framing)
    assertEquals(PlayerDrawerPanel.chapters, full.openDrawer)
    assertEquals("In Perpetuity", full.nextEpisodeName)
    assertTrue(full.hasChapters)
    assertTrue(full.subtitlesOn)
    assertTrue(full.speedBoost)
    assertTrue(full.buffering)
    assertTrue(full.upNextCoversTransport)
  }

  @Test
  fun `the tracks button shows for the quality picker even without tracks`() {
    val metadata = title.toMetadata()
    assertTrue(base.copy(hasTracks = false, canChangeStreamingQuality = true).chromeState(metadata).hasTracks)
    assertTrue(base.copy(hasTracks = true, canChangeStreamingQuality = false).chromeState(metadata).hasTracks)
  }

  @Test
  fun `drawer panels round trip`() {
    for (drawer in PlayerDrawer.entries) assertEquals(drawer, drawer.toPanel().toDrawer())
  }

  @Test
  fun `timeline carries the clock, marks, previews flag and the time toggle`() {
    val state = base.copy(
      position = 120.0, buffered = 300.0, showTotalDuration = true,
      chapters = listOf(PlayerChapterItem(0, null, 0.0), PlayerChapterItem(1, " Lumon ", 610.0, "https://x/1.jpg")),
      timelineSegments = listOf(SkipSegment(SkipSegment.Kind.intro, 40.0, 130.0, SkipSegment.Source.jellyfin)),
    )
    val chapters = state.timelineChapters()
    assertEquals(listOf("", "Lumon"), chapters.map { it.title })
    assertEquals("https://x/1.jpg", chapters[1].imageURL)
    val timeline = state.timelineState(chapters)
    assertEquals(120.0, timeline.currentTime)
    assertEquals(3300.0, timeline.duration)
    assertEquals(300.0, timeline.buffered)
    assertEquals(1, timeline.segments.size)
    assertTrue(timeline.showTotalDuration)
    assertFalse(timeline.previewsEnabled)
    assertTrue(state.copy(previewsEnabled = true).timelineState(chapters).previewsEnabled)
    assertEquals(0, state.activeChapterIndex(chapters))
    assertEquals(1, state.copy(position = 700.0).activeChapterIndex(chapters))
  }

  @Test
  fun `tracks mark the selection and subtitles off`() {
    val state = base.copy(
      audioTracks = listOf(row(1, "English", "GB"), row(2, "Japanese", "JP")),
      subtitleTracks = listOf(row(4, "English", "GB")),
      selectedAudioTrackID = 2,
    )
    val tracks = state.tracksState()
    assertEquals(listOf(false, true), tracks.audio.map { it.selected })
    assertEquals("JP", tracks.audio[1].flag)
    assertEquals("AAC", tracks.audio[1].detail)
    assertTrue(tracks.subtitlesOff)
    assertFalse(tracks.subtitles.single().selected)
    assertFalse(state.copy(selectedSubtitleTrackID = 4).tracksState().subtitlesOff)
  }

  @Test
  fun `audio rows carry the format logo and the detail beside it`() {
    val atmos = PlayerTrackRow(
      track = PlayerTrack(id = 1, name = null, language = null, codec = null),
      display = PlayerTrackDisplay(label = "English", detail = "Dolby Atmos · 7.1", language = "en", flag = "GB", format = "atmos", formatDetail = "7.1"),
    )
    val option = base.copy(audioTracks = listOf(atmos)).tracksState().audio.single()
    assertEquals("atmos", option.format)
    assertEquals("7.1", option.formatDetail)
    // the spoken detail keeps the full words.
    assertEquals("Dolby Atmos · 7.1", option.detail)
  }

  @Test
  fun `timing is hidden when the engine cannot move either clock`() {
    assertNull(base.timingState())
    assertNull(base.tracksState().timing)
  }

  @Test
  fun `timing shows only the rows the engine supports`() {
    val audioOnly = base.copy(supportsAudioDelay = true, audioDelay = 0.3).timingState()
    assertNotNull(audioOnly)
    assertNull(audioOnly.subtitles)
    assertEquals(0.3, audioOnly.audio?.seconds)

    val subtitlesOff = base.copy(supportsSubtitleDelay = true).timingState()
    assertEquals(PlayerSyncUnavailable.subtitlesOff, subtitlesOff?.subtitles?.unavailable)
    assertEquals(false, subtitlesOff?.subtitles?.canLater)

    val atLimit = base.copy(supportsSubtitleDelay = true, selectedSubtitleTrackID = 1, subtitleDelay = 30.0).timingState()
    assertEquals(false, atLimit?.subtitles?.canLater)
    assertEquals(true, atLimit?.subtitles?.canEarlier)
  }

  @Test
  fun `a timing step moves the matching offset`() {
    val state = base.copy(subtitleDelay = 0.2, audioDelay = -1.0)
    assertEquals(0.3, state.steppedDelay(PlayerSyncKind.subtitles, 1, large = false), 1e-9)
    assertEquals(-2.0, state.steppedDelay(PlayerSyncKind.audio, -1, large = true), 1e-9)
  }

  @Test
  fun `skip prompt keeps its kind and undo`() {
    assertNull(base.skipPromptState())
    val segment = SkipSegment(SkipSegment.Kind.credits, 3000.0, 3300.0, SkipSegment.Source.jellyfin)
    val prompt = base.copy(skipPrompt = SkipPrompt(segment, undo = true)).skipPromptState()
    assertEquals(SkipSegment.Kind.credits, prompt?.kind)
    assertEquals(true, prompt?.undo)
  }

  @Test
  fun `up next picks its mode and rebases the countdown`() {
    val received = Instant.ofEpochSecond(1_000)
    assertNull(base.upNextState(emptyList(), received))

    val offered = base.copy(
      nextEpisode = next, upNext = UpNextPhase.offered, autoplay = true, upNextInCredits = true,
      countdown = PlayerCountdown(total = 10.0, remaining = 10.0, anchor = 5.0, running = true), countdownRemaining = 7.5,
    ).upNextState(listOf("https://still"), received)
    assertNotNull(offered)
    assertEquals(PlayerUpNextMode.upNext, offered.mode)
    assertEquals("S1 E3 · In Perpetuity", offered.line)
    assertEquals("In Perpetuity", offered.episodeName)
    assertEquals(listOf("https://still"), offered.stillSources)
    assertTrue(offered.inCredits)
    assertEquals(7.5, offered.countdown?.remaining(received))
    assertEquals(6.5, offered.countdown?.remaining(received.plusSeconds(1)))

    val manual = base.copy(nextEpisode = next, upNext = UpNextPhase.offered, autoplay = false).upNextState(emptyList(), received)
    assertEquals(PlayerUpNextMode.playNext, manual?.mode)
    assertNull(manual?.countdown)

    val asking = base.copy(
      nextEpisode = next, upNext = UpNextPhase.stillWatching,
      countdown = PlayerCountdown(total = 10.0, remaining = 10.0, anchor = 0.0, running = true),
    ).upNextState(emptyList(), received)
    assertEquals(PlayerUpNextMode.stillWatching, asking?.mode)
    // still watching never counts down.
    assertNull(asking?.countdown)
  }

  @Test
  fun `the transport and the timeline get both skip intervals`() {
    val state = base.copy(skipBackward = SkipInterval.five, skipForward = SkipInterval.thirty)
    val chrome = state.chromeState(title.toMetadata())
    assertEquals(SkipInterval.five, chrome.skipBackward)
    assertEquals(SkipInterval.thirty, chrome.skipForward)
    val timeline = state.timelineState(emptyList())
    assertEquals(SkipInterval.five, timeline.skipBackward)
    assertEquals(SkipInterval.thirty, timeline.skipForward)
  }

  @Test
  fun `seek feedback keeps direction and total`() {
    assertEquals(
      PlayerSeekFeedbackState(forward = false, amount = 30, step = 15),
      SeekFeedback(forward = false, amount = 30, step = 15).toState(),
    )
  }

  @Test
  fun `up next card clears the utility row and steps the transport back on a phone`() {
    val phone = PlayerLayoutMetrics(width = 852.0, height = 393.0, insets = PlayerInsets(bottom = 21.0))
    val center = PlayerContinuationPlacement.upNextCenter(phone, cardHeight = 100.0)
    assertTrue(center >= phone.skipAnchor.centerFromBottom)
    assertFalse(PlayerContinuationPlacement.coversTransport(phone, 852.0, 393.0, cardWidth = 0.0, cardHeight = 0.0))
    // a wide card reaching the middle of a short window covers the forward button.
    assertTrue(PlayerContinuationPlacement.coversTransport(phone, 852.0, 393.0, cardWidth = 352.0, cardHeight = 120.0))
    val tablet = PlayerLayoutMetrics(width = 1366.0, height = 1024.0, insets = PlayerInsets())
    assertFalse(PlayerContinuationPlacement.coversTransport(tablet, 1366.0, 1024.0, cardWidth = 400.0, cardHeight = 130.0))
  }

  @Test
  fun `subtitles sit on the baseline and lift while the chrome shows`() {
    val phone = PlayerLayoutMetrics(width = 852.0, height = 393.0, insets = PlayerInsets())
    val base = subtitleBottomFraction(phone, 393.0, raised = false)
    val raised = subtitleBottomFraction(phone, 393.0, raised = true)
    assertTrue(raised > base)
    assertEquals(0.08f, subtitleBottomFraction(phone, 0.0, raised = true))
  }

  @Test
  fun `the second subtitles section lists the choices with off first`() {
    val state = base.copy(
      secondarySubtitleTracks = listOf(row(3, "Spanish"), row(4, "French")),
      selectedSecondarySubtitleID = 4,
    )
    val tracks = state.tracksState()
    assertEquals(listOf("Spanish", "French"), tracks.secondarySubtitles.map { it.label })
    assertEquals(listOf(false, true), tracks.secondarySubtitles.map { it.selected })
    assertFalse(tracks.secondaryOff)
    assertTrue(base.tracksState().secondaryOff)
    assertTrue(base.tracksState().secondarySubtitles.isEmpty())
  }

  @Test
  fun `timing stays usable while only the second subtitle shows`() {
    val on = base.copy(supportsSubtitleDelay = true, selectedSecondarySubtitleID = 3).timingState()
    assertNull(on?.subtitles?.unavailable)
    val off = base.copy(supportsSubtitleDelay = true).timingState()
    assertEquals(PlayerSyncUnavailable.subtitlesOff, off?.subtitles?.unavailable)
  }
}
