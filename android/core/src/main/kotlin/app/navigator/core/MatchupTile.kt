package app.navigator.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

// parity: search.live-games
/**
 * The colors of a game's art: each side in the color of its team, lit from
 * its outer corner and darker beside the other side, with the team's crest.
 */
// a crest is loaded from the web, as a channel's logo is. none is in the app or in its source: they belong to the teams, and both
// app stores name them as a reason to refuse an app. so a side without one shows its short code.
public data class MatchupTile(val leading: Half, val trailing: Half) {
  public data class Half(
    /** What a scoreboard calls the team: "LAL". */
    val code: String,
    val ground: LogoTile.RGB,
    /** The same color with light on it. */
    val glow: LogoTile.RGB,
    /** The same color in the shadow of the other side. */
    val shade: LogoTile.RGB,
    /** The color of the code. */
    val ink: LogoTile.RGB,
    /** Where the picture of its crest is, or of its flag. */
    val icon: String?,
    /** A flag is a full picture with corners, and not a sign on a clear ground. */
    val isFlag: Boolean,
  )

  public companion object {
    /** Null unless both sides are teams that the app knows. */
    public operator fun invoke(game: LiveGame): MatchupTile? {
      val (one, other) = game.sides.takeIf { it.size == 2 } ?: return null
      return MatchupTile(one.team ?: return null, other.team ?: return null)
    }

    internal operator fun invoke(one: SportsTeam, other: SportsTeam): MatchupTile? {
      if (one.colors.size < 2 || other.colors.size < 2) return null
      // red against red is one tile, so a side plays in its second color, as teams do on the field. the guest changes first.
      var best: MatchupTile? = null
      var most = -1.0
      for ((a, b) in listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)) {
        val kit = half(one, one.colors[a])
        val against = half(other, other.colors[b])
        val distance = kit.ground.distance(against.ground)
        if (distance > most) {
          best = MatchupTile(kit, against)
          most = distance
        }
        if (distance > 0.14) break
      }
      return best
    }

    private fun half(team: SportsTeam, color: Int): Half {
      // the channel tiles' own rule, so a yellow team has black letters here as a yellow logo has there.
      val (ground, ink) = LogoTile.tile(rgb(color))
      val base = LogoColor.of(ground.packed)
      // moved in lightness only. white light turns a red pink, and the colors have to stay as strong as the team's own.
      fun moved(by: Double) = rgb(base.copy(lightness = (base.lightness + by).coerceIn(0.0, 0.97)).rgb)
      val isLight = base.lightness > 0.7
      return Half(team.code, ground, moved(if (isLight) 0.06 else 0.1), moved(if (isLight) -0.13 else -0.11), ink, team.icon, isFlag = team.league == "INT")
    }

    internal fun rgb(color: Int): LogoTile.RGB = LogoTile.RGB(redOf(color), greenOf(color), blueOf(color))
  }
}

/** How far apart two colors look. */
internal fun LogoTile.RGB.distance(other: LogoTile.RGB): Double {
  val a = LogoColor.of(packed)
  val b = LogoColor.of(other.packed)
  val light = a.lightness - b.lightness
  return sqrt(light * light + max(0.0, a.chroma * a.chroma + b.chroma * b.chroma - 2 * a.chroma * b.chroma * cos((a.hue - b.hue) * PI / 180)))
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
  public fun needsLine(ground: LogoTile.RGB): Boolean = rim.sumOf { (color, share) -> if (color.distance(ground) < 0.2) share else 0.0 } > 0.3

  public companion object {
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
