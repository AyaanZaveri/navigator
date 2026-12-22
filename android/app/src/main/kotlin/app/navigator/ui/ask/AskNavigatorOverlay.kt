package app.navigator.ui.ask

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.ask.AskAvailability
import app.navigator.ask.AskContext
import app.navigator.ask.AskDestination
import app.navigator.ask.AskEngine
import app.navigator.ask.AskMessage
import app.navigator.ask.AskNavigatorActions
import app.navigator.ask.AskNavigatorConversation
import app.navigator.core.CatalogEntry
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.BlurTarget
import app.navigator.ui.components.GlassFallback
import app.navigator.ui.components.HairlineWidth
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.NavigatorMark
import app.navigator.ui.components.glassSurface
import app.navigator.ui.components.indicationFrom
import app.navigator.ui.navigation.FloatingTabBarMetrics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The overlay's shared geometry, from `AskNavigatorOverlay.swift`. */
internal object AskMetrics {
  /** Radius of the composer capsule's ends and the panel above it, so the two read as one set. */
  val radius: Dp = 26.dp

  /**
   * How far the panel's content and the composer's mark sit in from the
   * glass, so both share one leading edge. More than the 16dp gap between
   * messages, so the messages read as inside the card. A 6dp poster in a
   * corner is concentric with the 26dp card.
   */
  val inset: Dp = 20.dp

  /** The composer capsule's height. */
  val composerHeight: Dp = 52.dp

  /** The send circle; 8dp around it inside the 52dp capsule keeps it concentric. */
  val sendSize: Dp = 36.dp

  /** The widest the panel grows on tablets and in landscape, about a readable line. */
  val maxWidth: Dp = 640.dp

  /** The scrim over the screen the overlay opened from. */
  const val scrimAlpha: Float = 0.3f
}

/**
 * The overlay's glass: the shared layered material over the screen behind,
 * with a hairline so the edge reads over the dim. Without a blur it draws
 * the card fill.
 */
@Composable
internal fun Modifier.askGlass(shape: Shape, target: BlurTarget?): Modifier {
  val palette = NavigatorTheme.palette
  return glassSurface(shape, fallback = GlassFallback.Fill(palette.card), target = target).border(HairlineWidth, palette.border, shape)
}

/**
 * Makes this surface a touch target without handling the touch, so a tap
 * on the glass never reaches the scrim under it and closes the overlay.
 */
internal fun Modifier.askBlockTaps(): Modifier =
  pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }

// parity: ask.overlay
/**
 * Ask Navigator as on the web, ported from `AskNavigatorOverlay.swift`: a
 * floating glass composer above the keyboard, with the conversation in a
 * glass card over it. The screen it opened from stays dimmed behind, and a
 * tap there, or Back, closes it. [onClosed] runs after the fade out, with
 * the place a request went to, if any.
 */
@Composable
fun AskNavigatorOverlay(context: AskContext, blurTarget: BlurTarget?, onClosed: (AskDestination?) -> Unit) {
  val engines = LocalAppContainer.current.askEngines
  val availability by engines.availability.collectAsStateWithLifecycle()
  // gemini nano may have finished downloading, or been removed, since launch.
  LaunchedEffect(engines) { engines.refresh() }
  val available = availability == AskAvailability.Available
  val engine = remember(available) { if (available) engines.engine() else null }
  // only the live panel has a text field, so only it has a keyboard to wait for
  AskOverlayFrame(waitsForKeyboard = engine != null, onClosed = onClosed) { dismiss ->
    if (engine != null) {
      AskLivePanel(context, engine, blurTarget, onDestination = dismiss)
    } else {
      AskAvailabilityCard(
        availability = if (available) AskAvailability.Preparing else availability,
        blurTarget = blurTarget,
      )
    }
  }
}

/**
 * The scrim, the fade in and out, the insets and Back. [content] gets the
 * dismiss call, which fades the overlay out and then closes it. With
 * [waitsForKeyboard], the panel stays hidden until the keyboard starts to
 * rise and then fades in on it, so it never shows at its resting place first.
 * Without it, the panel fades in and rises at once.
 */
