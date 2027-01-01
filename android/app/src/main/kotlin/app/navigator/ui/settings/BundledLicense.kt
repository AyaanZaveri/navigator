package app.navigator.ui.settings

import android.content.res.AssetManager
import androidx.annotation.StringRes
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.Lucide
import app.navigator.ui.components.CreditLogo
import app.navigator.ui.components.DrawnMark

/**
 * The groups of the Open source licenses list, in the order of
 * `LicenseGroup` in `LicensesView.swift`. Kotlin and Android libraries stand
 * where the Swift app lists its Swift packages. There is no playback group
 * yet: the Android player has not been ported.
 */
enum class LicenseGroup(val rawValue: String, @param:StringRes val titleRes: Int) {
  app("app", R.string.licenses_group_app),
  images("images", R.string.licenses_group_images),
  design("design", R.string.licenses_group_design),
  packages("packages", R.string.licenses_group_packages),
  services("services", R.string.licenses_group_services),
}

/**
 * Open source software in the Android app, with its license text, and the
 * online services it uses, ported from `BundledLicense` in
 * `LicensesView.swift`. List only what the app links, bundles or calls, and
 * update versions with `gradle/libs.versions.toml`.
 *
 * License texts load from `assets/licenses/<resource>.txt`. A missing file
 * leaves the [licenseURL] link as the way to read the license.
 */
