package app.navigator.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// parity: search.live-games
/**
 * The colors of a game's art: each side in the color of its team, with its
 * second color along the edge where the two meet, and the team's crest.
 */
// a crest is loaded from the web, as a channel's logo is. none is in the app or in its source: they belong to the teams, and both
// app stores name them as a reason to refuse an app. so a side without one shows its short code.
public data class MatchupTile(val leading: Half, val trailing: Half) {
  public data class Half(
    /** What a scoreboard calls the team: "LAL". */
    val code: String,
    val ground: LogoTile.RGB,
    /** The team's other color. */
    val trim: LogoTile.RGB,
    /** The color of the code. */
    val ink: LogoTile.RGB,
    /** Where the picture of its crest is, or of its flag. */
    val icon: String?,
    /** A flag is a full picture with corners, and not a sign on a clear ground. */
    val isFlag: Boolean,
    val portrait: TennisPortrait? = null,
  )

  /** Dark player colors in the same diagonal order as the tile, before any images load. */
  public val playerTints: List<LogoTile.RGB>
    get() = listOf(leading.ground, leading.trim, trailing.trim, trailing.ground).map { source ->
      val color = LogoColor.of(source.packed)
      rgb(color.copy(lightness = minOf(color.lightness, 0.285), chroma = minOf(color.chroma, 0.075)).rgb)
    }

  public companion object {
    public operator fun invoke(game: LiveGame): MatchupTile? = from(game) { TennisUpdates.bundled }

    // parity: search.tennis-flags
    /** Only the drawing uses the countries. Player names and game identity stay intact. */
    internal fun from(game: LiveGame, players: () -> TennisRoster?): MatchupTile? {
      val (one, other) = game.sides.takeIf { it.size == 2 } ?: return null
      if (one.team != null && other.team != null) return MatchupTile(one.team, other.team)
      val matchup = game.matchup ?: return null
      val sport = matchup.athleteSport
      if (one.team != null || other.team != null || (!matchup.tennisSingles && sport == null)) return null
      val roster = players() ?: return null
      val (first, second) = roster.pair(one.name, other.name, sport ?: matchup.tennisTour) ?: return null
      val left = roster.portraits[first.id]
      val right = roster.portraits[second.id]
      val photos = left != null && right != null && left.url != right.url
      fun side(player: TennisRoster.Player, name: String): SportsTeam? {
        SportsTeams.shared.country(player.country)?.let { return it }
        // A fighter may have a licensed photo without a confirmed country for sport.
        if (sport == null || !photos) return null
        val initials = name.split(' ').take(2).mapNotNull { it.firstOrNull() }.joinToString("").uppercase()
        return SportsTeam(player.id, "ATHLETE", initials, name, name, listOf(0x374151, 0x64748B), sport = null)
      }
      val tile = MatchupTile(side(first, one.name) ?: return null, side(second, other.name) ?: return null) ?: return null
      if (!photos) return tile
      return MatchupTile(tile.leading.copy(portrait = left), tile.trailing.copy(portrait = right))
    }

    internal operator fun invoke(one: SportsTeam, other: SportsTeam): MatchupTile? {
      if (one.colors.size < 2 || other.colors.size < 2) return null
      // red against red is one tile, so a side plays in its second color, as teams do on the field. the guest changes first.
      var best: MatchupTile? = null
      var most = -1.0
      for ((a, b) in listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)) {
        val kit = half(one, one.colors[a], trim = one.colors[1 - a])
        val against = half(other, other.colors[b], trim = other.colors[1 - b])
        val distance = kit.ground.distance(against.ground)
        if (distance > most) {
          best = MatchupTile(kit, against)
          most = distance
        }
        if (distance > 0.14) break
      }
      return best
    }

    private fun half(team: SportsTeam, color: Int, trim: Int): Half {
      // the channel tiles' own rule, so a yellow team has black letters here as a yellow logo has there.
      val (tile, ink) = LogoTile.tile(rgb(color))
      var ground = LogoColor.of(tile.packed)
      val second = LogoColor.of(trim)
      // a mid blue is too bright for a white crest, and a navy too dark to be a color. what has black letters stays: a darker gold is brown.
      if (ink == LogoTile.white) ground = ground.copy(lightness = ground.lightness.coerceIn(0.34, 0.57))
      // silver, or a gray second color is a white streak that takes the edge of a white crest.
      val edge = second.copy(lightness = second.lightness.coerceIn(0.37, if (second.chroma < 0.03) 0.74 else 0.88))
      return Half(team.code, rgb(ground.rgb), rgb(edge.rgb), ink, team.icon, isFlag = team.league == "INT")
    }

    internal fun rgb(color: Int): LogoTile.RGB = LogoTile.RGB(redOf(color), greenOf(color), blueOf(color))
  }
}

