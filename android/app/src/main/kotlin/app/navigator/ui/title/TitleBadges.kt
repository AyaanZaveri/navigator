package app.navigator.ui.title

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.SVGPath
import app.navigator.ui.components.glassRim
import app.navigator.ui.components.DetailChip
import app.navigator.ui.components.FlowLayout
import app.navigator.ui.components.toComposePath
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.min

// parity: title.networks
/**
 * The title facts under the wordmark (`title-metadata-badges.tsx`), ported
 * from `TitleFacts` in `TitleBadges.swift`: the release, the season count
 * or runtime, the IMDb and Rotten Tomatoes scores and the age rating, as
 * wrapping chips. [TitleBadges.of] picks them.
 */
@Composable
internal fun TitleFacts(badges: List<TitleBadge>, centered: Boolean, modifier: Modifier = Modifier) {
  if (badges.isEmpty()) return
  FlowLayout(
    modifier = modifier.semantics { testTag = "title-facts" },
    spacing = Spacing.s,
    alignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
  ) {
    for (badge in badges) {
      when (badge) {
        is TitleBadge.Release -> DetailChip(badge.text)
        is TitleBadge.Seasons -> DetailChip(badge.text)
        is TitleBadge.Runtime -> DetailChip(badge.text, Modifier.clearAndSetSemantics { contentDescription = badge.spoken })
        is TitleBadge.IMDb -> IMDbChip(badge.rating)
        is TitleBadge.RottenTomatoes -> TomatometerChip(badge.score)
        is TitleBadge.Certification -> {
          val spoken = stringResource(R.string.title_age_rating_spoken, badge.rating)
          DetailChip(badge.rating, Modifier.clearAndSetSemantics { contentDescription = spoken })
        }
      }
    }
  }
}

/** The chip surface the facts share (`detailChip` in Swift), for chips with a mark before the text. */
@Composable
private fun FactChip(spoken: String, leading: Dp = Spacing.s, content: @Composable RowScope.() -> Unit) {
  val palette = NavigatorTheme.palette
  Row(
    Modifier
      .defaultMinSize(minHeight = ControlMetrics.chipHeight)
      .background(palette.secondary, CircleShape)
      .glassRim(CircleShape)
      .padding(start = leading, end = Spacing.s, top = Spacing.xxs, bottom = Spacing.xxs)
      .clearAndSetSemantics { contentDescription = spoken },
    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
  )
}

/** The IMDb wordmark and score. */
@Composable
internal fun IMDbChip(rating: String) {
  val palette = NavigatorTheme.palette
  FactChip(spoken = stringResource(R.string.title_imdb_spoken, rating), leading = Spacing.xs) {
    // 36 by 16 holds the 2.47:1 mark at the chip text's cap height.
    Box(Modifier.size(width = 36.dp, height = 16.dp), contentAlignment = Alignment.Center) {
      IMDbWordmark(
        color = if (palette.isDark) Color(0xFFF5C518) else Color(0xFF161616),
        modifier = Modifier.size(width = (10.5f * 2.47f).dp, height = 10.5.dp),
      )
    }
    Text(rating, style = TypeRole.chip.style.copy(fontFeatureSettings = "tnum"), color = palette.secondaryForeground, maxLines = 1)
  }
}

/** The IMDb wordmark, from the same vector as mobile's `imdb-wordmark.tsx`. */
@Composable
internal fun IMDbWordmark(color: Color, modifier: Modifier = Modifier) {
  Box(
    modifier.drawWithCache {
      val box = IMDB_VIEW_BOX
      val scale = min(size.width / box.width, size.height / box.height)
      onDrawBehind {
        translate(size.width / 2 - box.centerX * scale, size.height / 2 - box.centerY * scale) {
          scale(scale, pivot = Offset.Zero) { drawPath(imdbPath, color) }
        }
      }
    },
  )
}

/** The Tomatometer splat or tomato and the critics' score. */
@Composable
internal fun TomatometerChip(score: Int) {
  FactChip(spoken = stringResource(R.string.title_rotten_tomatoes_spoken, score)) {
    TomatometerMark(fresh = score >= 60, modifier = Modifier.size(14.dp))
    Text(
      stringResource(R.string.title_percent, score),
      style = TypeRole.chip.style.copy(fontFeatureSettings = "tnum"),
      color = NavigatorTheme.palette.secondaryForeground,
      maxLines = 1,
    )
  }
}

/** The fresh tomato or the rotten splat, drawn from the Swift asset catalog's vectors. */
@Composable
private fun TomatometerMark(fresh: Boolean, modifier: Modifier = Modifier) {
  Box(
    modifier.drawWithCache {
      // both marks sit on an 80 by 80 canvas.
      val scale = min(size.width, size.height) / 80f
      onDrawBehind {
        scale(scale, pivot = Offset.Zero) {
          if (fresh) {
            translate(1.327801f, 16.26556f) { drawPath(freshTomato, Color(0xFFFA320A)) }
            translate(1.327801f, 0f) { drawPath(freshLeaf, Color(0xFF00912D)) }
          } else {
            translate(0f, 1.22807f) { drawPath(rottenSplat, Color(0xFF0AC855)) }
          }
        }
      }
    },
  )
}