@Composable
internal fun AskOverlayFrame(
  waitsForKeyboard: Boolean,
  onClosed: (AskDestination?) -> Unit,
  content: @Composable ColumnScope.(dismiss: (AskDestination?) -> Unit) -> Unit,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val inspection = LocalInspectionMode.current
  val keyboard = LocalSoftwareKeyboardController.current
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  // the scrim and the panel fade on their own clocks, so the panel can wait for the keyboard
  val scrim = remember { Animatable(if (inspection) 1f else 0f) }
  val panel = remember { Animatable(if (inspection) 1f else 0f) }
  var closing by remember { mutableStateOf(false) }
  // the keyboard carries the panel up, so the 16dp rise is only for a panel that does not wait on it
  var rises by remember { mutableStateOf(true) }
  val closed by rememberUpdatedState(onClosed)
  val ime = WindowInsets.ime
  LaunchedEffect(Unit) {
    if (inspection) return@LaunchedEffect
    launch { scrim.animateTo(1f, Motion.easeOut(300)) }
    if (waitsForKeyboard) {
      // the inset grows from the first frame of the keyboard's slide
      val rising = withTimeoutOrNull(400) { snapshotFlow { ime.getBottom(density) > 0 }.first { it } }
      // a close that began while it waited must not bring the panel back
      if (closing) return@LaunchedEffect
      if (rising != null) {
        rises = false
        panel.animateTo(1f, Motion.easeOut(250))
        return@LaunchedEffect
      }
      // no keyboard came (hardware keyboard, or focus failed): rise in as the card does
    }
    panel.animateTo(1f, Motion.easeOut(300))
  }
  val dismiss: (AskDestination?) -> Unit = { destination ->
    if (!closing) {
      closing = true
      // the keyboard slides away with the fade instead of after it
      keyboard?.hide()
      scope.launch {
        coroutineScope {
          launch { scrim.animateTo(0f, Motion.easeOut(150)) }
          launch { panel.animateTo(0f, Motion.easeOut(150)) }
        }
        closed(destination)
      }
    }
  }
  // a dialog-like layer, not a page: back closes it at once, as the app's menus do, without the page shrink.
  NavigationBackHandler(
    state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
    isBackEnabled = !closing,
    onBackCompleted = { dismiss(null) },
  )
  // with the keyboard closed, the composer rests where the tab bar floats; with it open, 8dp above it.
  val navInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
  val bottom = WindowInsets.ime.add(WindowInsets(bottom = Spacing.s)).union(WindowInsets(bottom = FloatingTabBarMetrics.offset(navInset)))
  val closeLabel = stringResource(R.string.ask_close)
  Box(
    Modifier
      .fillMaxSize()
      // a hardware keyboard's escape closes it, as back does
      .onPreviewKeyEvent { event ->
        if (event.key == Key.Escape && event.type == KeyEventType.KeyUp) {
          dismiss(null)
          true
        } else {
          false
        }
      },
  ) {
    Box(
      Modifier
        .fillMaxSize()
        .graphicsLayer { alpha = scrim.value }
        .background(Color.Black.copy(alpha = AskMetrics.scrimAlpha))
        .clickable(interactionSource = null, indication = null, enabled = !closing, role = Role.Button) { dismiss(null) }
        // talkback reaches it after the panel, as the anchored menu's dismiss area.
        .semantics {
          contentDescription = closeLabel
          traversalIndex = 1f
        },
    )
    // no touch handling of its own, so taps outside the glass reach the scrim
    Box(
      Modifier
        .fillMaxSize()
        .windowInsetsPadding(WindowInsets.statusBars.add(WindowInsets(top = Spacing.s)).only(WindowInsetsSides.Top))
        .windowInsetsPadding(bottom.only(WindowInsetsSides.Bottom))
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(horizontal = Spacing.m),
      contentAlignment = Alignment.BottomCenter,
    ) {
      Column(
        Modifier
          .fillMaxHeight()
          .widthIn(max = AskMetrics.maxWidth)
          .fillMaxWidth()
          .graphicsLayer {
            alpha = panel.value
            // a fade alone with reduce motion, or when the keyboard carries it
            if (!reduceMotion && rises) translationY = (1f - panel.value) * 16.dp.toPx()
          },
        verticalArrangement = Arrangement.Bottom,
      ) {
        content(dismiss)
      }
    }
  }
}

