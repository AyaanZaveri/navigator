package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jellyfin.sdk.model.api.SubtitlePlaybackMode
import org.jellyfin.sdk.model.api.UserConfiguration
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

private val audio = PlaybackStream.Kind.audio
private val subtitle = PlaybackStream.Kind.subtitle

class TrackLanguageTests {
  @ParameterizedTest
  @MethodSource("canonicalCases")
  fun `canonical language`(raw: String, expected: String) {
    assertEquals(expected, TrackLanguage.normalize(raw))
  }

  @Test
  fun `invalid and undefined languages do not match`() {
    for (value in listOf(null, "", "und", "und-US", "unknown", "mul", "zxx", "123", "English")) {
      assertNull(TrackLanguage.normalize(value))
      assertFalse(TrackLanguage.matches(value, null))
    }
  }

  @Test
  fun `server codes are iso 639 2`() {
    assertEquals("eng", TrackLanguage.serverCode("en"))
    assertEquals("deu", TrackLanguage.serverCode("ger"))
    assertEquals("fra", TrackLanguage.serverCode("fre"))
    assertEquals("zho", TrackLanguage.serverCode("zh-Hans"))
    assertNull(TrackLanguage.serverCode(null))
  }

  companion object {
    @JvmStatic
    fun canonicalCases(): List<Arguments> = listOf(
      "eng" to "en", "en-US" to "en", " ger " to "de", "deu" to "de", "fre" to "fr", "fra" to "fr",
      "chi" to "zh", "zho" to "zh", "zh-Hant-TW" to "zh", "pob" to "pt", "pt_BR" to "pt",
      "jpn" to "ja", "nor" to "nb", "no" to "nb", "tib" to "bo", "bod" to "bo",
    ).map { (raw, expected) -> Arguments.of(raw, expected) }
  }
}

class TrackMappingTests {
  @Test
  fun `interleaved server indices and reordered engine options`() {
    val server = listOf(
      PlaybackStream(index = 4, kind = audio, codec = "ac3", language = "eng", isDefault = true),
      PlaybackStream(index = 8, kind = audio, codec = "eac3", language = "deu"),
      PlaybackStream(index = 9, kind = audio, codec = "aac", language = "eng"),
      PlaybackStream(index = 0, kind = audio, codec = "aac", language = "fra", isExternal = true),
    )
    val engine = listOf(
      TrackOption(id = 1, language = "ger", codec = "e-ac-3"),
      TrackOption(id = 2, language = "en", codec = "aac"),
      TrackOption(id = 3, language = "en-US", codec = "ac3", isDefault = true),
    )
    val mapped = TrackSelection.map(engine, streams = server)
    assertEquals(listOf(8, 9, 4), mapped.map { it.serverIndex })
    assertEquals(3, mapped.mapNotNull { it.serverIndex }.toSet().size)
  }

  @Test
  fun `same language tracks use title codec flags and order`() {
    val server = listOf(
      PlaybackStream(index = 1, kind = subtitle, codec = "subrip", language = "eng", title = "English SDH"),
      PlaybackStream(index = 3, kind = subtitle, codec = "subrip", language = "eng", isForced = true),
      PlaybackStream(index = 5, kind = subtitle, codec = "pgssub", language = "eng", isDefault = true),
      PlaybackStream(index = 9, kind = subtitle, codec = "subrip", language = "eng"),
    )
    val engine = listOf(
      TrackOption(id = 0, language = "en", codec = "srt", isForced = true),
      TrackOption(id = 1, language = "en", codec = "pgs", isDefault = true),
      TrackOption(id = 2, language = "en", codec = "srt", title = "English SDH"),
      TrackOption(id = 3, language = "en", codec = "srt"),
    )
    assertEquals(listOf(3, 5, 1, 9), TrackSelection.map(engine, streams = server).map { it.serverIndex })
  }

  @Test
  fun `unknown metadata falls back to order within kind`() {
    val streams = listOf(
      PlaybackStream(index = 23, kind = audio, language = "deu"),
      PlaybackStream(index = 9, kind = audio, language = "eng"),
    )
    val options = listOf(TrackOption(id = 0), TrackOption(id = 1))
    val mapped = TrackSelection.map(options, streams = streams)
    assertEquals(listOf(9, 23), mapped.map { it.serverIndex })
    assertEquals(listOf("eng", "deu"), mapped.map { it.language })
  }

