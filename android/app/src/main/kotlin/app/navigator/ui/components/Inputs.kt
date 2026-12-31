package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/** The two field looks, from `Inputs.swift`. */
enum class NavigatorFieldStyle {
  /**
   * The text field from `mobile/components/ui/input.tsx`: at least 48dp
   * high, 12dp corners, the card fill with a 1dp input border that turns to
   * the ring color (1.5dp) while focused, 16sp text.
   */
  standard,

  /**
   * The sign-in drawer and Search field: a 52dp capsule with 17sp text.
   * The Swift app draws it on Liquid Glass; Android uses its fill with the
   * glass rim (the setting on) or a hairline border (off), and a red tint
   * while invalid. It has no focus ring, as the swift field: the caret
   * shows focus.
   */
  capsule,
}

/**
 * A Navigator text field on a [TextFieldState], with a muted [placeholder]
 * as mobile's placeholder color. [secure] hides the text, for passwords.
 * Put it inside a container that applies `imePadding()` so the keyboard
 * never hides it.
 *
 *     val address = rememberTextFieldState()
 *     NavigatorTextField(
 *       state = address,
 *       placeholder = stringResource(R.string.signin_server_placeholder),
 *       keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
 *     )
 *
 * TalkBack reads the placeholder as the field's hint, as with Material text
 * fields. Pass [label] only when the field has no placeholder and no
 * visible label.
 */
@Composable
fun NavigatorTextField(
  state: TextFieldState,
  modifier: Modifier = Modifier,
  placeholder: String? = null,
  label: String? = null,
  style: NavigatorFieldStyle = NavigatorFieldStyle.standard,
  isError: Boolean = false,
  enabled: Boolean = true,
  secure: Boolean = false,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  onKeyboardAction: KeyboardActionHandler? = null,
  lineLimits: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
  inputTransformation: InputTransformation? = null,
  leading: (@Composable () -> Unit)? = null,
  trailing: (@Composable () -> Unit)? = null,
  /** Replaces the style's fill, such as Search's muted capsule. */
  fill: Color? = null,
  /** Replaces the style's inner padding, so a 48dp trailing button fits a 52dp capsule. */
  contentPadding: PaddingValues? = null,
) {
  val palette = NavigatorTheme.palette
  val interaction = remember { MutableInteractionSource() }
  val focused by interaction.collectIsFocusedAsState()
  val capsule = style == NavigatorFieldStyle.capsule
  val shape = if (capsule) CircleShape else RoundedCornerShape(Radius.card)
  val red = if (palette.isDark) Color(0xFFFF453A) else Color(0xFFFF3B30)
  val textStyle = (if (capsule) TypeRole.body.size(17f) else TypeRole.body).style.copy(color = palette.foreground)
  val minHeight = if (capsule) ControlMetrics.fieldHeight else ControlMetrics.minHeight
  // a capsule is swift's glass field: no focus ring and no red outline, as an iOS search field. the caret
  // shows focus, a red fill shows an error. with liquid glass on, the glass rim is its only edge; without
  // it, the hairline of swift's surface fallback, which an error's red fill replaces.
  // the rounded form field keeps mobile's input border, which turns to the ring color while focused.
  val rim = capsule && rememberUsesLiquidGlass()
  val borderColor = when {
    capsule -> palette.border
    isError -> palette.destructive
    focused -> palette.ring
    else -> palette.input
  }
  val borderWidth = when {
    capsule -> if (rim || isError) 0.dp else HairlineWidth
    focused -> 1.5.dp
    else -> 1.dp
  }
  val surface = fill ?: if (capsule && isError) red.copy(alpha = if (palette.isDark) 0.16f else 0.1f) else palette.card
  val decorator = TextFieldDecorator { field ->
    Row(
      Modifier
        .defaultMinSize(minHeight = minHeight)
        .background(surface, shape)
        .then(
          when {
            rim -> Modifier.liquidGlassRim(CircleShape)
            borderWidth > 0.dp -> Modifier.border(borderWidth, borderColor, shape)
            else -> Modifier
          },
        )
        .padding(contentPadding ?: PaddingValues(start = if (capsule) 18.dp else Spacing.m, end = Spacing.m, top = Spacing.s, bottom = Spacing.s)),
      horizontalArrangement = Arrangement.spacedBy(Spacing.s),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      leading?.invoke()
      Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        if (state.text.isEmpty() && placeholder != null) {
          Text(placeholder, style = textStyle, color = palette.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        field()
      }
      trailing?.invoke()
    }
  }
  val fieldModifier = modifier
    .defaultMinSize(minHeight = minHeight)
    .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
  val cursor = SolidColor(if (capsule) palette.foreground else palette.primary)
  if (secure) {
    BasicSecureTextField(
      state = state,
      modifier = fieldModifier,
      enabled = enabled,
      inputTransformation = inputTransformation,
      textStyle = textStyle,
      keyboardOptions = keyboardOptions,
      onKeyboardAction = onKeyboardAction,
      interactionSource = interaction,
      cursorBrush = cursor,
      decorator = decorator,
    )
  } else {
    BasicTextField(
      state = state,
      modifier = fieldModifier,
      enabled = enabled,
      inputTransformation = inputTransformation,
      textStyle = textStyle,
      keyboardOptions = keyboardOptions,
      onKeyboardAction = onKeyboardAction,
      lineLimits = lineLimits,
      interactionSource = interaction,
      cursorBrush = cursor,
      decorator = decorator,
    )
  }
}

@Preview
@Composable
private fun InputsPreview() {
  NavigatorTheme(darkTheme = false) {
    Column(
      Modifier
        .background(NavigatorTheme.palette.background)
        .padding(Spacing.l),
      verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
      NavigatorTextField(rememberTextFieldState(), Modifier.fillMaxWidth(), placeholder = "https://jellyfin.example.com")
      NavigatorTextField(rememberTextFieldState("demo"), Modifier.fillMaxWidth(), style = NavigatorFieldStyle.capsule)
      NavigatorTextField(
        rememberTextFieldState(),
        Modifier.fillMaxWidth(),
        placeholder = "Password",
        style = NavigatorFieldStyle.capsule,
        isError = true,
        secure = true,
      )
    }
  }
}
