package app.navigator.core

import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// the logo pass from portal hop, whose /tiles page explains the first rules and
// shows the logos behind each number. channel logos come from hosts that agree
// on nothing: white ink, black ink, finished rectangles, wide margins. on one
// neutral tile half of them are hard to read.
//
// this file decides. LogoReading counts what is in a logo, LogoRedraw turns one
// into a single color, LogoBanner works on logos that fill their canvas, and
// LogoColor changes colors.

/**
 * How a channel's logo sits on its tile: the tile's color, the logo redrawn
 * where that color comes from the logo, and where its ink is.
 */
@Serializable
data class LogoTile(
  val route: Route,
  /** The tile's color, or null for the neutral tile. */
  val color: RGB? = null,
  /** The redrawn logo, premultiplied RGBA8, [width] by [height]. Null to draw the original. */
  val pixels: ByteArray? = null,
  /**
   * The size of the drawn logo in pixels. It differs from the measured size
   * only for a picture, which grows to the shape of a tile.
   */
  val width: Int,
  val height: Int,
  /** Where the ink is inside the canvas. */
  val ink: WordmarkBounds,
  /** White artwork with no color of its own, which reads on any dark enough tile. */
  val isWhite: Boolean = false,
  /**
   * A finished rectangle that stays a small card on the tile. Only a card
   * gets round corners: they would bite into lettering.
   */
  val isCard: Boolean = false,
  /** The file itself has dark ink, so it needs this tile: without one, a dark page hides a part of it. */
  val isLostOnDark: Boolean = false,
  /**
   * The logo's main color, for a tile that does not show it: a white, gray
   * or dark tile, or a picture that covers its tile. Null for black, white and rainbows.
   */
  internal val accent: RGB? = null,
) {
  /**
   * The background of the channel's programs, and a stronger one for the part that
   * has aired. Both keep the logo's hue and leave enough contrast for the small text.
   */
  fun guideTint(dark: Boolean, aired: Boolean = false): RGB? {
    val source = accent ?: color ?: return null
    val brand = LogoColor.of(source.packed)
    if (brand.chroma < grayBelow) return null
    // white or black on top would wash the hue out, so the aired part is a richer shade of it.
    val (lightness, chroma) = if (dark) (if (aired) 0.36 to 0.085 else 0.285 to 0.055) else (if (aired) 0.9 to 0.08 else 0.94 to 0.045)
    // the aired part goes on from the tile, so beside a darker tile the whole row is darker.
    val tile = color?.let { LogoColor.of(it.packed).lightness } ?: 1.0
    val share = if (dark) minOf(1.0, maxOf(0.3, tile) / 0.36) else 1.0
    return unpack(LogoColor(lightness = lightness * share, chroma = chroma * share, hue = tileHue(brand)).rgb)
  }

  /** Channel values from 0 to 255. */
  @Serializable
  data class RGB(val red: Int, val green: Int, val blue: Int) {
    /** 0xRRGGBB, as the pixels have it. */
    internal val packed: Int get() = packRGB(red, green, blue)
    internal val supportsWhiteMark: Boolean get() = chromaOf(packed) > 40 && LogoColor.whiteContrast(packed) >= contrast
  }

  /** A white mark can get its color from a version that only appears in another group. */
  // kept between launches, or a channel is gray in search until the guide has shown it.
  class SharedColors {
    /** By the channel and not by the file: the channel has one color, and the sources have different files of its logo. */
    private val colors = mutableMapOf<String, RGB>()

    /** For the disk. */
    val saved: Map<String, RGB> get() = colors.toMap()

    /** Goes up with each new color. */
    val count: Int get() = colors.size

    /** Adds the colors of an earlier launch. A color of this one stays, since it is on screen. */
    fun add(saved: Map<String, RGB>) = saved.toSortedMap().forEach { (key, color) ->
      // before, a key was the source, the channel and the address of the logo.
      val parts = key.split('\n')
      colors.putIfAbsent(if (parts.size == 3) parts[1] else key, color)
    }

    /** Keep the first readable color of this channel. Never share the provider's image or stream. */
    fun resolve(tile: LogoTile, channel: LiveChannel, source: ChannelLogoSource): LogoTile {
      if (!tile.isWhite || source == ChannelLogoSource.server || channel.identity.startsWith("id:")) return tile
      val key = channel.identity
      val known = colors[key]
      if (known != null) return if (tile.color == known) tile else tile.copy(color = known)
      val color = tile.color ?: return tile
      if (color.supportsWhiteMark) colors[key] = color
      return tile
    }
  }

  /** Which rule decided. */
  @Serializable
  enum class Route(val rawValue: String) {
    /** Its own colors on a dark tile. */
    @SerialName("plain")
    plain("plain"),

    /** The logo fills its canvas, and the tile continues its edge color. */
    @SerialName("border")
    border("border"),

    /** A finished picture, drawn from edge to edge. */
    @SerialName("picture")
    picture("picture"),

    /** Its own colors on a light tile, because the dark one would hide them. */
    @SerialName("paper")
    paper("paper"),

    /** Dark ink with no color, turned white. */
    @SerialName("whitened")
    whitened("whitened"),

    /** One color: the tile takes it, and the mark turns white, or black on a bright tile. */
    @SerialName("redrawn")
    redrawn("redrawn"),
    ;

    companion object {
      fun fromRawValue(raw: String): Route? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  /** Where the whole canvas goes, as [placement] answers it. */
  data class Placement(val x: Double, val y: Double, val width: Double, val height: Double)

  /**
   * The logo's own color for a progress bar on the tile: CNN's red on white. Null when the tile is that
   * color already or the bar would be hard to see, and then the bar is only light or dark.
   */
  val barColor: RGB? get() = accent?.takeIf { !isPicture && LogoColor.contrast(it.packed, (color ?: base).packed) >= contrast }

  /** A picture from edge to edge, so what is drawn on it needs a shade. */
  val isPicture: Boolean get() = route == Route.picture

  /** The tile is light, so what is drawn on it is dark. */
  val isLight: Boolean get() = color?.let(MatchupCrest::isLight) ?: false

  /** The canvas's width over its height. */
  val aspect: Double get() = width.toDouble() / height.toDouble()

  /**
   * The tile in the brand color of another version of the logo, for white
   * artwork that has none. Null when white is hard to read on it, or when it
   * is as gray as the neutral tile.
   */
  fun recolored(like: LogoTile): LogoTile? {
    // a picture can have any color, and paper has none.
    val brand = when (like.route) {
      Route.border, Route.redrawn -> like.accent ?: like.color
      Route.plain -> if (like.isCard) like.accent else null
      Route.picture, Route.paper, Route.whitened -> null
    }
    if (!isWhite || brand == null || !brand.supportsWhiteMark) return null
    return copy(color = brand)
  }

  /**
   * Where to draw the whole canvas so its ink fills `width` by `height`,
   * the inner box of a tile ([boxWidth], [boxHeight]). The logo's own margin
   * hangs outside and is cut off. A picture covers the whole tile.
   */
  fun placement(width: Double, height: Double): Placement {
    if (route == Route.picture) {
      val drawn = max(width / boxWidth, height / boxHeight * aspect)
      val tall = drawn / aspect
      return Placement((width - drawn) / 2, (height - tall) / 2, drawn, tall)
    }
    // a long name is low, so it may be a little wider.
    val shape = aspect * ink.width / ink.height
    val wide = width * (1 + (if (isCard) 0.2 else 0.1) * min(1.0, max(0.0, (shape - 3) / 3)))
    // a tiny mark in a large canvas grows, but not until it is soft.
    val most = min(width, height * aspect) * (if (route == Route.border) 2.6 else 1.8)
    val drawn = min(wide / ink.width, min(height / ink.height * aspect, most))
    val tall = drawn / aspect
    return Placement(width / 2 - drawn * (ink.left + ink.width / 2), height / 2 - tall * (ink.top + ink.height / 2), drawn, tall)
  }

  // a data class compares arrays by identity; swift compares their bytes.
  override fun equals(other: Any?): Boolean =
    this === other ||
      other is LogoTile && route == other.route && color == other.color && pixels.contentEquals(other.pixels) &&
      width == other.width && height == other.height && ink == other.ink && isWhite == other.isWhite &&
      isCard == other.isCard && isLostOnDark == other.isLostOnDark && accent == other.accent

  override fun hashCode(): Int {
    var result = route.hashCode()
    result = 31 * result + color.hashCode()
    result = 31 * result + pixels.contentHashCode()
    result = 31 * result + width
    result = 31 * result + height
    result = 31 * result + ink.hashCode()
    result = 31 * result + isWhite.hashCode()
    result = 31 * result + isCard.hashCode()
    result = 31 * result + isLostOnDark.hashCode()
    return 31 * result + accent.hashCode()
  }

  companion object {
    /** The longest edge to measure. The largest tile is under 400 pixels wide. */
    const val maxEdge: Int = 384

    /**
     * The neutral tile. One color in light and dark mode: what is left for
     * it is almost all white artwork, which needs a dark tile.
     */
    val base: RGB = RGB(0x26, 0x26, 0x26)
    internal val paper: RGB = RGB(0xFA, 0xFA, 0xFA)
    internal val white: RGB = RGB(0xFF, 0xFF, 0xFF)

    /** The mark on a tile that is too bright for white. */
    internal val black: RGB = RGB(0x16, 0x16, 0x16)

    /**
     * The part of a tile the ink fills. The sides get more air than the top,
     * or a wide wordmark towers over a square mark.
     */
    const val boxWidth: Double = 0.72
    const val boxHeight: Double = 0.66

    /** Under this chroma a tile is gray. Even a deliberately tinted dark tile can have very little. */
    private const val grayBelow = 0.015
    private const val opaqueBelow = 0.12
    private const val manyHuesAbove = 0.25

    /** The tile's color must be the color of the logo, not of one small part of it. */
    private const val accentShareBelow = 0.88
    private const val colorfulAbove = 0.04

    /** The WCAG floor for a graphic. By APCA it is at least 61 on every hue, and 45 is enough for one. */
    internal const val contrast = 3.0

    /** The lightness of the tiles for a logo in its own colors, the lightest first. */
    private val grounds = listOf(0.37, 0.34, 0.31, 0.28)

    /** Their chroma for each step of lightness. With one share of it, a darker tile looks as rich. */
    private const val groundRichness = 0.284

    /** How much harder to read than on the darkest one the logo may be, and how much of it may be in words that are lost. */
    private const val readingLoss = 0.05
    private const val lostWords = 0.03
    private const val borderShare = 0.6
    private const val darkInkShare = 0.35
    private const val hiddenShare = 0.1
    private const val looseLightShare = 0.4
    private const val mergedShare = 0.04
    private const val lostShare = 0.006
    private const val seamShare = 0.2

    /** Blurred logos start at 0.88, and the most that glows and shines on sharp ones have is 0.17. */
    private const val blurredAbove = 0.5

    /** The hues that turn to olive and mustard in the dark: gold, yellow and lime. */
    private const val oliveFrom = 65.0
    private const val oliveBelow = 131.0

    /** Yellow, and the hue of gold for a dark tile of it. */
    private const val yellowFrom = 88.0
    private const val yellowBelow = 118.0

    // MARK: Routes

    /**
     * Measures a premultiplied RGBA8 logo, the byte order
     * `Bitmap.copyPixelsToBuffer` gives for `ARGB_8888`. Null for an empty
     * buffer, and for a logo with nothing to see.
     */
    fun make(rgba: ByteArray, width: Int, height: Int): LogoTile? {
      if (width <= 0 || height <= 0 || rgba.size < width * height * 4) return null
      val canvas = LogoCanvas.premultiplied(rgba, width, height)
      if (canvas.clear.toDouble() / canvas.count.toDouble() >= opaqueBelow) {
        canvas.dropShadow()
        return withAccent(compose(canvas, isCut = false), canvas)
      }
      val border = canvas.border()?.takeIf { it.share >= borderShare }?.color
      if (border == null || !isPaper(border)) return withAccent(filled(canvas, border), canvas)
      // black or one color on a white sheet is a logo without its transparency.
      canvas.cutPaper()
      return withAccent(compose(canvas, isCut = true) ?: canvas.ink()?.let { drawn(Route.paper, paper.packed, canvas, it) }, canvas)
    }

    /** A white or gray tile says nothing about the channel, so the guide needs the logo's own color. */
    private fun withAccent(tile: LogoTile?, canvas: LogoCanvas): LogoTile? {
      if (tile == null || tile.accent != null || tile.color != null && LogoColor.of(tile.color.packed).chroma >= grayBelow) return tile
      return tile.copy(accent = mainColor(LogoTally(canvas))?.let(::unpack))
    }

    /** A logo that fills its canvas. */
    private fun filled(source: LogoCanvas, border: Int?): LogoTile? {
      val canvas = source.copy()
      val flat = canvas.flatten(border)
      // what is left of its own background would show as a box on the tile.
      if (flat == null || canvas.seam(flat) >= seamShare) {
        source.picture(border)?.let { return drawn(Route.picture, null, it, WordmarkBounds.full) }
      }
      val color = flat ?: border
      if (color == null) {
        val tally = LogoTally(source)
        val brand = bannerColor(tally)
        val tile = original(Route.plain, brand?.let { ground(it, tally) }, source, source.ink() ?: WordmarkBounds.full)
        return tile.copy(accent = brand?.let(::unpack), isCard = true)
      }
      if (highOf(color) >= 0x20) return canvas.ink(filled = true)?.let { drawn(Route.border, color, canvas, it) }
      // Move the black edge and its glow together so the edge meets the tile.
      val tally = LogoTally(canvas)
      val brand = bannerColor(tally)
      val background = brand?.let { ground(it, tally) } ?: base.packed
      canvas.lift(color, background)
      return canvas.ink(filled = true)?.let { drawn(Route.border, background, canvas, it) }?.copy(accent = brand?.let(::unpack))
    }

    /** A filled card or a banner on black can still have one strong brand color. */
    private fun bannerColor(tally: LogoTally): Int? {
      if (tally.accent < 0 || tally.colored < tally.opaque * colorfulAbove || tally.likeAccent < tally.colored * accentShareBelow) return null
      return tally.accent
    }

    /**
     * A logo on clear space. An `isCut` logo had a white sheet behind it, and
     * null means that it needs that sheet.
     */
    private fun compose(source: LogoCanvas, isCut: Boolean): LogoTile? {
      val tally = LogoTally(source)
      val bounds = tally.ink ?: return null
      val opaque = tally.opaque.toDouble()
      val hasColor = tally.colored.toDouble() >= opaque * colorfulAbove
      // several colors on a white sheet were chosen for white.
      fun natural(): LogoTile? = if (isCut && hasColor) null else own(source, tally, bounds, isCut)

      // a yellow logo with a pink corner is not one color, though its average says so.
      if (tally.colored >= 20 &&
        (tally.spread > manyHuesAbove || tally.likeAccent.toDouble() < tally.colored.toDouble() * accentShareBelow)
      ) {
        return natural()
      }
      // a blur in one flat color is a smudge.
      if (hasColor && source.faded().toDouble() >= opaque * blurredAbove) return natural()

      var ground = base.packed
      var mark = white.packed
      if (hasColor && tally.accent >= 0) {
        ground = ground(tally.accent)
        mark = mark(tally.accent)
      } else if (tally.dark.toDouble() < opaque * darkInkShare) {
        val result = natural() ?: return null
        // no dark or gray parts either: those would sink into a colored tile.
        return result.copy(
          isWhite = result.route == Route.plain && tally.dark.toDouble() < opaque * 0.05 && tally.dim.toDouble() < opaque * 0.1,
        )
      }

      val canvas = source.copy()
      val holes = canvas.fillHoles(tally.bits, ground, mark)
      // white lettering already reads on the dark tile, and one small colored
      // sign beside it is not the channel's color. and parts that touch must
      // not become one.
      if (holes.loose.toDouble() >= opaque * looseLightShare || holes.merged.toDouble() >= holes.ends.toDouble() * mergedShare ||
        holes.lost.toDouble() >= opaque * lostShare * (if (hasColor) 1 else 5)
      ) {
        return natural()
      }
      canvas.paintMark(mark, tally.bits, withLight = mark == black.packed)
      return drawn(if (hasColor) Route.redrawn else Route.whitened, if (hasColor) ground else null, canvas, bounds).copy(
        isLostOnDark = !hasColor && !isCut,
        // painted holes have the neutral tile's color, so only a logo without them can move.
        isWhite = !hasColor && holes.painted == 0,
      )
    }

    /** A logo in its own colors, on the tile that hides less of it. Null when a cut logo needs its white sheet. */
    private fun own(source: LogoCanvas, tally: LogoTally, bounds: WordmarkBounds, isCut: Boolean): LogoTile? {
      val parts = LogoParts(source, tally)
      var hiddenOnDark = 0
      var hiddenOnPaper = 0
      var total = 0
      var hasDarkLettering = false
      var hasPaleLettering = false
      for (part in 0 until parts.count) {
        val rows = parts.rows[part]
        if (rows == 0) continue
        total += rows
        if (parts.isPale(part)) {
          // white lettering can turn black on paper, but its owner drew it for a dark page.
          hiddenOnPaper += rows
          if (parts.isPaleLettering(part)) hasPaleLettering = true
        }
        if (parts.isFaint(part)) if (parts.isDarkLettering(part)) hasDarkLettering = true else hiddenOnDark += rows
      }
      if (hiddenOnDark.toDouble() > total.toDouble() * hiddenShare && hiddenOnPaper < hiddenOnDark) {
        if (isCut) return null
        if (!hasPaleLettering) return original(Route.paper, paper.packed, source, bounds).copy(isLostOnDark = true)
        val canvas = source.copy()
        parts.swap(canvas, black.packed) { parts.isPaleLettering(it) }
        return drawn(Route.paper, paper.packed, canvas, bounds).copy(isLostOnDark = true)
      }
      val tint = mainColor(tally)?.let { ground(it, tally, parts) }
      val isDim = parts.lost(tint ?: base.packed) > 0
      if (!isDim && !hasDarkLettering && !isCut) return original(Route.plain, tint, source, bounds)
      val canvas = if (isDim || hasDarkLettering) source.copy() else source
      // black lettering turns white beside a colored sign, as brands do it themselves on black.
      if (hasDarkLettering) parts.swap(canvas, base.packed) { parts.isDarkLettering(it) }
      if (isDim) parts.lift(canvas, tint ?: base.packed)
      return drawn(Route.plain, tint, canvas, bounds).copy(isLostOnDark = hasDarkLettering && !isCut)
    }

    /** The color for the tile or the guide. A rainbow has none, and a small colored dot is not the brand. */
    private fun mainColor(tally: LogoTally): Int? =
      tally.main.takeIf { it >= 0 && tally.colored >= tally.opaque * colorfulAbove }

    private fun original(route: Route, color: Int?, canvas: LogoCanvas, ink: WordmarkBounds) =
      LogoTile(route = route, color = color?.let(::unpack), width = canvas.width, height = canvas.height, ink = ink)

    private fun drawn(route: Route, color: Int?, canvas: LogoCanvas, ink: WordmarkBounds) =
      original(route, color, canvas, ink).copy(pixels = canvas.premultiplied())

    private fun unpack(color: Int): RGB = RGB(redOf(color), greenOf(color), blueOf(color))

    // MARK: Tile colors

    /**
     * The tile and the ink for a logo of one color. White reads on most, after
     * a little darkening. Yellow and gold would turn to olive and mustard, so
     * they stay as they are and carry black, as their owners draw them.
     */
    internal fun tile(accent: RGB): Pair<RGB, RGB> = unpack(ground(accent.packed)) to unpack(mark(accent.packed))

    private fun isOlive(accent: Int): Boolean {
      val hue = LogoColor.of(accent).hue
      return hue >= oliveFrom && hue < oliveBelow && LogoColor.whiteContrast(accent) < 4
    }

    private fun ground(accent: Int): Int {
      val against = LogoColor.whiteContrast(accent)
      // the shade of a gold gradient is olive on its own, so it goes back up to gold.
      if (isOlive(accent)) return if (against < contrast) accent else LogoColor.of(accent).movedToWhiteContrast(2.4).rgb
      return if (against >= contrast || against < 1.8) accent else LogoColor.of(accent).movedToWhiteContrast(contrast).rgb
    }

    private fun mark(accent: Int): Int = (if (isOlive(accent) || LogoColor.whiteContrast(accent) < 1.8) black else white).packed

    /** The tile for a logo that keeps its own colors: its hue, as light and as rich as the logo still reads on. */
    private fun ground(brand: Int, tally: LogoTally, parts: LogoParts? = null): Int {
      val color = LogoColor.of(brand)
      // no richer than the logo itself, or a dusty beige would sit on orange.
      val shades = grounds.map { LogoColor(it, min(it * groundRichness, color.chroma * 0.8), tileHue(color)).rgb }
      val darkest = shades.last()
      val least = tally.reads(darkest, contrast) - readingLoss
      return shades.firstOrNull {
        // a small word counts for little beside a large sign, so the parts are read one by one too.
        tally.reads(it, contrast) >= least && (parts?.lost(it) ?: 0) <= tally.opaque * lostWords
      } ?: darkest
    }

    /** A dark or a pale yellow is olive to the eye, and nobody's logo is. Gold is the yellow of the dark. */
    private fun tileHue(brand: LogoColor): Double = if (brand.hue >= yellowFrom && brand.hue < yellowBelow) yellowFrom else brand.hue
  }
}