  @Test
  fun `contradictory language does not report wrong stream`() {
    val streams = listOf(PlaybackStream(index = 2, kind = audio, language = "spa"))
    assertNull(TrackSelection.map(listOf(TrackOption(id = 2, language = "jpn")), streams = streams).firstOrNull()?.serverIndex)
  }

  @Test
  fun `external tracks use exact sidecar ids even when metadata matches`() {
    val streams = listOf(
      PlaybackStream(index = 0, kind = subtitle, codec = "subrip", language = "eng", isExternal = true),
      PlaybackStream(index = 1, kind = subtitle, codec = "ass", language = "eng", isExternal = true),
      PlaybackStream(index = 3, kind = subtitle, codec = "subrip", language = "eng"),
    )
    val options = listOf(
      TrackOption(id = 0, language = "en", codec = "srt"),
      TrackOption(id = 100_001, language = "en", codec = "webvtt", isExternal = true, serverIndex = 1),
      TrackOption(id = 100_000, language = "en", codec = "webvtt", isExternal = true, serverIndex = 0),
    )
    assertEquals(listOf(3, 1, 0), TrackSelection.map(options, streams = streams).map { it.serverIndex })
  }

  @Test
  fun `unknown sidecar index does not map to an embedded track`() {
    val stream = PlaybackStream(index = 1, kind = subtitle, codec = "subrip", language = "eng")
    val option = TrackOption(id = 10_001, language = "en", codec = "srt", isExternal = true, serverIndex = 1)
    assertNull(TrackSelection.map(listOf(option), streams = listOf(stream))[0].serverIndex)
  }

  @Test
  fun `a selected transcoded rendition has its original server index`() {
    val streams = listOf(
      PlaybackStream(index = 0, kind = audio, codec = "flac", language = "eng"),
      PlaybackStream(index = 8, kind = audio, codec = "truehd", language = "deu"),
    )
    assertEquals(8, TrackSelection.map(listOf(TrackOption(id = 0, codec = "aac")), streams = streams, transcodedIndex = 8)[0].serverIndex)
    assertEquals(
      0,
      TrackSelection.map(listOf(TrackOption(id = 0, language = "en", codec = "aac")), streams = streams, transcodedIndex = 8)[0].serverIndex,
    )
    assertNull(TrackSelection.map(listOf(TrackOption(id = 0, codec = "aac")), streams = streams)[0].serverIndex)
  }
}

class TrackPickTests {
  private val english = TrackOption(id = 1, language = "eng", isDefault = true, serverIndex = 9)
  private val german = TrackOption(id = 2, language = "ger", serverIndex = 21)
  private val japanese = TrackOption(id = 3, language = "jpn", serverIndex = 10)
  private val full = TrackOption(id = 4, language = "en", serverIndex = 41)
  private val forced = TrackOption(id = 5, language = "eng", isForced = true, serverIndex = 45)
  private val foreignForced = TrackOption(id = 6, language = "fra", isForced = true, serverIndex = 46)
  private val unspecifiedForced = TrackOption(id = 7, language = "und", isForced = true)
  private val defaultSubtitle = TrackOption(id = 8, language = "de", isDefault = true)
  private val external = TrackOption(id = 9, language = "en", isExternal = true)

  private fun server(audioIndex: Int?, subtitleIndex: Int?) = ServerTrackDefaults(audioIndex = audioIndex, subtitleIndex = subtitleIndex)

  @Test
  fun `audio file default preferred language and missing language`() {
    val tracks = listOf(japanese, english, german)
    assertEquals(english, TrackSelection.audio(tracks, preferences = TrackPreferences(), server = null, remembered = null))
    val preference = TrackPreferences(audioLanguage = "de", playDefaultAudio = false)
    assertEquals(german, TrackSelection.audio(tracks, preferences = preference, server = null, remembered = null))
    assertEquals(english, TrackSelection.audio(listOf(japanese, english), preferences = preference, server = null, remembered = null))
  }