/** One conversation for this opening, with the screen's title as its context. */
@Composable
private fun ColumnScope.AskLivePanel(context: AskContext, engine: AskEngine, blurTarget: BlurTarget?, onDestination: (AskDestination) -> Unit) {
  val container = LocalAppContainer.current
  val resources = LocalResources.current
  // the tools navigate and update ui state, so the conversation runs on the main thread.
  val scope = rememberCoroutineScope()
  val conversation = remember(engine) {
    val actions = AskNavigatorActions(container.appModel, container.appSettings, container.metadataSettings, context)
    AskNavigatorConversation(engine, actions, scope, resources)
  }
  DisposableEffect(conversation) {
    // loads the model before the first question, so the first reply is not also paying for the load
    conversation.prewarm()
    onDispose { conversation.close() }
  }
  val messages by conversation.messages.collectAsStateWithLifecycle()
  val responding by conversation.isResponding.collectAsStateWithLifecycle()
  val activity by conversation.activity.collectAsStateWithLifecycle()
  val destination by conversation.destination.collectAsStateWithLifecycle()
  val failures by conversation.failures.collectAsStateWithLifecycle()
  val metadata = container.metadataSettings
  val haptics = LocalHaptics.current
  LaunchedEffect(destination) {
    destination?.let {
      // the request worked: a page opened or playback started for the person.
      // a tapped result row already played its own press.
      if (conversation.destinationFromReply) haptics.play(HapticFeedback.success)
      onDestination(it)
    }
  }
  LaunchedEffect(failures) { if (failures > 0) haptics.play(HapticFeedback.failure) }
  // one ticker for the whole transcript, so a card and a piece of text that land together tick once
  val ticks = remember(haptics) { AskRevealTicks { haptics.play(HapticFeedback.reveal) } }
  CompositionLocalProvider(LocalAskRevealTicks provides ticks) {
    AskPanel(
      messages = messages,
      responding = responding,
      activity = activity,
      placeholder = askPlaceholder(context),
      onSend = conversation::send,
      onStop = conversation::stop,
      onOpen = conversation::open,
      blurTarget = blurTarget,
      loadTitle = { entry -> metadata.client.title(entry.title.kind, entry.title.id) },
      focusOnOpen = true,
    )
  }
}

/** The web composer's wording, scoped to what runs on this device. */
@Composable
private fun askPlaceholder(context: AskContext): String =
  context.name?.let { stringResource(R.string.ask_placeholder_title, it) } ?: stringResource(R.string.ask_placeholder)

/**
 * The transcript card over the composer. The card rises out of the
 * composer with the first question, hugs a short answer and scrolls a long
 * one, up to the room above the composer.
 */
@Composable
internal fun ColumnScope.AskPanel(
  messages: List<AskMessage>,
  responding: Boolean,
  activity: String?,
  placeholder: String,
  onSend: (String) -> Unit,
  onStop: () -> Unit,
  onOpen: (CatalogEntry) -> Unit,
  blurTarget: BlurTarget?,
  loadTitle: AskTitleLoader?,
  focusOnOpen: Boolean,
  draft: TextFieldState = rememberTextFieldState(),
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { if (focusOnOpen) focus.requestFocus() }
  // talkback reads the finished reply, as a chat app would
  val latest by rememberUpdatedState(messages)
  var announcement by remember { mutableStateOf("") }
  var wasResponding by remember { mutableStateOf(responding) }
  LaunchedEffect(responding) {
    val reply = latest.lastOrNull()
    if (wasResponding && !responding && reply?.role == AskMessage.Role.navigator && reply.text.isNotEmpty()) announcement = reply.text
    wasResponding = responding
  }
  Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = announcement })

  // the card rises out of the composer it sits on; the empty room above passes taps to the dim
  AnimatedVisibility(
    visible = messages.isNotEmpty(),
    modifier = Modifier.weight(1f, fill = false),
    enter = if (reduceMotion) fadeIn(Motion.reveal()) else fadeIn(Motion.reveal()) + scaleIn(Motion.arrive(), initialScale = 0.94f, transformOrigin = TransformOrigin(0.5f, 1f)),
    exit = fadeOut(Motion.layerDissolve()),
  ) {
    AskTranscript(messages, responding, activity, onOpen, blurTarget, loadTitle)
  }
  Box(Modifier.height(Spacing.s))
  AskComposer(draft, placeholder, responding, focus, blurTarget, onSend, onStop)
}