/**
 * The two teams' colors as they flow around each other, small and without
 * its grain, to be drawn larger. [isDark] is what is around it. Beside white,
 * the same colors look far heavier, so they have less shadow there.
 */
// a formula and not a picture, so it is there before anything is loaded, for every pair of teams and in both apps.
public class MatchupGround(tile: MatchupTile, shape: Shape, isDark: Boolean) {
  public enum class Shape {
    /** 16:9, for a row and beside a title. */
    Tile,

    /** The top of a sheet. It is clear at the bottom, and half clear at the top. */
    Sheet,
  }

  public val width: Int = 160
  public val height: Int = if (shape == Shape.Tile) 90 else 110

  /** Colors with their alpha, as a bitmap takes them, row by row. */
  public val pixels: IntArray = IntArray(width * height)

  init {
    val one = Colors(tile.leading, isDark)
    val other = Colors(tile.trailing, isDark)
    for (y in 0 until height) {
      val down = (y + 0.5) / height
      // a sheet is taller, so its colors keep the slope that they have in a row.
      val v = if (shape == Shape.Tile) down else (down - 0.475) * 1.42 + 0.5
      val alpha = if (shape == Shape.Tile) 255 else (sheetAlpha(down, isDark) * 255).roundToInt()
      for (x in 0 until width) {
        val u = (x + 0.5) / width
        val edge = 0.055 + 0.095 * abs(v - 0.5)
        val share = step(-edge, edge, u - 0.5 + 0.48 * (v - 0.5) + 0.04 * sin(7 * v - 0.5))
        // the second side is the first one turned around, so the pair looks the same from both ends.
        if (share < 1) one.go(u, v)
        if (share > 0) other.go(1 - u, 1 - v)
        var color = alpha
        for (part in 0..2) {
          val mixed = if (share <= 0) one.part(part) else if (share >= 1) other.part(part) else mix(one.part(part), other.part(part), share)
          color = color shl 8 or mixed.roundToInt()
        }
        pixels[y * width + x] = color
      }
    }
  }

  /** The color at a place, in shares of the width and the height, without the sheet behind it. */
  public fun color(u: Double, v: Double): LogoTile.RGB =
    MatchupTile.rgb(pixels[(v * height).toInt().coerceIn(0, height - 1) * width + (u * width).toInt().coerceIn(0, width - 1)] and 0xFFFFFF)

  /** One side's colors: dark at the outer end, then the team's color, light, and the second color at its rim. */
  private class Colors(half: MatchupTile.Half, isDark: Boolean) {
    private val shade: DoubleArray
    private val ground: DoubleArray
    private val glow: DoubleArray
    private val trim: DoubleArray

    // how much of each there is at the last place. fields and not a result, or every pixel makes an object.
    private var wash = 0.0
    private var light = 0.0
    private var rim = 0.0

    init {
      val base = LogoColor.of(half.ground.packed).let { if (isDark) it else calm(it) }
      val isLight = base.lightness > 0.7
      // moved in lightness only. white light turns a red pink, and the colors have to stay the team's own.
      fun toned(change: Double, chroma: Double = 1.0) =
        parts(base.copy(lightness = (base.lightness + change).coerceIn(0.0, 0.97), chroma = base.chroma * chroma).rgb)
      ground = toned(0.0)
      glow = toned(if (isLight) 0.05 else 0.09)
      shade = if (!isDark) toned(-0.04) else if (isLight) toned(-0.1) else toned(-0.15, 0.77)
      trim = parts(if (isDark) half.trim.packed else calm(LogoColor.of(half.trim.packed)).rgb)
    }

    fun go(u: Double, v: Double) {
      val bend = v - 0.81 + 0.39 * u * u + 0.09 * sin(5 * u - 1.2)
      wash = step(0.45, 0.83, v + 0.8 * u)
      light = step(-0.37, -0.03, bend)
      rim = step(-0.11, 0.085, bend)
    }

    fun part(at: Int): Double = mix(mix(mix(shade[at], ground[at], wash), glow[at], light), trim[at], rim)

    private fun parts(color: Int) = doubleArrayOf(redOf(color).toDouble(), greenOf(color).toDouble(), blueOf(color).toDouble())
  }