  @Test
  fun `server default uses stream index not engine id`() {
    val tracks = listOf(japanese, english, german)
    val server = ServerTrackDefaults(audioIndex = 10, subtitleIndex = null)
    assertEquals(japanese, TrackSelection.audio(tracks, preferences = TrackPreferences(), server = server, remembered = null))
  }

  @Test
  fun `account language overrules a server default in another language`() {
    // an add-on release: six russian dubs flagged default, english last
    val russian = TrackOption(id = 11, language = "rus", isDefault = true, serverIndex = 1)
    val englishLast = TrackOption(id = 17, language = "eng", serverIndex = 7)
    val server = ServerTrackDefaults(audioIndex = 1, subtitleIndex = null)
    val englishPreference = TrackPreferences(audioLanguage = "eng", playDefaultAudio = false)
    assertEquals(englishLast, TrackSelection.audio(listOf(russian, englishLast), preferences = englishPreference, server = server, remembered = null))
    // "play the default track" keeps the server's pick
    assertEquals(
      russian,
      TrackSelection.audio(listOf(russian, englishLast), preferences = TrackPreferences(audioLanguage = "eng"), server = server, remembered = null),
    )
    // a file without the language keeps the server's pick
    assertEquals(russian, TrackSelection.audio(listOf(russian), preferences = englishPreference, server = server, remembered = null))
  }

  @Test
  fun `always shows subtitles when the server picks none`() {
    val pref = TrackPreferences(subtitleLanguage = "eng", subtitleMode = SubtitleMode.always)
    val russianSubtitle = TrackOption(id = 12, language = "rus", isDefault = true, serverIndex = 30)
    assertEquals(
      full,
      TrackSelection.subtitle(listOf(russianSubtitle, full), audio = english, preferences = pref, server = server(9, null), remembered = null),
    )
    assertEquals(
      full,
      TrackSelection.subtitle(listOf(russianSubtitle, full), audio = english, preferences = pref, server = server(9, 30), remembered = null),
    )
    // default mode still follows the server's none
    assertNull(
      TrackSelection.subtitle(
        listOf(russianSubtitle, full), audio = english, preferences = TrackPreferences(), server = server(9, null), remembered = null,
      ),
    )
  }

  @Test
  fun `series choice overrides stale preloaded server default`() {
    val server = ServerTrackDefaults(audioIndex = 9, subtitleIndex = 41)
    val choice = RememberedTrackChoice.Language("deu", forced = false)
    assertEquals(german, TrackSelection.audio(listOf(english, german), preferences = TrackPreferences(), server = server, remembered = choice))
    assertEquals(english, TrackSelection.audio(listOf(english, japanese), preferences = TrackPreferences(), server = server, remembered = choice))
    assertEquals(
      english,
      TrackSelection.audio(listOf(english, german), preferences = TrackPreferences(rememberAudio = false), server = server, remembered = choice),
    )
  }

  @Test
  fun `default mode uses flagged subtitles and none always turns off`() {
    val tracks = listOf(full, forced, defaultSubtitle)
    assertEquals(defaultSubtitle, TrackSelection.subtitle(tracks, audio = japanese, preferences = TrackPreferences(), server = null, remembered = null))
    assertNull(TrackSelection.subtitle(listOf(full), audio = japanese, preferences = TrackPreferences(), server = null, remembered = null))
    assertEquals(external, TrackSelection.subtitle(listOf(external), audio = japanese, preferences = TrackPreferences(), server = null, remembered = null))
    val prefs = TrackPreferences(subtitleMode = SubtitleMode.none)
    assertNull(
      TrackSelection.subtitle(
        tracks, audio = japanese, preferences = prefs, server = null, remembered = RememberedTrackChoice.Language("en", forced = false),
      ),
    )
  }

