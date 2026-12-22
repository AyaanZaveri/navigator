package app.navigator.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

// Press feedback follows mobile DESIGN.md "Touch actions": ordinary action buttons get a
// bounded ripple and keep their resting fill and size. No ripple plus scale or opacity.
// Only media cards scale (cardButton), and inline links dim instead of rippling.

// MARK: View and Play pills

/** The two pill looks. */
enum class PillKind {
  /** View and Play: a solid fill that inverts the theme. */
  action,

  /** Quieter actions next to Play: the secondary fill with the theme's text color. */
  secondary,
}

/**
 * The Play and View pill from mobile DESIGN.md (Home): 48dp high, 17sp
 * semibold text, fully rounded, 24dp of side padding. A disabled pill fades
 * its label to 50%.
 *
 * [compact] draws a 40dp pill with a smaller label in the same 48dp touch
 * area, for a quiet button beside a sheet's title.
 *
 *     PillButton(onClick = play, haptic = HapticFeedback.impact) { PlayActionLabel(detail = "S1 E3") }
 */
@Composable
fun PillButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  kind: PillKind = PillKind.action,
  minWidth: Dp = Dp.Unspecified,
  enabled: Boolean = true,
  haptic: HapticFeedback = HapticFeedback.none,
  /** Fades the label. A pill that is off but reports news, such as a download, keeps full strength. */
  dimmed: Boolean = !enabled,
  compact: Boolean = false,
  content: @Composable RowScope.() -> Unit,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  // eased, so a label that changes as the pill turns off does not blink
  val strength by animateFloatAsState(if (dimmed) 0.5f else 1f, Motion.easeOut(200), label = "pill label")
  val action = kind == PillKind.action
  val fill = if (action) palette.action.fill else palette.secondary
  val label = if (action) palette.action.label else palette.foreground
  Row(
    modifier = modifier
      .then(if (compact) Modifier.minimumInteractiveComponentSize() else Modifier)
      .defaultMinSize(minWidth = minWidth, minHeight = if (compact) ControlMetrics.compactHeight else ControlMetrics.minHeight)
      .clip(CircleShape)
      .background(fill, CircleShape)
      .glassRim(CircleShape)
      .clickable(
        interactionSource = null,
        indication = ripple(bounded = true, color = label),
        enabled = enabled,
        role = Role.Button,
      ) {
        haptics.play(haptic)
        onClick()
      }
      .padding(horizontal = if (compact) Spacing.l else ControlMetrics.pillPadding),
    horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.CenterHorizontally),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    CompositionLocalProvider(
      LocalContentColor provides label,
      LocalPillDetail provides if (action) palette.action.detail else palette.mutedForeground,
    ) {
      ProvideTextStyle(if (compact) TypeRole.control.style.copy(fontWeight = FontWeight.SemiBold) else TypeRole.action.style) {
        Row(
          modifier = Modifier.graphicsLayer {
            alpha = strength
            // a faded layer is cut at its bounds, which clipped a label still growing into its new width
            compositingStrategy = CompositingStrategy.ModulateAlpha
          },
          horizontalArrangement = Arrangement.spacedBy(Spacing.s),
          verticalAlignment = Alignment.CenterVertically,
          content = content,
        )
      }
    }
  }
}

/** The quieter detail color inside a pill, such as "S1 E3" after Play. */
internal val LocalPillDetail = androidx.compose.runtime.staticCompositionLocalOf { Color.Unspecified }

/**
 * A filled 20dp Lucide play icon, the [verb] ("Play", "Resume") and an
 * optional quieter [detail] such as "S1 E3". Shows a spinner while
 * [isLoading]. With [progress], the verb and detail give way to a progress
 * bar and the time left ("37m left"), as in the Apple TV app; keep the
 * detail in the button's content description for TalkBack.
 */
