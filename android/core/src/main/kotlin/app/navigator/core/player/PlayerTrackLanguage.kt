package app.navigator.core.player

import java.text.Collator
import java.util.Locale

/** A track as the drawer shows it. */
public data class PlayerTrackDisplay(
  /** The full language name (`English`), or the track's own name when the language is unknown. */
  val label: String,
  /** The track's own name and a readable codec, never a repeat of the language. */
  val detail: String? = null,
  /** The canonical language tag (`en`, `pt-BR`), when known. */
  val language: String? = null,
  /** The circle flag's country code (`GB`, `BR`), when the language has one. */
  val flag: String? = null,
  /**
   * The audio format logo (`dd+`, `dd`, `truehd`, `atmos`, `dts-x`), as
   * the stream filters name it, when the track has one.
   */
  val format: String? = null,
  /**
   * The detail without the codec words the format logo stands for. The
   * drawer shows it beside the logo; `detail` stays the spoken text.
   */
  val formatDetail: String? = null,
)

/** Track labels, flags and order, ported from `mobile/lib/player-track-language.ts`. */
public object PlayerTrackLanguage {
  internal val unknownCodes: Set<String> = setOf("unknown", "und", "mul", "zxx")
  internal val aliases: Map<String, String> = mapOf("pob" to "pt-BR", "pb" to "pt-BR", "scc" to "sr", "scr" to "hr")
  internal val iso6392: Map<String, String> = mapOf(
    "ara" to "ar", "ben" to "bn", "bos" to "bs", "bul" to "bg", "cat" to "ca", "chi" to "zh", "zho" to "zh",
    "hrv" to "hr", "ces" to "cs", "cze" to "cs", "dan" to "da", "dut" to "nl", "nld" to "nl", "eng" to "en",
    "est" to "et", "fin" to "fi", "fra" to "fr", "fre" to "fr", "deu" to "de", "ger" to "de", "ell" to "el",
    "gre" to "el", "heb" to "he", "hin" to "hi", "hun" to "hu", "isl" to "is", "ice" to "is", "ind" to "id",
    "ita" to "it", "jpn" to "ja", "kor" to "ko", "lav" to "lv", "lit" to "lt", "msa" to "ms", "may" to "ms",
    "nor" to "no", "nob" to "nb", "nno" to "nn", "fas" to "fa", "per" to "fa", "pol" to "pl", "por" to "pt",
    "ron" to "ro", "rum" to "ro", "rus" to "ru", "srp" to "sr", "slk" to "sk", "slo" to "sk", "slv" to "sl",
    "spa" to "es", "swe" to "sv", "tgl" to "tl", "tam" to "ta", "tel" to "te", "tha" to "th", "tur" to "tr",
    "ukr" to "uk", "urd" to "ur", "vie" to "vi",
  )

  internal data class Representative(val country: String, val name: String)

  /**
   * Each language's representative country and English name, from the
   * mobile app's `assets/track-flags/flags.json`.
   */
  internal val representatives: Map<String, Representative> = listOf(
    "en" to ("GB" to "English"), "ar" to ("SA" to "Arabic"), "bn" to ("BD" to "Bangla"), "bs" to ("BA" to "Bosnian"),
    "bg" to ("BG" to "Bulgarian"), "ca" to ("ES-CT" to "Catalan"), "zh" to ("CN" to "Chinese"), "hr" to ("HR" to "Croatian"),
    "cs" to ("CZ" to "Czech"), "da" to ("DK" to "Danish"), "nl" to ("NL" to "Dutch"), "et" to ("EE" to "Estonian"),
    "fi" to ("FI" to "Finnish"), "fr" to ("FR" to "French"), "de" to ("DE" to "German"), "el" to ("GR" to "Greek"),
    "he" to ("IL" to "Hebrew"), "hi" to ("IN" to "Hindi"), "hu" to ("HU" to "Hungarian"), "is" to ("IS" to "Icelandic"),
    "id" to ("ID" to "Indonesian"), "it" to ("IT" to "Italian"), "ja" to ("JP" to "Japanese"), "ko" to ("KR" to "Korean"),
    "lv" to ("LV" to "Latvian"), "lt" to ("LT" to "Lithuanian"), "ms" to ("MY" to "Malay"), "no" to ("NO" to "Norwegian"),
    "nb" to ("NO" to "Norwegian Bokmål"), "nn" to ("NO" to "Norwegian Nynorsk"), "fa" to ("IR" to "Persian"),
    "pl" to ("PL" to "Polish"), "pt" to ("PT" to "Portuguese"), "ro" to ("RO" to "Romanian"), "ru" to ("RU" to "Russian"),
    "sr" to ("RS" to "Serbian"), "sk" to ("SK" to "Slovak"), "sl" to ("SI" to "Slovenian"), "es" to ("ES" to "Spanish"),
    "sv" to ("SE" to "Swedish"), "tl" to ("PH" to "Filipino"), "fil" to ("PH" to "Filipino"), "ta" to ("IN" to "Tamil"),
    "te" to ("IN" to "Telugu"), "th" to ("TH" to "Thai"), "tr" to ("TR" to "Turkish"), "uk" to ("UA" to "Ukrainian"),
    "ur" to ("PK" to "Urdu"), "vi" to ("VN" to "Vietnamese"),
  ).associate { (code, value) -> code to Representative(value.first, value.second) }