  @Test
  fun `smart shows preferred language only when audio differs`() {
    val pref = TrackPreferences(subtitleLanguage = "eng", subtitleMode = SubtitleMode.smart)
    val tracks = listOf(foreignForced, forced, full)
    assertEquals(full, TrackSelection.subtitle(tracks, audio = japanese, preferences = pref, server = null, remembered = null))
    assertNull(TrackSelection.subtitle(tracks, audio = english, preferences = pref, server = null, remembered = null))
    assertNull(TrackSelection.subtitle(listOf(foreignForced), audio = japanese, preferences = pref, server = null, remembered = null))
    assertNull(TrackSelection.subtitle(tracks, audio = english, preferences = pref, server = server(9, 45), remembered = null))
    // a series override changed the audio after playback info was generated.
    assertEquals(full, TrackSelection.subtitle(tracks, audio = japanese, preferences = pref, server = server(9, -1), remembered = null))
  }

  @Test
  fun `forced only never chooses full subtitles`() {
    val pref = TrackPreferences(subtitleLanguage = "eng", subtitleMode = SubtitleMode.onlyForced)
    assertEquals(forced, TrackSelection.subtitle(listOf(full, forced), audio = japanese, preferences = pref, server = null, remembered = null))
    assertNull(TrackSelection.subtitle(listOf(full, foreignForced), audio = japanese, preferences = pref, server = null, remembered = null))
    assertEquals(
      unspecifiedForced,
      TrackSelection.subtitle(listOf(full, foreignForced, unspecifiedForced), audio = japanese, preferences = pref, server = null, remembered = null),
    )
    assertEquals(forced, TrackSelection.subtitle(listOf(full, forced), audio = english, preferences = pref, server = server(9, 41), remembered = null))
  }

  @Test
  fun `always prefers full subtitles but can fall back to forced`() {
    val pref = TrackPreferences(subtitleLanguage = "en", subtitleMode = SubtitleMode.always)
    assertEquals(full, TrackSelection.subtitle(listOf(forced, full), audio = english, preferences = pref, server = null, remembered = null))
    assertEquals(forced, TrackSelection.subtitle(listOf(forced, foreignForced), audio = english, preferences = pref, server = null, remembered = null))
    assertNull(TrackSelection.subtitle(listOf(foreignForced), audio = english, preferences = pref, server = null, remembered = null))
  }

  @Test
  fun `server subtitle index and explicit off are respected`() {
    val pref = TrackPreferences(subtitleLanguage = "en", subtitleMode = SubtitleMode.always)
    val tracks = listOf(forced, full)
    assertEquals(forced, TrackSelection.subtitle(tracks, audio = english, preferences = pref, server = server(9, 45), remembered = null))
    assertNull(TrackSelection.subtitle(tracks, audio = english, preferences = pref, server = server(9, -1), remembered = null))
    // no index is not an off: jellyfin always names one under "always"
    // when the language exists; other servers leave it out
    assertEquals(full, TrackSelection.subtitle(tracks, audio = english, preferences = pref, server = server(9, null), remembered = null))
    assertEquals(full, TrackSelection.subtitle(tracks, audio = english, preferences = pref, server = server(9, 100), remembered = null))
    val unmappedAudio = TrackOption(id = 12, language = "jpn")
    assertEquals(full, TrackSelection.subtitle(tracks, audio = unmappedAudio, preferences = pref, server = server(null, null), remembered = null))
  }

  @Test
  fun `remembered subtitle language and off survive different indices`() {
    val tracks = listOf(full, forced, foreignForced)
    val pref = TrackPreferences(subtitleLanguage = "en", subtitleMode = SubtitleMode.always)
    assertNull(TrackSelection.subtitle(tracks, audio = japanese, preferences = pref, server = null, remembered = RememberedTrackChoice.Off))
    assertEquals(
      foreignForced,
      TrackSelection.subtitle(tracks, audio = japanese, preferences = pref, server = null, remembered = RememberedTrackChoice.Language("fre", forced = true)),
    )
    val noRemember = pref.copy(rememberSubtitles = false)
    assertEquals(full, TrackSelection.subtitle(tracks, audio = japanese, preferences = noRemember, server = null, remembered = RememberedTrackChoice.Off))
  }
}