data class BundledLicense(
  val id: String,
  /** Names are proper nouns, so they stay as written in every language. */
  val name: String,
  val kind: Kind,
  val version: String? = null,
  /** The license of software, such as "MIT", or of a service's data, such as "ODbL 1.0". */
  val license: String? = null,
  /** What Navigator uses a service for, such as "Ratings". */
  @param:StringRes val useRes: Int? = null,
  val url: String? = null,
  /** Where the license (software) or the data license (service) is published. */
  val licenseURL: String? = null,
  val group: LicenseGroup,
  val logo: CreditLogo,
  /** Text resources in display order, without the `.txt` extension. */
  val resources: List<String> = emptyList(),
  /** A short notice under the details, such as an attribution a service requires. */
  @param:StringRes val noteRes: Int? = null,
) {
  enum class Kind {
    /** Software with a license and license files. */
    software,

    /** An online service. It has no license file; `useRes` says what Navigator uses it for. */
    service,
  }

  /**
   * The muted line under a name, for example "1.82.0 · ISC" or "Ratings".
   * A service shows what Navigator uses it for, not its data license.
   */
  fun summary(use: String?): String =
    listOfNotNull(version, if (kind == Kind.service) use else license ?: use).joinToString(" · ")

  /** The license texts from the app's assets, as written, so line breaks match the Swift app. */
  fun texts(assets: AssetManager): List<String> = resources.mapNotNull { resource ->
    runCatching { assets.open("licenses/$resource.txt").bufferedReader().use { it.readText() } }
      .getOrNull()
      ?.replace("\r\n", "\n")
      ?.trim()
  }

  companion object {
    private fun software(
      id: String,
      name: String,
      version: String? = null,
      license: String,
      url: String? = null,
      licenseURL: String? = null,
      group: LicenseGroup,
      logo: CreditLogo,
      resources: List<String>,
    ) = BundledLicense(id, name, Kind.software, version, license, null, url, licenseURL, group, logo, resources)

    private fun service(
      id: String,
      name: String,
      @StringRes use: Int,
      url: String,
      dataLicense: String? = null,
      licenseURL: String? = null,
      logo: CreditLogo,
      @StringRes note: Int,
    ) = BundledLicense(id, name, Kind.service, null, dataLicense, use, url, licenseURL, LicenseGroup.services, logo, emptyList(), note)

    private const val APACHE = "https://www.apache.org/licenses/LICENSE-2.0"

    // logos the swift app ships as images use a letter or symbol tile until their drawables
    // are added under res/drawable as credit_<id>.
    val all: List<BundledLicense> = listOf(
      software("navigator", "Navigator", license = "GPL-3.0-only", url = "https://github.com/AyaanZaveri/navigator",
        licenseURL = "https://www.gnu.org/licenses/gpl-3.0.html", group = LicenseGroup.app,
        logo = CreditLogo.Drawn(DrawnMark.navigator), resources = listOf("Navigator-LICENSE")),
      software("network-logos", "Network logos", license = "Public domain and CC0-1.0", group = LicenseGroup.images,
        logo = CreditLogo.Symbol(Lucide.tv), resources = listOf("NetworkLogos-NOTICE")),
      software("subtitle-preview", "Subtitle preview photograph", license = "Pexels License",
        url = "https://www.pexels.com/photo/silhouette-of-mountains-1323550/", licenseURL = "https://www.pexels.com/license/",
        group = LicenseGroup.images, logo = CreditLogo.Symbol(Lucide.camera), resources = listOf("SubtitlePreview-LICENSE")),
      software("credit-logos", "Credit logos", license = "Trademarks of their owners", group = LicenseGroup.images,
        logo = CreditLogo.Symbol(Lucide.palette), resources = listOf("CreditLogos-NOTICE")),
      software("circle-flags", "circle-flags", license = "MIT", url = "https://github.com/HatScripts/circle-flags",
        licenseURL = "https://github.com/HatScripts/circle-flags/blob/gh-pages/LICENSE", group = LicenseGroup.images,
        logo = CreditLogo.Symbol(Lucide.globe2), resources = listOf("CircleFlags-LICENSE")),
      software("lucide", "Lucide", version = "1.82.0", license = "ISC", url = "https://github.com/lucide-icons/lucide",
        licenseURL = "https://github.com/lucide-icons/lucide/blob/main/LICENSE", group = LicenseGroup.design,
        logo = CreditLogo.Monogram("L"), resources = listOf("Lucide-LICENSE")),
      software("sunghyun-sans", "Sunghyun Sans", license = "OFL-1.1", url = "https://github.com/anaclumos/sunghyun-sans",
        licenseURL = "https://openfontlicense.org", group = LicenseGroup.design, logo = CreditLogo.Monogram("Aa"),
        resources = listOf("SunghyunSans-LICENSE")),
      software("androidx", "AndroidX and Jetpack Compose", license = "Apache-2.0", url = "https://github.com/androidx/androidx",
        licenseURL = APACHE, group = LicenseGroup.packages, logo = CreditLogo.Monogram("A"), resources = listOf("Apache-2.0")),
      software("coil", "Coil", version = "3.6.3", license = "Apache-2.0", url = "https://github.com/coil-kt/coil",
        licenseURL = APACHE, group = LicenseGroup.packages, logo = CreditLogo.Monogram("C"), resources = listOf("Apache-2.0")),
      software("haze", "Haze", version = "2.1.0", license = "Apache-2.0", url = "https://github.com/chrisbanes/haze",
        licenseURL = APACHE, group = LicenseGroup.packages, logo = CreditLogo.Monogram("H"), resources = listOf("Apache-2.0")),
      software("jellyfin-sdk-kotlin", "jellyfin-sdk-kotlin", version = "1.9.4", license = "LGPL-3.0",
        url = "https://github.com/jellyfin/jellyfin-sdk-kotlin", licenseURL = "https://www.gnu.org/licenses/lgpl-3.0.html",
        group = LicenseGroup.packages, logo = CreditLogo.Drawn(DrawnMark.jellyfin), resources = listOf("JellyfinSDKKotlin-LICENSE")),
      software("kotlin", "Kotlin", version = "2.4.21", license = "Apache-2.0", url = "https://github.com/JetBrains/kotlin",
        licenseURL = APACHE, group = LicenseGroup.packages, logo = CreditLogo.Monogram("K"), resources = listOf("Apache-2.0")),
      software("kotlinx-coroutines", "kotlinx.coroutines", version = "1.11.0", license = "Apache-2.0",
        url = "https://github.com/Kotlin/kotlinx.coroutines", licenseURL = APACHE, group = LicenseGroup.packages,
        logo = CreditLogo.Monogram("K"), resources = listOf("Apache-2.0")),
      software("kotlinx-serialization", "kotlinx.serialization", version = "1.13.0", license = "Apache-2.0",
        url = "https://github.com/Kotlin/kotlinx.serialization", licenseURL = APACHE, group = LicenseGroup.packages,
        logo = CreditLogo.Monogram("K"), resources = listOf("Apache-2.0")),
      software("okhttp", "OkHttp", version = "5.5.1", license = "Apache-2.0", url = "https://github.com/square/okhttp",
        licenseURL = APACHE, group = LicenseGroup.packages, logo = CreditLogo.Monogram("O"), resources = listOf("Apache-2.0")),
      service("jellyfin", "Jellyfin", use = R.string.licenses_use_media_server, url = "https://jellyfin.org",
        logo = CreditLogo.Drawn(DrawnMark.jellyfin), note = R.string.licenses_note_jellyfin),
      service("tmdb", "TMDB", use = R.string.licenses_use_title_details, url = "https://www.themoviedb.org",
        logo = CreditLogo.Monogram("T"), note = R.string.licenses_note_tmdb),
      service("cinemeta", "Cinemeta", use = R.string.licenses_use_title_details, url = "https://www.stremio.com",
        logo = CreditLogo.Monogram("C"), note = R.string.licenses_note_cinemeta),
      service("mdblist", "MDBList", use = R.string.licenses_use_ratings, url = "https://mdblist.com",
        logo = CreditLogo.Monogram("M"), note = R.string.licenses_note_mdblist),
      service("imdb", "IMDb", use = R.string.licenses_use_ratings, url = "https://www.imdb.com",
        logo = CreditLogo.Monogram("I"), note = R.string.licenses_note_imdb),
      service("rotten-tomatoes", "Rotten Tomatoes", use = R.string.licenses_use_ratings, url = "https://www.rottentomatoes.com",
        logo = CreditLogo.Monogram("R"), note = R.string.licenses_note_rotten_tomatoes),
      service("athlete-portraits", "Wikimedia Commons", use = R.string.licenses_use_athlete_portraits, url = "https://commons.wikimedia.org",
        dataLicense = "Photo credits and licenses", licenseURL = "https://github.com/AyaanZaveri/navigator/blob/athlete-portraits/CREDITS.md",
        logo = CreditLogo.Symbol(Lucide.camera), note = R.string.licenses_note_athlete_portraits),
      service("iptv-epg", "IPTV-EPG", use = R.string.licenses_use_channel_logos, url = "https://iptv-epg.org",
        logo = CreditLogo.Color(R.drawable.credit_iptv_epg), note = R.string.licenses_note_iptv_epg),
      service("tv-logos", "tv-logos", use = R.string.licenses_use_channel_logos, url = "https://github.com/tv-logo/tv-logos",
        logo = CreditLogo.Symbol(Lucide.tv), note = R.string.licenses_note_tv_logos),
      service("iptv-org", "iptv-org", use = R.string.licenses_use_channel_logos, url = "https://github.com/iptv-org/database",
        dataLicense = "Unlicense", licenseURL = "https://github.com/iptv-org/database/blob/master/LICENSE",
        logo = CreditLogo.Symbol(Lucide.tv), note = R.string.licenses_note_iptv_org),
      service("theintrodb", "TheIntroDB", use = R.string.licenses_use_skip_timings, url = "https://theintrodb.org",
        dataLicense = "Non-commercial use", licenseURL = "https://theintrodb.org/docs/terms",
        logo = CreditLogo.Color(R.drawable.credit_theintrodb), note = R.string.licenses_note_theintrodb),
      service("skipdb", "SkipDB", use = R.string.licenses_use_skip_timings, url = "https://skipdb.tv",
        dataLicense = "ODbL 1.0", licenseURL = "https://skipdb.tv/license",
        logo = CreditLogo.AppIcon(R.drawable.credit_skipdb), note = R.string.licenses_note_skipdb),
      service("introdb", "IntroDB", use = R.string.licenses_use_skip_timings, url = "https://introdb.app",
        dataLicense = "ODbL", licenseURL = "https://introdb.app/docs/terms",
        logo = CreditLogo.Color(R.drawable.credit_introdb), note = R.string.licenses_note_introdb),
    )

    /**
     * License files wrap at about 80 characters. Joins the lines of each
     * paragraph so the text wraps to the screen instead, keeping blank
     * lines between paragraphs and starting list items on their own line.
     */
    fun reflow(text: String): String =
      text.split("\n\n").map { paragraph ->
        val result = StringBuilder()
        for (raw in paragraph.split("\n")) {
          val line = raw.trim()
          if (line.isEmpty()) continue
          when {
            result.isEmpty() -> result.append(line)
            ListMarker.containsMatchIn(line) -> result.append('\n').append(line)
            else -> result.append(' ').append(line)
          }
        }
        result.toString()
      }
        .filter { it.isNotEmpty() }
        .joinToString("\n\n")

    // the swift regex `^([-*•]|\(?[0-9a-zA-Z]{1,3}[.)])\s`, anchored at the line start.
    private val ListMarker = Regex("^([-*•]|\\(?[0-9a-zA-Z]{1,3}[.)])\\s")

    /** The list sections: groups in order, entries sorted by name inside a group. */
    val sections: List<Pair<LicenseGroup, List<BundledLicense>>>
      get() = LicenseGroup.entries.mapNotNull { group ->
        val entries = all.filter { it.group == group }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        if (entries.isEmpty()) null else group to entries
      }
  }
}

/** The logo column. Every row draws its logo in this square, so the names line up. */
internal val LicenseLogoSize = 24.dp