  /**
   * The circle flags the app bundles: every representative country and the
   * regions that subtitle tags name most often. A region without a flag
   * here falls back to the language's representative country.
   */
  public val flagCountries: Set<String> = representatives.values.map { it.country }.toSet() + setOf(
    "US", "CA", "AU", "NZ", "IE", "ZA", "BR", "MX", "AR", "CL", "CO", "PE", "VE", "BE", "CH", "AT",
    "LU", "TW", "HK", "SG", "MO", "EG", "AE", "MA", "IQ", "LB", "JO", "ME", "XK", "CY", "PR", "EU",
  )

  internal val codecNames: Map<String, String> = mapOf(
    "aac" to "AAC", "ac3" to "Dolby Digital", "eac3" to "Dolby Digital Plus", "e-ac-3" to "Dolby Digital Plus",
    "truehd" to "Dolby TrueHD", "dts" to "DTS", "flac" to "FLAC", "opus" to "Opus", "vorbis" to "Vorbis", "mp3" to "MP3",
    "alac" to "ALAC", "subrip" to "SRT", "srt" to "SRT", "ass" to "ASS", "ssa" to "SSA", "webvtt" to "WebVTT", "vtt" to "WebVTT",
    "hdmv_pgs_subtitle" to "PGS", "pgs" to "PGS", "pgssub" to "PGS", "dvd_subtitle" to "VobSub", "dvdsub" to "VobSub",
    "mov_text" to "Timed Text", "tx3g" to "Timed Text",
    "eia_608" to "Closed captions", "eia_708" to "Closed captions", "dvb_subtitle" to "DVB", "dvbsub" to "DVB",
  )

  private val atmosPattern = Regex("\\batmos\\b")
  private val dtsXPattern = Regex("\\bdts[ :-]?x\\b")

  /** `en`, `pt-BR` or `zh-Hant-TW` for a raw engine or server language tag. */
  public fun canonical(language: String?): String? {
    val raw = language?.trim()?.replace("_", "-")?.lowercase()
    if (raw.isNullOrEmpty()) return null
    val base = raw.split("-").firstOrNull { it.isNotEmpty() } ?: return null
    if (base in unknownCodes) return null
    val normalized = (aliases[raw] ?: raw).lowercase()
    // swift's split drops empty pieces, so "en--us" reads as "en", "us".
    val parts = normalized.split("-").filter { it.isNotEmpty() }
    val first = parts.firstOrNull() ?: return null
    if (first.length !in 2..3 || !first.all { it.isLetter() }) return null
    var script: String? = null
    var region: String? = null
    for (part in parts.drop(1)) {
      if (script == null && region == null && part.length == 4 && part.all { it.isLetter() }) {
        script = part.take(1).uppercase() + part.drop(1)
      } else if (region == null && ((part.length == 2 && part.all { it.isLetter() }) || (part.length == 3 && part.all { it.isDigit() }))) {
        region = part.uppercase()
      } else {
        return null
      }
    }
    return listOfNotNull(iso6392[first] ?: first, script, region).joinToString("-")
  }