class TrackPreferenceStoreTests {
  @Test
  fun `last known preferences and choices are scoped and persisted`() {
    // a fresh in-memory store stands in for a uuid-named UserDefaults suite.
    val defaults = InMemorySettingsStore()
    val account = StoredSession(
      server = "https://server.example", serverName = null, userID = "one",
      userName = "One", accessToken = "token-1", deviceID = "device",
    )
    val store = TrackPreferenceStore(session = account, defaults = defaults)
    assertEquals(false, store.hasSavedPreferences)
    val prefs = TrackPreferences(audioLanguage = "jpn", playDefaultAudio = false, subtitleLanguage = "eng", subtitleMode = SubtitleMode.smart)
    store.cache(prefs)
    store.remember(RememberedTrackChoice.Language("de", forced = false), kind = audio, seriesID = "show")
    store.remember(RememberedTrackChoice.Off, kind = subtitle, seriesID = "show")
    val renewed = account.copy(accessToken = "token-2")
    val reopened = TrackPreferenceStore(session = renewed, defaults = defaults)
    assertEquals(true, reopened.hasSavedPreferences)
    assertEquals(prefs, reopened.preferences)
    assertEquals(
      RememberedTracks(audio = RememberedTrackChoice.Language("de", forced = false), subtitle = RememberedTrackChoice.Off),
      reopened.remembered(seriesID = "show"),
    )
    assertEquals(RememberedTracks(), reopened.remembered(seriesID = "other"))
    var separate = account.copy(userID = "two")
    assertEquals(TrackPreferences(), TrackPreferenceStore(session = separate, defaults = defaults).preferences)
    assertEquals(RememberedTracks(), TrackPreferenceStore(session = separate, defaults = defaults).remembered(seriesID = "show"))
    separate = account.copy(server = "https://other.example")
    assertEquals(RememberedTracks(), TrackPreferenceStore(session = separate, defaults = defaults).remembered(seriesID = "show"))
    val disabled = prefs.copy(rememberAudio = false, rememberSubtitles = false)
    store.cache(disabled)
    store.remember(RememberedTrackChoice.Off, kind = subtitle, seriesID = "show")
    assertEquals(RememberedTracks(), reopened.remembered(seriesID = "show"))
  }
}

class TrackConfigurationTests {
  @Test
  fun `maps server preferences and independent remember flags`() {
    // the kotlin sdk requires the other UserConfiguration fields that swift leaves nil;
    // they take neutral values and trackPreferences does not read them.
    val parsed = JellyfinService.trackPreferences(
      UserConfiguration(
        audioLanguagePreference = "fre", playDefaultAudioTrack = false, rememberAudioSelections = true,
        rememberSubtitleSelections = false, subtitleLanguagePreference = "eng", subtitleMode = SubtitlePlaybackMode.SMART,
        displayMissingEpisodes = false, groupedFolders = emptyList(), displayCollectionsView = false, enableLocalPassword = false,
        orderedViews = emptyList(), latestItemsExcludes = emptyList(), myMediaExcludes = emptyList(), hidePlayedInLatest = false,
        enableNextEpisodeAutoPlay = false,
      ),
    )
    assertEquals(
      TrackPreferences(
        audioLanguage = "fre", playDefaultAudio = false, subtitleLanguage = "eng", subtitleMode = SubtitleMode.smart,
        rememberAudio = true, rememberSubtitles = false,
      ),
      parsed,
    )
    assertTrue(TrackPreferenceChange.AudioLanguage(null).applying(parsed).playDefaultAudio)
    assertEquals(false, TrackPreferenceChange.AudioLanguage("jpn").applying(parsed).playDefaultAudio)
    assertTrue(TrackPreferenceChange.Remember(true).applying(parsed).rememberSubtitles)
  }

  @Test
  fun `selecting tracks triggers progress without waiting for cadence`() {
    val schedule = PlaybackReportSchedule()
    assertEquals(
      listOf(PlaybackReportSchedule.Event.start, PlaybackReportSchedule.Event.progress),
      schedule.update(position = 1.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 0.0),
    )
    assertEquals(
      listOf(PlaybackReportSchedule.Event.progress),
      schedule.update(position = 1.5, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 0.5, forceProgress = true),
    )
    assertEquals(
      emptyList(),
      schedule.update(position = 2.0, duration = 100.0, ended = false, paused = false, firstFrame = true, now = 1.0),
    )
  }
}