  public companion object {
    /** How much lighter or darker a grain is, from -1 to 1. Small steps are the most common. */
    // a soft change over a whole sheet has visible steps without it.
    public fun grain(x: Int, y: Int): Double {
      var mixed = x * 374_761_393 + y * 668_265_263
      mixed = (mixed xor (mixed ushr 13)) * 1_274_126_177
      mixed = mixed xor (mixed ushr 16)
      return ((mixed and 0xFFFF) + (mixed ushr 16)) / 65535.0 - 1
    }

    /** The color for a white page: no color is dark, and none is so strong that it shouts. */
    private fun calm(color: LogoColor): LogoColor = color.copy(
      lightness = if (color.lightness < 0.7) 0.53 + max(0.0, color.lightness - 0.34) * 0.4 else color.lightness,
      // a navy that is only made lighter is gray, so it gets more of its blue. black stays gray.
      chroma = if (color.chroma > 0.04) 0.13 + (color.chroma - 0.13) * 0.75 else color.chroma,
    )

    /** How much of the color there is over the sheet. */
    private fun sheetAlpha(down: Double, isDark: Boolean): Double {
      // the sheet's title is black in light mode. the veil ends above the crests, or it takes the edge of a white one.
      val title = (if (isDark) 0.55 else 0.72) * step(0.35, 0.0, down)
      return (1 - max(step(0.615, 0.91, down), title)) * (1 - step(0.7, 0.9, down))
    }

    /** 0 at one end, 1 at the other, and slow at both. */
    private fun step(from: Double, to: Double, value: Double): Double {
      val share = ((value - from) / (to - from)).coerceIn(0.0, 1.0)
      return share * share * (3 - 2 * share)
    }

    private fun mix(one: Double, other: Double, share: Double): Double = one + (other - one) * share
  }
}

/** How far apart two colors look. [hueWeight] is how much the color itself counts beside how light it is. */
internal fun LogoTile.RGB.distance(other: LogoTile.RGB, hueWeight: Double = 1.0): Double {
  val a = LogoColor.of(packed)
  val b = LogoColor.of(other.packed)
  val light = a.lightness - b.lightness
  return sqrt(light * light + hueWeight * max(0.0, a.chroma * a.chroma + b.chroma * b.chroma - 2 * a.chroma * b.chroma * cos((a.hue - b.hue) * PI / 180)))
}

/** What a crest looks like at its edge, read once from its picture. The part that is drawn on is in shares of the width and the height. */
public class MatchupCrest private constructor(
  public val left: Double,
  public val top: Double,
  public val width: Double,
  public val height: Double,
  /** The colors where the crest ends, each with its share. */
  private val rim: List<Pair<LogoTile.RGB, Double>>,
) {
  /** Whether the crest needs a line around it on that color. */
  // a red crest on its team's red is only holes. with a thin white line it reads, and the ground keeps the team's color.
  // a red number on blue is far from it in color, but as dark, so the eye still does not find its edge.
  public fun needsLine(ground: LogoTile.RGB): Boolean = rim.sumOf { (color, share) -> if (color.distance(ground, hueWeight = 0.5) < 0.27) share else 0.0 } > 0.3

  public companion object {
    /** Whether the line is black there, and not white. */
    public fun isLight(ground: LogoTile.RGB): Boolean = LogoColor.of(ground.packed).lightness > 0.68

    /** [pixels] are colors with their alpha, as a bitmap gives them, row by row. Null for a picture with nothing on it. */
    public fun read(pixels: IntArray, width: Int, height: Int): MatchupCrest? {
      if (width < 3 || height < 3 || pixels.size < width * height) return null
      fun alpha(x: Int, y: Int) = if (x < 0 || y < 0 || x >= width || y >= height) 0 else pixels[y * width + x] ushr 24
      var minX = width
      var minY = height
      var maxX = -1
      var maxY = -1
      // red, green, blue and how many, for each of 512 colors.
      val tally = HashMap<Int, IntArray>()
      var total = 0
      // two pixels in: the last one is half clear, and its color is not the crest's own.
      val reach = max(1, width / 100) + 1
      for (y in 0 until height) {
        for (x in 0 until width) {
          if (alpha(x, y) <= 40) continue
          minX = minOf(minX, x)
          minY = minOf(minY, y)
          maxX = maxOf(maxX, x)
          maxY = maxOf(maxY, y)
          val isRim = alpha(x - reach, y) < 40 || alpha(x + reach, y) < 40 || alpha(x, y - reach) < 40 || alpha(x, y + reach) < 40
          if (alpha(x, y) <= 240 || !isRim) continue
          val color = pixels[y * width + x] and 0xFFFFFF
          val sum = tally.getOrPut((redOf(color) shr 5 shl 6) or (greenOf(color) shr 5 shl 3) or (blueOf(color) shr 5)) { IntArray(4) }
          sum[0] += redOf(color)
          sum[1] += greenOf(color)
          sum[2] += blueOf(color)
          sum[3]++
          total++
        }
      }
      if (maxX < minX || maxY < minY) return null
      return MatchupCrest(
        minX / width.toDouble(), minY / height.toDouble(), (maxX - minX + 1) / width.toDouble(), (maxY - minY + 1) / height.toDouble(),
        tally.values.map { LogoTile.RGB(it[0] / it[3], it[1] / it[3], it[2] / it[3]) to it[3] / total.toDouble() },
      )
    }
  }
}