  internal data class Info(
    val canonical: String,
    val baseName: String?,
    val label: String,
    val flag: String?,
  )

  /** The english name of a language code, or null when the jvm does not know it. */
  private fun languageName(code: String): String? {
    val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
    return name.takeIf { it.isNotEmpty() && !it.equals(code, ignoreCase = true) }
  }

  /** The english name of a region code, or null when the jvm does not know it. */
  private fun regionName(code: String): String? {
    val locale = runCatching { Locale.Builder().setRegion(code).build() }.getOrNull() ?: return null
    val name = locale.getDisplayCountry(Locale.ENGLISH)
    return name.takeIf { it.isNotEmpty() && !it.equals(code, ignoreCase = true) }
  }

  internal fun info(language: String?, flags: Set<String> = flagCountries): Info? {
    val canonical = canonical(language) ?: return null
    val parts = canonical.split("-")
    val base = parts[0]
    val region = parts.drop(1).firstOrNull { it.length != 4 }
    val representative = representatives[base]
    var label: String? = null
    if (region != null) {
      val name = languageName(base)
      val regionName = regionName(region)
      if (name != null && regionName != null) label = "$name ($regionName)"
    } else {
      label = languageName(base)
    }
    label = label ?: representative?.let { rep -> region?.let { "${rep.name} ($it)" } ?: rep.name }
    if (label == null) return null
    val country = region?.takeIf { it in flags } ?: representative?.country
    return Info(canonical = canonical, baseName = representative?.name, label = label, flag = country?.takeIf { it in flags })
  }

  /** `Dolby Digital Plus` for `eac3`, `SRT` for `subrip`. */
  public fun codecName(codec: String?): String? {
    val value = codec?.trim()
    if (value.isNullOrEmpty()) return null
    return codecNames[value.lowercase()] ?: value.uppercase()
  }

  /**
   * The format logo key for an audio track: Atmos and DTS:X from the
   * track's name, then the Dolby codecs.
   */
  public fun formatKey(codec: String?, name: String?): String? {
    val lowered = name?.lowercase() ?: ""
    val trimmed = codec?.trim()?.lowercase()
    // engines report atmos and dts:x only in the track title, never as the codec
    if (atmosPattern.containsMatchIn(lowered)) return "atmos"
    if ((trimmed == null || trimmed == "dts") && dtsXPattern.containsMatchIn(lowered)) return "dts-x"
    return when (trimmed) {
      "eac3", "e-ac-3", "ec-3" -> "dd+"
      "ac3" -> "dd"
      "truehd" -> "truehd"
      else -> null
    }
  }

  /**
   * The detail parts with the words a format logo already shows removed,
   * such as `Dolby Digital Plus` beside the DD+ logo.
   */
  internal fun formatDetail(details: List<String>, format: String?, codecLabel: String?): String? {
    if (format == null) return null
    val words: List<String> = when (format) {
      "atmos" -> listOf("Dolby Atmos", "Atmos")
      "dts-x" -> listOf("DTS:X", "DTS-X", "DTS X", "DTSX")
      else -> listOfNotNull(codecLabel)
    }
    val parts = details.mapNotNull { part ->
      var text = part
      for (word in words) text = text.replace(word, "", ignoreCase = true)
      // a removed word can leave "5.1 -" or a double space behind
      text = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").trim(' ', '-', '·', ',')
      text.ifEmpty { null }
    }
    return if (parts.isEmpty()) null else parts.joinToString(" · ")
  }

