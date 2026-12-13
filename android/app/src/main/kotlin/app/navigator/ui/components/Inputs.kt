package app.navigator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.VisualTransformation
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
   * The sign-in drawer field: a 52dp capsule with 17sp text. The Swift app
   * draws it on Liquid Glass; Android uses the card fill with a hairline
   * border, and a red tint while invalid.
   */
  capsule,
}

/**
 * A Navigator text field with a muted [placeholder], as mobile's
 * placeholder color. Put it inside a container that applies `imePadding()`
 * (the shell does for tab screens) so the keyboard never hides it.
 *
 *     NavigatorTextField(
 *       value = address,
 *       onValueChange = { address = it },
 *       placeholder = stringResource(R.string.signin_server_placeholder),
 *       keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
 *     )
 *
 * [label] is the accessible name when no visible label sits beside the
 * field; it defaults to the placeholder.
 */
@Composable
fun NavigatorTextField(
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
  placeholder: String? = null,
  style: NavigatorFieldStyle = NavigatorFieldStyle.standard,
  isError: Boolean = false,
  enabled: Boolean = true,
  singleLine: Boolean = true,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  keyboardActions: KeyboardActions = KeyboardActions.Default,
  visualTransformation: VisualTransformation = VisualTransformation.None,
  leading: (@Composable () -> Unit)? = null,
  trailing: (@Composable () -> Unit)? = null,
) {
  val palette = NavigatorTheme.palette
  val interaction = remember { MutableInteractionSource() }
  val focused by interaction.collectIsFocusedAsState()
  val capsule = style == NavigatorFieldStyle.capsule
  val shape = if (capsule) CircleShape else RoundedCornerShape(Radius.card)
  val red = if (palette.isDark) Color(0xFFFF453A) else Color(0xFFFF3B30)
  val textStyle = (if (capsule) TypeRole.body.size(17f) else TypeRole.body).style.copy(color = palette.foreground)
  val borderColor = when {
    isError -> palette.destructive
    focused -> palette.ring
    capsule -> palette.border
    else -> palette.input
  }
  val borderWidth = when {
    capsule && !focused && !isError -> HairlineWidth
    focused -> 1.5.dp
    else -> 1.dp
  }
  val fill = if (capsule && isError) red.copy(alpha = if (palette.isDark) 0.16f else 0.1f) else palette.card

  BasicTextField(
    value = value,
    onValueChange = onValueChange,
    modifier = modifier.defaultMinSize(minHeight = if (capsule) 52.dp else ControlMetrics.minHeight),
    enabled = enabled,
    singleLine = singleLine,
    textStyle = textStyle,
    cursorBrush = SolidColor(if (capsule) palette.foreground else palette.primary),
    keyboardOptions = keyboardOptions,
    keyboardActions = keyboardActions,
    visualTransformation = visualTransformation,
    interactionSource = interaction,
    decorationBox = { field ->
      Row(
        Modifier
          .defaultMinSize(minHeight = if (capsule) 52.dp else ControlMetrics.minHeight)
          .background(fill, shape)
          .border(borderWidth, borderColor, shape)
          .padding(start = if (capsule) 18.dp else Spacing.m, end = Spacing.m, top = Spacing.s, bottom = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        leading?.invoke()
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
          if (value.isEmpty() && placeholder != null) {
            Text(placeholder, style = textStyle, color = palette.mutedForeground, maxLines = 1)
          }
          field()
        }
        trailing?.invoke()
      }
    },
  )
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
      var text by remember { mutableStateOf("") }
      NavigatorTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = "https://jellyfin.example.com")
      NavigatorTextField("demo", {}, Modifier.fillMaxWidth(), style = NavigatorFieldStyle.capsule)
      NavigatorTextField("", {}, Modifier.fillMaxWidth(), placeholder = "Password", style = NavigatorFieldStyle.capsule, isError = true)
    }
  }
}
