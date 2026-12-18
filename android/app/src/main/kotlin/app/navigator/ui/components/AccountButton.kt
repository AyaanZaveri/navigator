package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import app.navigator.ui.ask.showsAskLauncher
import app.navigator.ui.ask.LocalAskNavigator
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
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
import app.navigator.ui.components.backdrop.Backdrop
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.FixedPalette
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
  glass: Backdrop? = null,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val inspection = LocalInspectionMode.current
  val router = if (inspection) null else LocalAppRouter.current
  val interaction = remember { MutableInteractionSource() }
  val frosted = blur != null && blurAvailable
  val fill = if (overArtwork) controlFill(collapsed = false, glass = frosted) else if (frosted) palette.secondary.copy(alpha = 0.6f) else palette.secondary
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
        .accountSurface(blur, fill, glass, overArtwork)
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

// parity: account.avatar-button
/**
 * The account button as the root screens show it: when Ask Navigator is on,
 * one capsule with Ask leading and the avatar trailing; else just the
 * [AccountButton]. Ask lives here, not in the tab bar: it is an action, not
 * a place, so the bottom bar keeps only the tabs, and Ask sits where the
 * account already is, on every root screen.
 *
 * The capsule is 40dp tall inside a 48dp touch height, as the lone avatar
 * was, so it lines up in the same place. It is two 40dp slots, as ios draws
 * two 44pt ones: the 20dp mark in the leading slot, and the 32dp avatar
 * inset 4dp in the trailing one, so its circle is concentric with the
 * capsule's end (16 + 4 = 20). The visible shape ends where the old 40dp
 * circle ended: 4dp of touch space trails it, and 4dp leads it, so a
 * button beside it (Library's view options) keeps the same 8dp gap two
 * round buttons have. Each half is its own button
 * and shows its press on a circle, with the same tint and glass rules as
 * [AccountButton].
 */
@Composable
fun AccountPill(
  modifier: Modifier = Modifier,
  overArtwork: Boolean = false,
  blur: BlurTarget? = null,
  glass: Backdrop? = null,
) {
  if (!showsAskLauncher()) {
    AccountButton(modifier, overArtwork, blur, glass)
    return
  }
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val ask = LocalAskNavigator.current
  val inspection = LocalInspectionMode.current
  val router = if (inspection) null else LocalAppRouter.current
  val askInteraction = remember { MutableInteractionSource() }
  val accountInteraction = remember { MutableInteractionSource() }
  val frosted = blur != null && blurAvailable
  val fill = if (overArtwork) controlFill(collapsed = false, glass = frosted) else if (frosted) palette.secondary.copy(alpha = 0.6f) else palette.secondary
  val tint = if (overArtwork) Color.White else palette.foreground
  val askLabel = stringResource(R.string.ask_navigator)
  val accountLabel = stringResource(R.string.account_button_label)
  val account = rememberAccount()
  val half = ControlMetrics.compactHeight
  val avatar = half - AvatarInset * 2
  Box(modifier.height(ControlMetrics.minHeight).width(half * 2 + AvatarInset * 2)) {
    // the capsule is drawn once behind both halves, so the glass is one piece
    Box(
      Modifier
        .align(Alignment.CenterStart)
        // the leading 4dp of touch space, as a lone round button has.
        .padding(start = AvatarInset)
        .size(width = half * 2, height = half)
        .accountSurface(blur, fill, glass, overArtwork),
    )
    Row {
      Box(
        Modifier
          // the target takes the leading 4dp too; the circle keeps its place in the capsule.
          .size(width = half + AvatarInset, height = ControlMetrics.minHeight)
          .clickable(interactionSource = askInteraction, indication = null, role = Role.Button) {
            // the swell and tick match the beam lighting up as the panel opens
            haptics.play(HapticFeedback.summon)
            ask?.open()
          }
          .semantics { contentDescription = askLabel }
          .testTag("ask-navigator"),
        contentAlignment = Alignment.CenterEnd,
      ) {
        Box(
          Modifier
            .size(half)
            // keyboard focus draws the ring on the visible circle
            .focusRing(askInteraction, CircleShape)
            .clip(CircleShape)
            .indicationFrom(askInteraction, tint),
          contentAlignment = Alignment.Center,
        ) {
          // 20dp, the icon size of the other bar controls
          NavigatorMark(size = 20.dp, color = tint)
        }
      }
      Box(
        // the target runs 4dp past the capsule's end, as the lone avatar's 48dp target did
        Modifier
          .size(width = half + AvatarInset, height = ControlMetrics.minHeight)
          .clickable(interactionSource = accountInteraction, indication = null, role = Role.Button) {
            haptics.play(HapticFeedback.selection)
            router?.open(Route.Settings)
          }
          .semantics {
            contentDescription = accountLabel
            account.profile?.name?.let { stateDescription = it }
          }
          .testTag("account-button"),
        contentAlignment = Alignment.CenterStart,
      ) {
        Box(
          Modifier
            // centered in its 40dp slot: 4dp from the capsule's top, bottom and end.
            .padding(start = AvatarInset)
            .size(avatar)
            .focusRing(accountInteraction, CircleShape)
            .clip(CircleShape)
            .indicationFrom(accountInteraction, tint),
          contentAlignment = Alignment.Center,
        ) {
          AccountAvatarContent(account = account, size = avatar, tint = tint)
        }
      }
    }
  }
}

/**
 * The account control's capsule. With liquid glass on and a [glass] page
 * recording (Home's hero), it is the tab bar's liquid glass: over artwork
 * under the title page's dark veil with white glyphs in both themes, so it
 * reads on any image, else under the theme veil. With glass on and no
 * recording (Library, Downloads, title pages), the pill sits on a plain page
 * or a frosted header, so it keeps its fill and gains the glass rim.
 */
@Composable
private fun Modifier.accountSurface(blur: BlurTarget?, fill: Color, glass: Backdrop?, overArtwork: Boolean): Modifier {
  val palette = NavigatorTheme.palette
  if (!rememberUsesLiquidGlass()) return controlMaterial(CircleShape, blur, fill, palette.background)
  if (glass != null) {
    // the full title page veil: at half strength the white mark fell to about 2.2:1 over a white sky; this keeps
    // about 4.8:1 over white.
    val veil = if (overArtwork) FixedPalette.detailControlTint else palette.tabBarGlassTint
    return liquidGlass(glass, CircleShape, tint = veil)
  }
  return controlMaterial(CircleShape, blur, fill, palette.background).liquidGlassRim(CircleShape)
}

/** The avatar's gap to the capsule's top, bottom and trailing end. */
private val AvatarInset = 4.dp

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

@Preview
@Composable
private fun AccountPillPreview() {
  NavigatorTheme(darkTheme = true) {
    Row(
      Modifier
        .background(Color(0xFF6B7A8F))
        .padding(Spacing.l),
    ) {
      AccountPill(overArtwork = true)
      AccountPill()
    }
  }
}
