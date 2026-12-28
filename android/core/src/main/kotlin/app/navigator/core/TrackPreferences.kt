package app.navigator.core

import java.util.Base64
import java.util.Locale
import java.util.MissingResourceException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public enum class SubtitleMode(public val rawValue: String) {
  @SerialName("Default")
  default("Default"),

  @SerialName("Always")
  always("Always"),

  @SerialName("OnlyForced")
  onlyForced("OnlyForced"),

  @SerialName("None")
  none("None"),

  @SerialName("Smart")
  smart("Smart"),
  ;

  public val title: String
    get() = if (this == onlyForced) "Only forced" else rawValue

  public companion object {
    public fun fromRawValue(raw: String): SubtitleMode? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** The same preferences Jellyfin keeps on the user configuration. */
@Serializable
public data class TrackPreferences(
  val audioLanguage: String? = null,
  val playDefaultAudio: Boolean = true,
  val subtitleLanguage: String? = null,
  val subtitleMode: SubtitleMode = SubtitleMode.default,
  val rememberAudio: Boolean = true,
  val rememberSubtitles: Boolean = true,
)

public object TrackLanguage {
  // foundation's Locale.canonicalLanguageIdentifier maps ISO 639-2 codes and
  // deprecated codes to their ISO 639-1 form. java.util.Locale does not, so
  // these tables rebuild that mapping.

  /** ISO 639-2/B codes that differ from the 639-2/T code Java knows. */
  private val bibliographic = mapOf(
    "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "chi" to "zh",
    "cze" to "cs", "dut" to "nl", "fre" to "fr", "geo" to "ka", "ger" to "de",
    "gre" to "el", "ice" to "is", "mac" to "mk", "mao" to "mi", "may" to "ms",
    "per" to "fa", "rum" to "ro", "slo" to "sk", "tib" to "bo", "wel" to "cy",
  )

  /** Deprecated or macrolanguage codes CLDR replaces. */
  private val legacy = mapOf(
    "iw" to "he", "in" to "id", "ji" to "yi", "jw" to "jv", "mo" to "ro",
    "no" to "nb", "sh" to "sr",
  )

  /** ISO 639-2/T to ISO 639-1, from the codes Java knows. */
  private val terminology: Map<String, String> by lazy {
    buildMap {
      for (code in Locale.getISOLanguages()) {
        val alpha3 = try {
          Locale(code).isO3Language
        } catch (e: MissingResourceException) {
          continue
        }
        if (alpha3.isNotEmpty() && alpha3 != code) putIfAbsent(alpha3, code)
      }
    }
  }

  private fun canonicalLanguage(code: String): String {
    val two = bibliographic[code] ?: terminology[code] ?: code
    return legacy[two] ?: two
  }

  /** matching ignores region and script; containers frequently omit them. */
  public fun normalize(language: String?): String? {
    val raw = language?.trim()?.lowercase() ?: return null
    val base = raw.split('-', '_').firstOrNull { it.isNotEmpty() } ?: return null
    if (base.length !in 2..3 || !base.all { it.isLetter() } || base in setOf("und", "mul", "zxx")) return null
    val aliases = mapOf("pob" to "pt", "pb" to "pt", "scc" to "sr", "scr" to "hr")
    val canonical = canonicalLanguage(aliases[base] ?: base)
    return canonical.split('-').firstOrNull()?.lowercase()
  }

  public fun matches(a: String?, b: String?): Boolean {
    val first = normalize(a) ?: return false
    val second = normalize(b) ?: return false
    return first == second
  }

  /** Jellyfin accepts ISO 639-2 language codes in its user configuration. */
  public fun serverCode(language: String?): String? {
    val normalized = normalize(language) ?: return null
    val alpha3 = try {
      Locale(normalized).isO3Language
    } catch (e: MissingResourceException) {
      null
    }
    return alpha3?.takeIf { it.isNotEmpty() } ?: normalized
  }

  public val commonLanguages: List<String> = listOf(
    "ar", "bn", "zh", "cs", "da", "nl", "en", "fi", "fr", "de", "el", "he",
    "hi", "hu", "id", "it", "ja", "ko", "ms", "nb", "fa", "pl", "pt", "ro",
    "ru", "es", "sv", "ta", "te", "th", "tr", "uk", "vi",
  )

  public fun nativeName(code: String): String {
    val locale = Locale.forLanguageTag(code)
    val name = locale.getDisplayLanguage(locale)
    if (name.isEmpty() || name.equals(code, ignoreCase = true)) return code
    // String.capitalized(with:) upper-cases the first letter of each word.
    return name.split(' ').joinToString(" ") { word ->
      word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }
  }
}

/** One choice in the player, independent of either engine's id numbering. */
public data class TrackOption(
  val id: Int,
  val language: String? = null,
  val codec: String? = null,
  val title: String? = null,
  val isDefault: Boolean = false,
  val isForced: Boolean = false,
  val isExternal: Boolean = false,
  /** Only set when the adapter knows the index (e.g. a supplied sidecar). */
  val serverIndex: Int? = null,
)

public data class ServerTrackDefaults(
  val audioIndex: Int?,
  /** null or -1 means the server selected no subtitles. */
  val subtitleIndex: Int?,
)

/** A series choice follows language, not an episode's stream index. */
@Serializable
public sealed interface RememberedTrackChoice {
  @Serializable
  @SerialName("off")
  public data object Off : RememberedTrackChoice

  @Serializable
  @SerialName("language")
  public data class Language(val language: String, val forced: Boolean) : RememberedTrackChoice

  public companion object {
    /** Swift's failable `init?(track:)`: null when the track has no usable language. */
    public operator fun invoke(track: TrackOption): RememberedTrackChoice? {
      val language = TrackLanguage.normalize(track.language) ?: return null
      return Language(language, forced = track.isForced)
    }
  }
}

@Serializable
public data class RememberedTracks(
  val audio: RememberedTrackChoice? = null,
  val subtitle: RememberedTrackChoice? = null,
)

public object TrackSelection {
  private data class Pair(val position: Int, val stream: PlaybackStream, val score: Int)

  /**
   * Map within one kind, never across embedded and external tracks. Aether's
   * file ids can differ from Jellyfin's indices (e.g. sidecar audio first),
   * and AVPlayer's ids are ordinal. Metadata wins over position.
   */
  public fun map(
    options: List<TrackOption>,
    streams: List<PlaybackStream>,
    transcodedIndex: Int? = null,
  ): List<TrackOption> {
    val result = options.map { it.copy(serverIndex = null) }.toMutableList()
    val used = mutableSetOf<Int>()
    val embedded = streams.filter { !it.isExternal }.sortedBy { it.index }
    val localPositions = options.indices.filter { !options[it].isExternal }

    fun assign(position: Int, stream: PlaybackStream) {
      used += stream.index
      var option = result[position].copy(serverIndex = stream.index)
      if (TrackLanguage.normalize(option.language) == null) {
        option = option.copy(language = stream.language)
      }
      option = option.copy(
        isDefault = stream.isDefault || option.isDefault,
        isForced = stream.isForced || option.isForced,
      )
      result[position] = option
    }

    // sidecars are registered by the adapters with their exact server ids.
    for (position in options.indices) {
      if (!options[position].isExternal) continue
      val stream = streams.firstOrNull { it.isExternal && it.index == options[position].serverIndex }
      if (stream != null && stream.index !in used) {
        assign(position, stream)
      }
    }

    // a single HLS rendition is usually the server's requested audio or
    // subtitle; its codec and ordinal are properties of the transcode.
    if (localPositions.size == 1 && transcodedIndex != null) {
      val position = localPositions.first()
      val stream = streams.firstOrNull { it.index == transcodedIndex }
      if (stream != null && stream.index !in used &&
        (
          TrackLanguage.normalize(options[position].language) == null ||
            TrackLanguage.normalize(stream.language) == null ||
            TrackLanguage.matches(stream.language, options[position].language)
          )
      ) {
        assign(position, stream)
        return result
      }
    }

    val pairs = mutableListOf<Pair>()
    for ((ordinal, position) in localPositions.withIndex()) {
      val option = options[position]
      for ((streamOrdinal, stream) in embedded.withIndex()) {
        val languageMatches = TrackLanguage.matches(option.language, stream.language)
        val bothKnown = TrackLanguage.normalize(option.language) != null && TrackLanguage.normalize(stream.language) != null
        if (bothKnown && !languageMatches) continue
        val titleMatches = option.title?.let { it.isNotEmpty() && it.equals(stream.title ?: "", ignoreCase = true) } == true
        val codecMatches = codec(option.codec) != null && codec(option.codec) == codec(stream.codec)
        // when only some tracks are exposed, an ordinal alone is not
        // enough evidence to report an index from the original file.
        if (!(localPositions.size == embedded.size || languageMatches || titleMatches || codecMatches || embedded.size == 1)) continue
        val score = (if (languageMatches) 1000 else 0) + (if (titleMatches) 100 else 0) + (if (codecMatches) 50 else 0) +
          (if (option.isForced == stream.isForced) 12 else 0) + (if (option.isDefault == stream.isDefault) 8 else 0) +
          (if (ordinal == streamOrdinal) 4 else 0) + (if (option.id == stream.index) 1 else 0)
        pairs += Pair(position, stream, score)
      }
    }
    val assigned = mutableSetOf<Int>()
    val ordered = pairs.sortedWith(
      compareByDescending<Pair> { it.score }.thenBy { it.position }.thenBy { it.stream.index },
    )
    for (pair in ordered) {
      if (pair.position in assigned || pair.stream.index in used) continue
      assign(pair.position, pair.stream)
      assigned += pair.position
    }
    return result
  }

  private fun codec(value: String?): String? {
    val lowered = value?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return when (lowered) {
      "srt" -> "subrip"
      "e-ac-3", "ec-3" -> "eac3"
      "ac-3" -> "ac3"
      "pgs", "pgssub" -> "hdmv_pgs_subtitle"
      "tx3g" -> "mov_text"
      "vtt" -> "webvtt"
      else -> lowered
    }
  }

  public fun audio(
    tracks: List<TrackOption>,
    preferences: TrackPreferences,
    server: ServerTrackDefaults?,
    remembered: RememberedTrackChoice?,
  ): TrackOption? {
    if (preferences.rememberAudio) {
      recalled(remembered, tracks)?.let { return it }
    }
    val preferred = tracks.filter { TrackLanguage.matches(it.language, preferences.audioLanguage) }
    val index = server?.audioIndex
    if (index != null) {
      val pick = tracks.firstOrNull { it.serverIndex == index }
      if (pick != null) {
        // Jellyfin picks its default from the account's languages, so it
        // normally agrees. Servers that only echo the file's own default
        // (AIOMetadata, add-on releases) can name a dub instead; the
        // account's language wins when the file has it.
        val overruled = !preferences.playDefaultAudio &&
          TrackLanguage.normalize(preferences.audioLanguage) != null &&
          !TrackLanguage.matches(pick.language, preferences.audioLanguage) &&
          preferred.isNotEmpty()
        if (!overruled) return pick
      }
    }
    if (preferences.playDefaultAudio) {
      tracks.firstOrNull { it.isDefault }?.let { return it }
    }
    return preferred.firstOrNull { it.isDefault }
      ?: preferred.firstOrNull()
      ?: tracks.firstOrNull { it.isDefault }
      ?: tracks.firstOrNull()
  }

  public fun subtitle(
    tracks: List<TrackOption>,
    audio: TrackOption?,
    preferences: TrackPreferences,
    server: ServerTrackDefaults?,
    remembered: RememberedTrackChoice?,
  ): TrackOption? {
    val mode = preferences.subtitleMode
    if (mode == SubtitleMode.none) return null
    val available = if (mode == SubtitleMode.onlyForced) tracks.filter { it.isForced } else tracks
    if (preferences.rememberSubtitles) {
      if (remembered == RememberedTrackChoice.Off) return null
      recalled(remembered, available)?.let { return it }
    }
    val pref = TrackLanguage.normalize(preferences.subtitleLanguage)
    // smart depends on the audio actually chosen, not the server's
    // original pick (which may differ after a remembered series choice).
    if (mode == SubtitleMode.smart && (pref == null || TrackLanguage.matches(audio?.language, pref))) return null
    if (server != null && audio?.serverIndex == server.audioIndex && (audio == null || audio.serverIndex != null)) {
      val index = server.subtitleIndex
      if (index != null && index >= 0) {
        // smart and always name a language, so a server pick in
        // another one (the file's own flag) does not count
        val pick = available.firstOrNull { it.serverIndex == index }
        if (pick != null &&
          ((mode != SubtitleMode.smart && mode != SubtitleMode.always) || pref == null || TrackLanguage.matches(pick.language, pref))
        ) {
          return pick
        }
      } else if (mode != SubtitleMode.always || server.subtitleIndex != null) {
        // -1 is an explicit off (Jellyfin's remembered choice).
        // no index at all, under "always", is a server that did not
        // apply the account's languages, so the languages decide
        return null
      }
    }

    fun matchesPreference(track: TrackOption): Boolean = pref == null || TrackLanguage.matches(track.language, pref)

    val forced = available.filter { it.isForced && (matchesPreference(it) || TrackLanguage.normalize(it.language) == null) }
    val preferredForced = forced.filter { matchesPreference(it) }
    val bestForced = preferredForced.firstOrNull { it.isDefault } ?: preferredForced.firstOrNull() ?: forced.firstOrNull()
    val full = available.filter { !it.isForced && matchesPreference(it) }
    val bestFull = full.firstOrNull { it.isDefault } ?: full.firstOrNull()
    return when (mode) {
      SubtitleMode.none -> null
      SubtitleMode.onlyForced -> bestForced
      SubtitleMode.always -> bestFull ?: bestForced
      SubtitleMode.smart -> bestFull ?: preferredForced.firstOrNull()
      SubtitleMode.default -> {
        val flagged = available.filter { it.isDefault || it.isForced || it.isExternal }
        flagged.firstOrNull { it.isExternal && matchesPreference(it) }
          ?: flagged.firstOrNull { it.isDefault && matchesPreference(it) }
          ?: flagged.firstOrNull { it.isDefault }
          ?: flagged.firstOrNull { it.isExternal }
          ?: bestForced
      }
    }
  }

  private fun recalled(choice: RememberedTrackChoice?, tracks: List<TrackOption>): TrackOption? {
    val language = choice as? RememberedTrackChoice.Language ?: return null
    val matching = tracks.filter { TrackLanguage.matches(it.language, language.language) }
    val sameKind = matching.filter { it.isForced == language.forced }
    return sameKind.firstOrNull { it.isDefault }
      ?: sameKind.firstOrNull()
      ?: matching.firstOrNull { it.isDefault }
      ?: matching.firstOrNull()
  }
}

/**
 * Last known server preferences and manual series choices, scoped to the
 * server's user (not a changing token). Downloaded playback never needs HTTP.
 * Jellyfin remembers stream indices per item, not languages across episodes.
 */
public class TrackPreferenceStore(session: StoredSession, private val defaults: SettingsStore) {
  @Serializable
  private data class State(
    val preferences: TrackPreferences = TrackPreferences(),
    val series: Map<String, RememberedTracks> = emptyMap(),
    /** The preferences came from the server. Null in copies saved before this field. */
    val fetched: Boolean? = null,
  )

  private val key: String = run {
    val account = session.server + "\n" + session.userID
    "navigator.playback.tracks." + Base64.getEncoder().encodeToString(account.toByteArray(Charsets.UTF_8))
  }

  private var state: State
    get() = defaults.getString(key)
      ?.let { runCatching { NavigatorJson.decodeFromString(State.serializer(), it) }.getOrNull() }
      ?: State()
    set(value) {
      val encoded = runCatching { NavigatorJson.encodeToString(State.serializer(), value) }.getOrNull()
      // UserDefaults.set(nil) removes the key, like a failed encode in Swift.
      if (encoded != null) defaults.setString(key, encoded) else defaults.remove(key)
    }

  public val preferences: TrackPreferences get() = state.preferences

  /** Whether [preferences] is the server's answer, not the defaults. */
  public val hasSavedPreferences: Boolean get() = state.fetched == true

  public fun cache(preferences: TrackPreferences) {
    val series = state.series.toMutableMap()
    for (id in series.keys.toList()) {
      var tracks = series[id] ?: continue
      if (!preferences.rememberAudio) tracks = tracks.copy(audio = null)
      if (!preferences.rememberSubtitles) tracks = tracks.copy(subtitle = null)
      if (tracks == RememberedTracks()) series.remove(id) else series[id] = tracks
    }
    state = State(preferences = preferences, series = series, fetched = true)
  }

  public fun remembered(seriesID: String?): RememberedTracks =
    seriesID?.let { state.series[it] } ?: RememberedTracks()

  public fun remember(choice: RememberedTrackChoice?, kind: PlaybackStream.Kind, seriesID: String?) {
    if (seriesID == null) return
    val next = state
    var tracks = next.series[seriesID] ?: RememberedTracks()
    tracks = when {
      kind == PlaybackStream.Kind.audio && next.preferences.rememberAudio -> tracks.copy(audio = choice)
      kind == PlaybackStream.Kind.subtitle && next.preferences.rememberSubtitles -> tracks.copy(subtitle = choice)
      else -> return
    }
    state = next.copy(series = next.series + (seriesID to tracks))
  }
}