@Composable
fun RowScope.PlayActionLabel(
  verb: String,
  detail: String? = null,
  isLoading: Boolean = false,
  progress: PlayProgress? = null,
) {
  val label = LocalContentColor.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val shown by animateFloatAsState(if (isLoading) 0f else 1f, Motion.spring(0.3f), label = "play icon")
  Box(Modifier.size(ControlMetrics.iconSize), contentAlignment = Alignment.Center) {
    // the icon and spinner cross-fade in place; reduce motion keeps only the fade.
    LucideIcon(
      Lucide.play,
      size = ControlMetrics.iconSize,
      filled = true,
      modifier = Modifier.graphicsLayer {
        alpha = shown
        val scale = if (reduceMotion) 1f else 0.25f + 0.75f * shown
        scaleX = scale
        scaleY = scale
      },
    )
    if (isLoading || shown < 1f) {
      CircularProgressIndicator(
        modifier = Modifier
          .size(ControlMetrics.iconSize)
          .graphicsLayer {
            alpha = 1f - shown
            val scale = if (reduceMotion) 1f else 1f - 0.75f * shown
            scaleX = scale
            scaleY = scale
          },
        color = label,
        strokeWidth = 2.dp,
      )
    }
  }
  when {
    progress != null -> {
      ProgressTrack(progress.fraction, label, Modifier.sizeIn(minWidth = 32.dp, maxWidth = 96.dp).weight(1f, fill = false))
      // tabular figures keep "12m left" from shifting width as it counts down.
      Text(progress.left, maxLines = 1, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
    }
    detail != null -> {
      val detailColor = LocalPillDetail.current.takeOrElse(label)
      Text(
        buildAnnotatedString {
          append(verb)
          append(" ")
          withStyle(TypeRole.actionDetail.style.copy(color = detailColor).toSpanStyle()) { append(detail) }
        },
        maxLines = 1,
      )
    }
    else -> Text(verb, maxLines = 1)
  }
}

/** How far into a title the person is, and the time left, for [PlayActionLabel]. */
data class PlayProgress(val fraction: Double, val left: String)

/** A 5dp capsule filled to [fraction] in the label color. Even a moment in shows as a dot. */
@Composable
private fun ProgressTrack(fraction: Double, color: Color, modifier: Modifier = Modifier) {
  Box(
    modifier
      .height(5.dp)
      .fillMaxWidth()
      .clip(CircleShape)
      .background(color.copy(alpha = 0.3f)),
  ) {
    Box(
      Modifier
        .fillMaxWidth(fraction.coerceIn(0.0, 1.0).toFloat())
        .defaultMinSize(minWidth = 5.dp)
        .height(5.dp)
        .clip(CircleShape)
        .background(color),
    )
  }
}

// MARK: Ordinary buttons

/**
 * Ordinary buttons from `mobile/components/ui/button.tsx`: 12dp corners,
 * 14sp medium text, 48dp minimum height, a 1dp border on outline buttons. A
 * disabled button fades to 50% as one layer. Use them for settings choices,
 * sign out, retry and list actions. Use [PillButton] for View and Play.
 */
object NavigatorButtonStyle {
  enum class Variant {
    /** Foreground fill with background text. */
    primary,
    secondary,
    outline,
    ghost,

    /** Red text on a 20% red fill: Sign out, Remove. */
    destructive,

    /** Text only, in the primary color. Dims while pressed instead of rippling. */
    link,
  }

  enum class Size {
    regular,
    small,
    large,

    /** A 48dp square. */
    icon,

    /** 40dp high inside a 48dp target. */
    compact,

    /** A 40dp square inside a 48dp target. */
    compactIcon,
  }
}

/**
 * An ordinary Navigator button.
 *
 *     NavigatorButton(onClick = retry, variant = NavigatorButtonStyle.Variant.outline) {
 *       Text(stringResource(R.string.retry))
 *     }
 *
 * Icon sizes need a [contentDescription].
 */
@Composable
fun NavigatorButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  variant: NavigatorButtonStyle.Variant = NavigatorButtonStyle.Variant.primary,
  size: NavigatorButtonStyle.Size = NavigatorButtonStyle.Size.regular,
  enabled: Boolean = true,
  contentDescription: String? = null,
  haptic: HapticFeedback = HapticFeedback.none,
  content: @Composable RowScope.() -> Unit,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val shape = RoundedCornerShape(if (size == NavigatorButtonStyle.Size.large) Radius.largeButton else Radius.card)
  val foreground = when (variant) {
    NavigatorButtonStyle.Variant.primary -> palette.background
    NavigatorButtonStyle.Variant.secondary -> palette.secondaryForeground
    NavigatorButtonStyle.Variant.outline, NavigatorButtonStyle.Variant.ghost -> palette.foreground
    NavigatorButtonStyle.Variant.destructive -> palette.destructive
    NavigatorButtonStyle.Variant.link -> palette.primary
  }
  val background = when (variant) {
    NavigatorButtonStyle.Variant.primary -> palette.foreground
    NavigatorButtonStyle.Variant.secondary -> palette.secondary
    NavigatorButtonStyle.Variant.outline -> palette.card
    NavigatorButtonStyle.Variant.ghost, NavigatorButtonStyle.Variant.link -> Color.Transparent
    NavigatorButtonStyle.Variant.destructive -> palette.destructive.copy(alpha = 0.2f)
  }
  val isIcon = size == NavigatorButtonStyle.Size.icon || size == NavigatorButtonStyle.Size.compactIcon
  val compact = size == NavigatorButtonStyle.Size.compact || size == NavigatorButtonStyle.Size.compactIcon
  val surfaceHeight = when (size) {
    NavigatorButtonStyle.Size.compact, NavigatorButtonStyle.Size.compactIcon -> ControlMetrics.compactHeight
    NavigatorButtonStyle.Size.large -> 50.dp
    else -> ControlMetrics.minHeight
  }
  val horizontalPadding = when (size) {
    NavigatorButtonStyle.Size.regular -> Spacing.l
    NavigatorButtonStyle.Size.small, NavigatorButtonStyle.Size.compact -> Spacing.m
    NavigatorButtonStyle.Size.large -> Spacing.xl
    NavigatorButtonStyle.Size.icon, NavigatorButtonStyle.Size.compactIcon -> 0.dp
  }
  val link = variant == NavigatorButtonStyle.Variant.link
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()

  // compact sizes draw 40dp inside a 48dp touch target.
  Box(
    modifier = modifier
      .defaultMinSize(minWidth = if (isIcon || compact) ControlMetrics.minHeight else Dp.Unspecified, minHeight = ControlMetrics.minHeight)
      // the link variant has no ripple, so it needs its own focus stop.
      .then(if (link) Modifier.focusRing(interaction, RoundedCornerShape(Radius.medium)) else Modifier)
      .clickable(
        interactionSource = interaction,
        indication = null,
        enabled = enabled,
        role = Role.Button,
      ) {
        haptics.play(haptic)
        onClick()
      }
      .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      modifier = Modifier
        .then(if (isIcon) Modifier.size(surfaceHeight) else Modifier.defaultMinSize(minHeight = surfaceHeight))
        .alpha(
          when {
            !enabled -> 0.5f
            link && pressed -> Motion.pressedOpacity
            else -> 1f
          },
        )
        .clip(shape)
        .background(background, shape)
        .then(if (variant == NavigatorButtonStyle.Variant.outline) Modifier.border(1.dp, palette.border, shape) else Modifier)
        // the ripple draws on the visible surface, not the larger touch target.
        .then(if (link) Modifier else Modifier.indicationFrom(interaction, foreground))
        .padding(horizontal = horizontalPadding, vertical = if (isIcon) 0.dp else Spacing.s),
      horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.CenterHorizontally),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      CompositionLocalProvider(LocalContentColor provides foreground) {
        ProvideTextStyle(if (link) TypeRole.control.face(app.navigator.ui.theme.NavigatorFace.semibold).style else TypeRole.control.style) {
          content()
        }
      }
    }
  }
}