private data class ViewBox(val x: Float, val y: Float, val width: Float, val height: Float) {
  val centerX: Float get() = x + width / 2
  val centerY: Float get() = y + height / 2
}

private val IMDB_VIEW_BOX = ViewBox(125f, 110f, 665f, 285f)

// parsed once; compose paths are only drawn, never changed.
private val imdbPath: Path by lazy {
  SVGPath.parse(
    "M197,122.7v255.4h-66.2V122.7h66.2ZM338.4,122.7l-15.3,119.4-9.4-64.9c-2.8-20.8-5.4-39-8-54.5h-85.9v255.4h58.1l.3-168.6,24.4,168.6h41.4l23.3-172.3v172.3h58.1V122.7h-86.7ZM447.7,378.1V122.7h49.4c32.1,0,50.6,1.5,61.9,4.5,11.3,3,19.9,7.8,25.7,14.5,6,6.7,9.7,14.2,11.1,22.4,1.4,8.3,2.4,24.5,2.4,48.7v89.6c0,22.9-1.2,38.3-3.5,45.9-2.1,7.7-5.9,13.7-11.3,18.1-5.3,4.5-12,7.4-19.8,9.2-7.9,1.7-19.8,2.6-35.7,2.6h-80.4ZM513.9,166.4v167.6c9.5,0,15.4-1.9,17.6-5.7,2.2-3.8,3.4-14.2,3.4-31.3v-98.9c0-11.5-.4-18.9-1.1-22.2-.7-3.3-2.5-5.7-5.1-7.2-2.6-1.6-7.6-2.3-14.7-2.3ZM684.7,122.7v83.1c5.3-6.1,11.3-10.6,17.7-13.6,6.6-3.1,16.3-4.6,23.9-4.6s16.4,1.4,22.9,4.1c6.4,2.7,11.3,6.6,14.7,11.5,3.3,5,5.4,9.8,6.1,14.5.7,4.7,1,14.7,1,30.2v71.7c0,15.2-1,26.6-3.1,34.2-2,7.4-6.8,14-14.5,19.4-7.6,5.6-16.7,8.3-27.1,8.3s-17.2-1.6-23.8-4.8c-6.6-3.4-12.5-8.2-17.8-14.7l-4.2,16.2h-59.7V122.7h63.9ZM707.1,250.7c0-10.8-.7-17.8-2.1-21.2-1.4-3.2-6.8-5-10.9-5s-6.4,1.5-7.7,4.3c-1.1,3-1.7,10.2-1.7,21.8v67.5c0,11.3.7,18.4,2,21.5,1.4,3.2,4,4.7,7.9,4.7s9.4-1.6,10.7-4.8c1.2-3.2,1.9-11.1,1.9-23.4v-65.5Z",
  ).toComposePath()
}

private val freshTomato: Path by lazy {
  SVGPath.parse(
    "M77.0137759,27.0426556 C76.2423237,14.6741909 69.9521992,5.42041494 60.4876349,0.246970954 C60.5414108,0.548381743 60.273195,0.925145228 59.9678008,0.791701245 C53.7772614,-1.91634855 43.2753527,6.84780083 35.9365975,2.25825726 C35.9917012,3.90539419 35.6700415,11.940249 24.3515353,12.4063071 C24.0843154,12.4172614 23.9372614,12.1443983 24.1062241,11.9512033 C25.619917,10.2247303 27.1482158,5.85360996 24.9507054,3.5233195 C20.2446473,7.74041494 17.5117012,9.32746888 8.48829876,7.23319502 C2.71103734,13.2740249 -0.562655602,21.5419087 0.08,31.8413278 C1.39120332,52.86639 21.0848133,64.8846473 40.9165145,63.6471369 C60.746888,62.4106224 78.3253112,48.0677178 77.0137759,27.0426556",
  ).toComposePath(PathFillType.EvenOdd)
}

private val freshLeaf: Path by lazy {
  SVGPath.parse(
    "M40.8717012,11.4648963 C44.946722,10.49361 56.6678838,11.3702905 60.4232365,16.3518672 C60.6486307,16.6506224 60.3312863,17.2159336 59.9678008,17.0572614 C53.7772614,14.3492116 43.2753527,23.113361 35.9365975,18.5238174 C35.9917012,20.1709544 35.6700415,28.2058091 24.3515353,28.6718672 C24.0843154,28.6828216 23.9372614,28.4099585 24.1062241,28.2167635 C25.619917,26.4902905 27.1478838,22.1191701 24.9507054,19.7888797 C19.8243983,24.3827386 17.0453112,25.8589212 5.91900415,22.8514523 C5.55485477,22.753195 5.67900415,22.1679668 6.06639004,22.020249 C8.16929461,21.2165975 12.933444,17.6965975 17.4406639,16.1450622 C18.2987552,15.8499585 19.1541909,15.6209129 19.9890456,15.4878008 C15.02639,15.0443154 12.7893776,14.3541909 9.63286307,14.8302075 C9.28697095,14.8823237 9.05195021,14.479668 9.26639004,14.2034855 C13.5193361,8.7253112 21.3540249,7.07087137 26.1878838,9.98107884 C23.2082988,6.28912863 20.8743568,3.34473029 20.8743568,3.34473029 L26.4046473,0.203485477 C26.4046473,0.203485477 28.6894606,5.30821577 30.3518672,9.02340249 C34.4657261,2.94506224 42.119834,2.38406639 45.3536929,6.69676349 C45.5455602,6.95302905 45.3450622,7.31751037 45.0247303,7.30987552 C42.3926971,7.24580913 40.9434025,9.63983402 40.833527,11.4605809 L40.8717012,11.4648963",
  ).toComposePath(PathFillType.EvenOdd)
}