@Composable
private fun AskTranscript(
  messages: List<AskMessage>,
  responding: Boolean,
  activity: String?,
  onOpen: (CatalogEntry) -> Unit,
  blurTarget: BlurTarget?,
  loadTitle: AskTitleLoader?,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val shape = RoundedCornerShape(AskMetrics.radius)
  val scroll = rememberScrollState()
  // only a transcript taller than its room scrolls to the newest line, with the spring the card grows by.
  // a user scroll does not change the content height, so it never fights this.
  LaunchedEffect(scroll, reduceMotion) {
    snapshotFlow { scroll.maxValue }.collectLatest { max ->
      if (max <= 0 || max == Int.MAX_VALUE) return@collectLatest
      if (reduceMotion) scroll.scrollTo(max) else scroll.animateScrollTo(max, Motion.arriveFrame())
    }
  }
  Box(
    Modifier
      // the card grows with its content instead of jumping a line at a time; no overshoot, so its edge stays steady
      .then(if (reduceMotion) Modifier else Modifier.animateContentSize(Motion.arriveFrame()))
      .clip(shape)
      .askGlass(shape, blurTarget)
      // the web's teal beam while Navigator answers, on the card the answer arrives in. on the thin
      // composer the beam had too little edge to show; the card appears with the question
      .navigatorBeam(active = responding, cornerRadius = AskMetrics.radius)
      .askBlockTaps(),
  ) {
    Column(
      Modifier
        .fillMaxWidth()
        .verticalScroll(scroll)
        .padding(AskMetrics.inset),
      verticalArrangement = Arrangement.spacedBy(Spacing.l),
    ) {
      val last = messages.lastOrNull()?.id
      for (message in messages) {
        key(message.id) {
          AskMessageRow(
            message = message,
            working = responding && message.id == last,
            activity = activity,
            onOpen = onOpen,
            loadTitle = loadTitle,
            modifier = Modifier.askArrival(if (message.role == AskMessage.Role.person) AskArrival.question else AskArrival.reply),
          )
        }
      }
    }
  }
}