// MARK: Round icon buttons

/**
 * Round buttons for secondary actions (Shuffle, Like: 48dp) and compact
 * floating controls (a 40dp surface inside a 48dp target). The Swift app
 * draws them on Liquid Glass; Android uses the secondary fill with a bounded
 * ripple, and the glass rim when the Liquid glass setting is on. Over artwork, pass the artwork's [blur] target: on Android 12 and
 * later the fill turns translucent over a blur of the art. Always pass a
 * [contentDescription].
 */
@Composable
fun GlassIconButton(
  icon: Lucide,
  contentDescription: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  compact: Boolean = false,
  enabled: Boolean = true,
  filled: Boolean = false,
  haptic: HapticFeedback = HapticFeedback.none,
  fill: Color = NavigatorTheme.palette.secondary,
  tint: Color = NavigatorTheme.palette.foreground,
  blur: BlurTarget? = null,
) {
  // glass needs a see-through fill, or the blur under it cannot show.
  val glass = blur != null && blurAvailable
  val haptics = LocalHaptics.current
  val side = if (compact) ControlMetrics.compactHeight else ControlMetrics.minHeight
  val interaction = remember { MutableInteractionSource() }
  // rebuilt when the setting changes: changing a chain that holds the frosted blur hangs in Haze.
  key(rememberUsesLiquidGlass()) {
  Box(
    modifier = modifier
      .size(ControlMetrics.minHeight)
      .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button) {
        haptics.play(haptic)
        onClick()
      }
      .semantics { this.contentDescription = contentDescription },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(side)
        .alpha(if (enabled) 1f else 0.5f)
        .controlMaterial(CircleShape, blur, if (glass) fill.copy(alpha = 0.6f) else fill, NavigatorTheme.palette.background)
        .glassRim(CircleShape)
        .indicationFrom(interaction, tint),
      contentAlignment = Alignment.Center,
    ) {
      LucideIcon(icon, size = ControlMetrics.iconSize, strokeWidth = ControlMetrics.actionIconStroke, filled = filled, tint = tint)
    }
  }
  }
}