private val rottenSplat: Path by lazy {
  SVGPath.parse(
    "M71.4638596,70.225614 C56.3459649,71.0192982 53.2568421,53.7203509 47.325614,53.8435088 C44.7982456,53.8964912 42.8063158,56.5389474 43.6810526,59.6185965 C44.1621053,61.3115789 45.4964912,63.794386 46.337193,65.3350877 C49.302807,70.7719298 44.9185965,76.9245614 39.7880702,77.4449123 C31.2621053,78.3098246 27.705614,73.3638596 27.925614,68.3007018 C28.1729825,62.6168421 32.9922807,56.8091228 28.0494737,54.3378947 C22.8694737,51.7480702 18.6585965,61.8754386 13.7017544,64.1357895 C9.2154386,66.1817544 2.9877193,64.5954386 0.773684211,59.6136842 C-0.781403509,56.1129825 -0.498596491,49.3722807 6.42526316,46.8003509 C10.7501754,45.1940351 20.3880702,48.9010526 20.8824561,44.205614 C21.4522807,38.7929825 10.7575439,38.3364912 7.53754386,37.0385965 C1.84,34.7424561 -1.52280702,29.8291228 1.11192982,24.5582456 C3.08877193,20.6045614 8.90526316,18.9957895 13.3449123,20.7277193 C18.6635088,22.8024561 19.517193,28.3189474 22.2421053,30.6129825 C24.5894737,32.5901754 27.8021053,32.8375439 29.9031579,31.4782456 C31.4526316,30.4754386 31.9684211,28.2729825 31.3838596,26.2610526 C30.6084211,23.5901754 28.5505263,21.9235088 26.542807,20.2905263 C22.9698246,17.3859649 17.925614,14.8884211 20.9768421,6.96035088 C23.4778947,0.463157895 30.8133333,0.229122807 30.8133333,0.229122807 C33.7277193,-0.0985964912 36.3375439,0.781403509 38.4642105,2.68140351 C41.3073684,5.22140351 41.8610526,8.61649123 41.3852632,12.2385965 C40.9505263,15.5449123 39.7803509,18.4407018 39.1701754,21.7164912 C38.4621053,25.5196491 40.4947368,29.3519298 44.3603509,29.5010526 C49.4449123,29.6975439 50.9694737,25.7894737 51.5915789,23.3122807 C52.5024561,19.6877193 53.6978947,16.322807 57.0617544,14.2035088 C61.8894737,11.1617544 68.5954386,11.8284211 71.7066667,17.674386 C74.1677193,22.3 73.3775439,28.6677193 69.6024561,32.1449123 C67.9087719,33.7045614 65.8722807,34.254386 63.6694737,34.2698246 C60.5105263,34.2922807 57.3529825,34.2147368 54.4207018,35.6929825 C52.4245614,36.6989474 51.5547368,38.3382456 51.5550877,40.5354386 C51.5550877,42.6768421 52.6698246,44.0754386 54.4761404,44.985614 C57.8782456,46.7003509 61.6336842,47.0508772 65.3087719,47.694386 C70.6382456,48.6277193 75.3242105,50.5049123 78.3326316,55.4505263 C78.3596491,55.4940351 78.3859649,55.5378947 78.4115789,55.5821053 C81.8666667,61.4375439 78.2533333,69.8687719 71.4638596,70.225614",
  ).toComposePath(PathFillType.EvenOdd)
}

@Preview
@Composable
private fun TitleFactsPreview() {
  NavigatorTheme(darkTheme = true) {
    Column(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      TitleFacts(
        badges = listOf(
          TitleBadge.Release("2024"),
          TitleBadge.Runtime("2h 12m", "2 hours 12 minutes"),
          TitleBadge.IMDb("8.1"),
          TitleBadge.RottenTomatoes(92),
          TitleBadge.Certification("PG-13"),
        ),
        centered = true,
      )
    }
  }
}

@Preview
@Composable
private fun TitleFactsLightPreview() {
  NavigatorTheme(darkTheme = false) {
    Column(Modifier.background(NavigatorTheme.palette.background).padding(Spacing.l)) {
      TitleFacts(
        badges = listOf(TitleBadge.Release("2019"), TitleBadge.Seasons("3 Seasons"), TitleBadge.IMDb("7.4"), TitleBadge.RottenTomatoes(41)),
        centered = false,
      )
    }
  }
}