/** The mark, field and send button share one glass capsule. */
@Composable
private fun AskComposer(
  draft: TextFieldState,
  placeholder: String,
  responding: Boolean,
  focus: FocusRequester,
  blurTarget: BlurTarget?,
  onSend: (String) -> Unit,
  onStop: () -> Unit,
) {
  val palette = NavigatorTheme.palette
  val shape = CircleShape
  val textStyle = TypeRole.body.style.copy(color = palette.foreground)
  val canSend = draft.text.isNotBlank()
  val haptics = LocalHaptics.current
  fun send() {
    val text = draft.text.toString()
    if (text.isBlank() || responding) return
    onSend(text)
    draft.clearText()
  }
  val label = stringResource(R.string.ask_composer_label)
  Row(
    Modifier
      .fillMaxWidth()
      // grows with large text instead of clipping it; a capsule at any height
      .heightIn(min = AskMetrics.composerHeight)
      .askGlass(shape, blurTarget)
      // a tap anywhere on the capsule puts the cursor in the field, and never reaches the scrim
      .pointerInput(focus) { detectTapGestures { focus.requestFocus() } }
      // 8dp around the 36dp send circle in its 48dp target: concentric with the 52dp capsule
      .padding(start = AskMetrics.inset, end = 2.dp),
    horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    NavigatorMark(size = 22.dp)
    BasicTextField(
      state = draft,
      modifier = Modifier
        .weight(1f)
        .focusRequester(focus)
        .testTag("ask-composer")
        .semantics { contentDescription = label },
      textStyle = textStyle,
      lineLimits = TextFieldLineLimits.SingleLine,
      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
      // the keyboard stays up for the next question, as android chat apps keep it
      onKeyboardAction = { send() },
      cursorBrush = SolidColor(palette.foreground),
      decorator = { field ->
        Box(contentAlignment = Alignment.CenterStart) {
          if (draft.text.isEmpty()) {
            Text(placeholder, style = textStyle, color = palette.glassMutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          field()
        }
      },
    )
    AskSendButton(responding = responding, enabled = canSend) {
      if (responding) {
        haptics.play(HapticFeedback.impact)
        onStop()
      } else {
        // a light impact confirms the question went out; the keyboard's send key already clicks, so only the button plays it
        haptics.play(HapticFeedback.impact)
        send()
      }
    }
  }
}

/**
 * Send, or Stop while Navigator answers. A ghost arrow while the field is
 * empty, as on the web, then a circle filled with the foreground color.
 * Android buttons confirm a press with a bounded ripple, so it has no
 * press scale.
 */
@Composable
private fun AskSendButton(responding: Boolean, enabled: Boolean, onClick: () -> Unit) {
  val palette = NavigatorTheme.palette
  val active = responding || enabled
  val reduceMotion = NavigatorTheme.reduceMotion
  val interaction = remember { MutableInteractionSource() }
  // fades the foreground's own alpha: from Color.Transparent (clear black) the fill would pass through a muddy gray
  val fill by animateColorAsState(if (active) palette.foreground else palette.foreground.copy(alpha = 0f), Motion.select(), label = "send fill")
  // the arrow's tint follows the fill on the same curve, or it would turn dark before the circle fills in and blink out
  val tint by animateColorAsState(if (active) palette.background else palette.mutedForeground, Motion.select(), label = "send tint")
  val label = stringResource(if (responding) R.string.ask_stop else R.string.ask_send)
  Box(
    Modifier
      // a 48dp target inside the 52dp capsule
      .size(48.dp)
      .clickable(interactionSource = interaction, indication = null, enabled = active, role = Role.Button, onClick = onClick)
      .semantics { contentDescription = label }
      .testTag("ask-send"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .size(AskMetrics.sendSize)
        .clip(CircleShape)
        .background(fill)
        .indicationFrom(interaction, palette.background),
      contentAlignment = Alignment.Center,
    ) {
      // an infrequent swap, so it cross-fades from a quarter size; reduce motion fades only
      AnimatedContent(
        targetState = responding,
        // the square and arrow differ in size; centered, neither jumps from the top-left corner as the other leaves
        contentAlignment = Alignment.Center,
        transitionSpec = {
          val enter = fadeIn(Motion.select()) + if (reduceMotion) EnterTransition.None else scaleIn(Motion.spring(0.3f), initialScale = 0.25f)
          enter togetherWith fadeOut(tween(100)) using null
        },
        label = "send icon",
      ) { stop ->
        if (stop) {
          Box(Modifier.size(11.dp).background(palette.background, RoundedCornerShape(2.5.dp)))
        } else {
          LucideIcon(Lucide.arrowUp, size = 18.dp, strokeWidth = 2.25f, tint = tint)
        }
      }
    }
  }
}

// MARK: Previews

@Composable
private fun PanelPreview(messages: List<AskMessage>, responding: Boolean, activity: String? = null, dark: Boolean = true) {
  NavigatorTheme(darkTheme = dark) {
    Box(Modifier.fillMaxSize().background(NavigatorTheme.palette.background)) {
      AskOverlayFrame(waitsForKeyboard = false, onClosed = {}) {
        AskPanel(
          messages = messages,
          responding = responding,
          activity = activity,
          placeholder = stringResource(R.string.ask_placeholder_title, "Severance"),
          onSend = {}, onStop = {}, onOpen = {},
          blurTarget = null,
          loadTitle = null,
          focusOnOpen = false,
        )
      }
    }
  }
}

@Preview(widthDp = 390, heightDp = 760)
@Composable
private fun AskEmptyPreview() = PanelPreview(emptyList(), responding = false)

@Preview(widthDp = 390, heightDp = 760)
@Composable
private fun AskPersonMessagePreview() = PanelPreview(listOf(AskSamples.question), responding = false, dark = false)

@Preview(widthDp = 390, heightDp = 760)
@Composable
private fun AskWorkingPreview() =
  PanelPreview(listOf(AskSamples.question, AskMessage(role = AskMessage.Role.navigator, text = "")), responding = true, activity = "Finding “Severance”")

@Preview(widthDp = 390, heightDp = 760)
@Composable
private fun AskReplyPreview() = PanelPreview(listOf(AskSamples.question, AskSamples.reply), responding = false)

@Preview(widthDp = 390, heightDp = 760)
@Composable
private fun AskAvailabilityOverlayPreview() {
  NavigatorTheme(darkTheme = true) {
    Box(Modifier.fillMaxSize().background(NavigatorTheme.palette.background)) {
      AskOverlayFrame(waitsForKeyboard = false, onClosed = {}) {
        AskAvailabilityCard(AskAvailability.Preparing, blurTarget = null)
      }
    }
  }
}