/** Draws the bounded ripple for presses in [interaction] on this (smaller) surface. */
@Composable
internal fun Modifier.indicationFrom(interaction: MutableInteractionSource, color: Color): Modifier =
  this.indication(interaction, ripple(bounded = true, color = color))

// MARK: Cards

/**
 * The subtle media card press: 97% on a 120ms critically damped spring,
 * back on a 300ms one. No ripple, as mobile DESIGN.md asks for media cards.
 * Off with [pressScale] false and with reduce motion. [onPressBegan] runs
 * when the finger lands, so the page the card opens can start loading.
 * [onLongClick] opens the card's menu (the Swift context menu), with an
 * impact haptic.
 *
 *     Column(Modifier.cardButton(onClick = { router.open(Route.title(item)) })) { ... }
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.cardButton(
  onClick: () -> Unit,
  onClickLabel: String? = null,
  pressScale: Boolean = true,
  scale: Float = Motion.cardPressScale,
  onPressBegan: (() -> Unit)? = null,
  haptic: HapticFeedback = HapticFeedback.none,
  onLongClick: (() -> Unit)? = null,
  onLongClickLabel: String? = null,
): Modifier {
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  val reduceMotion = NavigatorTheme.reduceMotion
  val target = if (pressScale && !reduceMotion && pressed) scale else 1f
  val current by animateFloatAsState(
    targetValue = target,
    animationSpec = if (pressed) Motion.pressIn() else Motion.pressOut(),
    label = "card press",
  )
  if (onPressBegan != null) {
    androidx.compose.runtime.LaunchedEffect(pressed) { if (pressed) onPressBegan() }
  }
  return this
    .graphicsLayer {
      scaleX = current
      scaleY = current
    }
    .focusRing(interaction, RoundedCornerShape(Radius.card))
    .combinedClickable(
      interactionSource = interaction,
      indication = null,
      onClickLabel = onClickLabel,
      role = Role.Button,
      onLongClickLabel = onLongClickLabel,
      onLongClick = onLongClick?.let { longClick ->
        {
          haptics.play(HapticFeedback.impact)
          longClick()
        }
      },
    ) {
      haptics.play(haptic)
      onClick()
    }
}

private fun Color.takeOrElse(other: Color): Color = if (this == Color.Unspecified) other else this

@Preview
@Composable
private fun ButtonsPreview() {
  NavigatorTheme(darkTheme = true) {
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
      verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
      PillButton(onClick = {}, minWidth = ControlMetrics.pillMinWidth) { PlayActionLabel(verb = "Play", detail = "S1 E3") }
      PillButton(onClick = {}, kind = PillKind.secondary) { Text("View") }
      NavigatorButton(onClick = {}) { Text("Sign in") }
      NavigatorButton(onClick = {}, variant = NavigatorButtonStyle.Variant.outline) { Text("Retry") }
      NavigatorButton(onClick = {}, variant = NavigatorButtonStyle.Variant.destructive) { Text("Sign out") }
      NavigatorButton(onClick = {}, variant = NavigatorButtonStyle.Variant.link) { Text("Learn more") }
      Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        GlassIconButton(Lucide.shuffle, contentDescription = "Shuffle", onClick = {})
        GlassIconButton(Lucide.heart, contentDescription = "Like", onClick = {}, compact = true)
      }
      Box(
        Modifier
          .width(120.dp)
          .height(180.dp)
          .clip(RoundedCornerShape(Radius.large))
          .background(NavigatorTheme.palette.muted)
          .cardButton(onClick = {}),
      )
    }
  }
}