  /** Language as the label, and the track's own name and codec as the detail. */
  public fun display(
    name: String?,
    language: String?,
    codec: String?,
    index: Int,
    flags: Set<String> = flagCountries,
  ): PlayerTrackDisplay {
    val codecLabel = codecName(codec)
    val info = info(language, flags)
    if (info == null) {
      // "UND (ac3)" says nothing, but a real name such as "Track (pgs)" stays whole.
      val plain = plainDisplay(name?.takeUnless { ownName(it, codec).lowercase() in unknownCodes }, language, index)
      // a channel's captions often carry no language, so their kind is all there is to say.
      if (codecLabel != null && plain.first.equals(codecLabel, ignoreCase = true)) return PlayerTrackDisplay(label = codecLabel, detail = plain.second)
      val parts = listOfNotNull(plain.second, codecLabel)
      val detail = parts.joinToString(" · ")
      val format = formatKey(codec, name)
      return PlayerTrackDisplay(
        label = plain.first,
        detail = detail.ifEmpty { null },
        format = format,
        formatDetail = formatDetail(parts, format, codecLabel),
      )
    }

    val redundant = listOf(language, info.canonical, info.canonical.split("-")[0], info.label, info.baseName, "unknown")
      .mapNotNull { it?.lowercase() }.toSet()
    val details = mutableListOf<String>()
    val trimmedName = name?.trim()
    if (!trimmedName.isNullOrEmpty()) {
      val base = ownName(trimmedName, codec)
      if (base.isNotEmpty() && base.lowercase() !in redundant) {
        // "English SDH" and similar labels already include the primary name.
        val prefix = listOfNotNull(info.label, info.baseName).firstOrNull { base.lowercase().startsWith(it.lowercase() + " ") }
        val detail = prefix?.let { base.drop(it.length).trim() } ?: base
        if (detail.isNotEmpty() && details.none { it.lowercase() == detail.lowercase() }) details += detail
      }
    }
    if (codecLabel != null && details.none { it.uppercase().contains(codecLabel.uppercase()) }) details += codecLabel
    val format = formatKey(codec, name)
    return PlayerTrackDisplay(
      label = info.label,
      detail = if (details.isEmpty()) null else details.joinToString(" · "),
      language = info.canonical,
      flag = info.flag,
      format = format,
      formatDetail = formatDetail(details, format, codecLabel),
    )
  }

  /** Engines name untitled tracks "ENG (eac3)" or "UND (ac3)". The codec is shown separately. */
  private fun ownName(name: String, codec: String?): String {
    val trimmed = name.trim()
    val open = trimmed.lastIndexOf('(')
    if (open < 0 || !trimmed.endsWith(")")) return trimmed
    val suffix = trimmed.substring(open + 1, trimmed.length - 1).trim().lowercase()
    return if (suffix == codec?.trim()?.lowercase() || codecNames[suffix] != null) trimmed.substring(0, open).trim() else trimmed
  }

  /** The fallback when the language is unknown: the track's name, or `Track 2`. Returns the label and detail. */
  internal fun plainDisplay(name: String?, language: String?, index: Int): Pair<String, String?> {
    val trimmedName = name?.trim() ?: ""
    // "und" and the like are codes for "nobody said", not a language to show.
    val trimmedLanguage = language?.trim()?.takeUnless { it.lowercase() in unknownCodes } ?: ""
    val primary = when {
      trimmedName.isNotEmpty() -> trimmedName
      trimmedLanguage.isNotEmpty() -> trimmedLanguage
      else -> "Track ${index + 1}"
    }
    val parts = mutableListOf<String>()
    if (trimmedLanguage.isNotEmpty() && trimmedLanguage.lowercase() != primary.lowercase()) parts += trimmedLanguage.uppercase()
    return primary to (if (parts.isEmpty()) null else parts.joinToString(" · "))
  }

  /** The web order: known languages first, English first, then by name. */
  public fun <T> sorted(tracks: List<T>, display: (T) -> PlayerTrackDisplay): List<T> {
    // primary strength ignores case and diacritics, like swift's caseInsensitive + diacriticInsensitive.
    val collator = Collator.getInstance(Locale.ENGLISH).apply { strength = Collator.PRIMARY }
    data class Entry<T>(val index: Int, val track: T, val display: PlayerTrackDisplay)
    return tracks.mapIndexed { index, track -> Entry(index, track, display(track)) }
      .sortedWith { a, b ->
        val aKnown = a.display.language != null
        val bKnown = b.display.language != null
        if (aKnown != bKnown) return@sortedWith if (aKnown) -1 else 1
        val aEnglish = a.display.language?.split("-")?.first() == "en"
        val bEnglish = b.display.language?.split("-")?.first() == "en"
        if (aEnglish != bEnglish) return@sortedWith if (aEnglish) -1 else 1
        val order = collator.compare(a.display.label, b.display.label)
        if (order != 0) order else a.index.compareTo(b.index)
      }
      .map { it.track }
  }
}
