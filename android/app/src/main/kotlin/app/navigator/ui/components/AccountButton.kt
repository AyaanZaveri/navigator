package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.GeneratedAvatar
import app.navigator.core.AccountProfile
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.core.Route
import app.navigator.platform.LocalHaptics
import kotlinx.coroutines.delay
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

// parity: account.avatar-button
/**
 * The round account button: the signed-in user's Jellyfin profile picture,
 * else the first letter of their name on a neutral fill, and the user icon
 * when signed out. A tap opens Settings on the current tab's stack.
 *
 * It draws a 40dp circle inside a 48dp touch target, as Back does. Over
 * artwork ([overArtwork], the Home hero) it takes the title page's dark
 * glass tint with white glyphs; on a page background it uses the secondary
 * fill.
 */
@Composable
fun AccountButton(
  modifier: Modifier = Modifier,
  overArtwork: Boolean = false,
  blur: BlurTarget? = null,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val inspection = LocalInspectionMode.current
  val router = if (inspection) null else LocalAppRouter.current
  val interaction = remember { MutableInteractionSource() }
  val glass = blur != null && blurAvailable
  val fill = if (overArtwork) controlFill(collapsed = false, glass = glass) else if (glass) palette.secondary.copy(alpha = 0.6f) else palette.secondary
  val label = stringResource(R.string.account_button_label)
  val account = rememberAccount()
  Box(
    modifier
      .size(ControlMetrics.minHeight)
      .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
        haptics.play(HapticFeedback.selection)
        router?.open(Route.Settings)
      }
      .semantics {
        contentDescription = label
        account.profile?.name?.let { stateDescription = it }
      }
      .testTag("account-button"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(ControlMetrics.compactHeight)
        .controlMaterial(CircleShape, blur, fill, palette.background)
        .indicationFrom(interaction, if (overArtwork) Color.White else palette.foreground),
      contentAlignment = Alignment.Center,
    ) {
      AccountAvatarContent(
        account = account,
        size = ControlMetrics.compactHeight,
        tint = if (overArtwork) Color.White else palette.foreground,
      )
    }
  }
}

/**
 * The avatar without a button, filling a circle of [size]. Settings draws it
 * beside the account name.
 */
@Composable
fun AccountAvatarView(size: Dp, modifier: Modifier = Modifier) {
  val palette = NavigatorTheme.palette
  Box(
    modifier
      .size(size)
      .background(palette.secondary, CircleShape),
    contentAlignment = Alignment.Center,
  ) {
    AccountAvatarContent(account = rememberAccount(), size = size, tint = palette.foreground)
  }
}

/**
 * What an account looks like: the user icon when signed out, else a picture
 * over a drawn avatar. The drawn avatar is a gradient picked from the user ID
 * with the first letter of the name in white, or the user icon when the name
 * has no usable letter ([GeneratedAvatar]). It shows while the picture loads and
 * stays if the picture fails, but not behind a picture that has loaded, since
 * a logo with a clear background would show it through.
 */
@Composable
private fun AccountAvatarContent(account: AccountState, size: Dp, tint: Color) {
  if (!account.signedIn) {
    LucideIcon(Lucide.user, size = ControlMetrics.iconSize * size.value / 40f, tint = tint)
    return
  }
  var pictureShown by remember(account.pictureURL) { mutableStateOf(false) }
  if (!pictureShown) {
    DrawnAvatar(userID = account.userID, name = account.profile?.name ?: account.userName, size = size)
  }
  if (account.pictureURL != null) {
    ArtworkImage(
      sources = listOf(account.pictureURL),
      modifier = Modifier.size(size),
      placeholder = Color.Transparent,
      symbol = false,
      // no image outline: the avatar sits beside the view options button, which has no ring.
      outline = false,
      shape = CircleShape,
      identity = account.pictureURL,
      onDisplay = { pictureShown = it != null },
    )
  }
}

/** The locally drawn avatar: no request, so no name leaves the device. */
@Composable
private fun DrawnAvatar(userID: String, name: String, size: Dp) {
  val colors = remember(userID) { GeneratedAvatar.colors(userID) }
  val initial = remember(name) { GeneratedAvatar.initial(of = name) }
  Box(
    Modifier
      .size(size)
      .background(
        // top leading to bottom trailing: an infinite end point reaches the far corner.
        Brush.linearGradient(listOf(hex(colors.top), hex(colors.bottom)), start = Offset.Zero, end = Offset.Infinite),
        CircleShape,
      ),
    contentAlignment = Alignment.Center,
  ) {
    if (initial != null) {
      Text(
        initial,
        style = TypeRole.control.style.copy(fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.SemiBold),
        color = Color.White,
        maxLines = 1,
      )
    } else {
      LucideIcon(Lucide.user, size = ControlMetrics.iconSize * size.value / 40f, tint = Color.White)
    }
  }
}

private fun hex(color: Int): Color = Color(color.toLong() or 0xFF000000L)

/** What the avatar draws, read from the model. */
private data class AccountState(
  val signedIn: Boolean,
  val userID: String,
  val profile: AccountProfile?,
  val userName: String,
  val pictureURL: String?,
)

@Composable
private fun rememberAccount(): AccountState {
  if (LocalInspectionMode.current) return AccountState(signedIn = false, userID = "", profile = null, userName = "", pictureURL = null)
  val model = LocalAppContainer.current.appModel
  val service by model.service.collectAsStateWithLifecycle()
  val profile by model.account.collectAsStateWithLifecycle()
  // one fetch per sign in; the model keeps what it has. a failed fetch tries twice more, a few seconds apart,
  // so a slow first request on a bad network does not leave the letter until the next launch.
  LaunchedEffect(service) {
    for (wait in listOf(0L, 3_000L, 9_000L)) {
      delay(wait)
      model.loadAccount()
      if (model.account.value != null) break
    }
  }
  val density = LocalDensity.current.density
  val current = service ?: return AccountState(signedIn = false, userID = "", profile = null, userName = "", pictureURL = null)
  val shown = profile?.takeIf { it.userID == current.session.userID }
  // a request wide enough for a 48dp circle on this screen, in one of a few steps so the url repeats.
  val width = if (density >= 3f) 192 else 128
  return AccountState(
    signedIn = true,
    userID = current.session.userID,
    profile = shown,
    userName = current.session.userName,
    pictureURL = shown?.let { current.userImageURL(it.imageTag, maxWidth = width) },
  )
}

@Preview
@Composable
private fun AccountButtonPreview() {
  NavigatorTheme(darkTheme = true) {
    Row(
      Modifier
        .background(Color(0xFF6B7A8F))
        .padding(Spacing.l),
    ) {
      AccountButton(overArtwork = true)
      AccountButton()
    }
  }
}
