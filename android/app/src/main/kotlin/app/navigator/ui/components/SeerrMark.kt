package app.navigator.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import app.navigator.R

/**
 * The Seerr logo (MIT, the Seerr contributors), drawn from its vector
 * drawable with the two gradients it ships with. Decorative: the heading or
 * row beside it names Seerr.
 */
@Composable
fun SeerrMark(size: Dp, modifier: Modifier = Modifier) {
  Image(painterResource(R.drawable.seerr_mark), contentDescription = null, modifier = modifier.size(size))
}
