package app.com.tmlpocket.feature.launcher.ui

import android.view.WindowManager
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import org.json.JSONObject

internal enum class LauncherPopupKind { Modal, Sheet, Files, FullScreen, Gog }

private class PopupEntry(
    val kind: LauncherPopupKind,
    val dismiss: State<() -> Unit>,
    val body: State<@Composable () -> Unit>,
    val locals: State<CompositionLocalContext>,
    val parent: PopupEntry?,
) {
    var visible by mutableStateOf(true)
    val showing: Boolean get() = visible && parent?.showing != false
}

private val PopupEntries = staticCompositionLocalOf<androidx.compose.runtime.snapshots.SnapshotStateList<PopupEntry>?> { null }
private val PopupPreferences = staticCompositionLocalOf { JSONObject() }
private val ParentPopup = staticCompositionLocalOf<PopupEntry?> { null }

@Composable
internal fun LauncherPopupHost(preferences: JSONObject, content: @Composable () -> Unit) {
    val entries = remember { mutableStateListOf<PopupEntry>() }
    CompositionLocalProvider(PopupEntries provides entries, PopupPreferences provides preferences) {
        val fullScreen = entries.lastOrNull { it.kind == LauncherPopupKind.FullScreen && it.visible }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(if (fullScreen != null) Modifier.clearAndSetSemantics {} else Modifier)) { content() }
            if (fullScreen != null) key(fullScreen) {
                androidx.activity.compose.BackHandler { fullScreen.dismiss.value() }
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                }) {
                    CompositionLocalProvider(fullScreen.locals.value) { fullScreen.body.value() }
                }
            }
        }
        val dialogs = entries.filter { it.kind != LauncherPopupKind.FullScreen }
        if (dialogs.isNotEmpty()) {
            Dialog(onDismissRequest = { dialogs.lastOrNull()?.takeIf { it.showing }?.dismiss?.value?.invoke() },
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                val view = LocalView.current
                val focus = LocalFocusManager.current
                val inputMode = LocalInputModeManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                val windowInfo = LocalWindowInfo.current
                val liquid = preferences.optString("themeStyle") == "liquid"
                val radiusPx = with(LocalDensity.current) { 4.dp.roundToPx() }
                val window = (view.parent as? DialogWindowProvider)?.window
                DisposableEffect(window, liquid, radiusPx) {
                    window?.let(::applyLauncherImmersiveMode)
                    window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    window?.setWindowAnimations(0)
                    if (window != null && android.os.Build.VERSION.SDK_INT >= 31 && liquid) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        window.attributes = window.attributes.apply { blurBehindRadius = radiusPx }
                    } else window?.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    onDispose {}
                }
                val cutout = WindowInsets.displayCutout.asPaddingValues()
                val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
                val sideInset = maxOf(cutout.calculateLeftPadding(direction), cutout.calculateRightPadding(direction))
                val safeInsets = WindowInsets(left = sideInset, right = sideInset,
                    top = cutout.calculateTopPadding(), bottom = cutout.calculateBottomPadding()).union(WindowInsets.ime)
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    dialogs.forEach { entry ->
                        key(entry) {
                            val compact = maxWidth <= 480.dp
                            val sheet = entry.kind == LauncherPopupKind.Files || entry.kind == LauncherPopupKind.Sheet
                            val motion = popupMotion(entry.showing, sheet && !compact, sheet && compact) { entries.remove(entry) }
                            val top = entry.showing && entry === dialogs.lastOrNull()
                            Box(Modifier.matchParentSize().graphicsLayer { alpha = motion.value.backdrop }
                                .background(Color(0x70080b12)).clickable(
                                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                                    enabled = top, onClick = { entry.dismiss.value() }))
                            BoxWithConstraints(Modifier.matchParentSize().windowInsetsPadding(safeInsets)) {
                                val position = when {
                                    !sheet || entry.kind == LauncherPopupKind.Files -> Alignment.Center
                                    compact -> Alignment.BottomCenter
                                    else -> Alignment.CenterEnd
                                }
                                val gap = if (compact) 24.dp else 32.dp
                                val portrait = maxWidth < maxHeight
                                val dimensions = when (entry.kind) {
                                    LauncherPopupKind.Modal -> Modifier.width(minOf(540.dp, (maxWidth - gap).coerceAtLeast(1.dp)))
                                        .heightIn(max = (maxHeight - gap).coerceAtLeast(1.dp))
                                    LauncherPopupKind.Sheet -> if (compact) Modifier.fillMaxWidth().fillMaxHeight(.94f)
                                        else Modifier.width(minOf(490.dp,maxWidth)).fillMaxHeight()
                                    LauncherPopupKind.Files, LauncherPopupKind.FullScreen -> Modifier.fillMaxSize()
                                    LauncherPopupKind.Gog -> Modifier.size(
                                        minOf(maxWidth * if (portrait) .92f else .55f, if (portrait) 520.dp else 620.dp),
                                        minOf(maxHeight * if (portrait) .78f else .80f, if (portrait) 680.dp else 620.dp))
                                }
                                val radius = when (entry.kind) {
                                    LauncherPopupKind.Files, LauncherPopupKind.FullScreen -> 0.dp
                                    else -> if (liquid) 28.dp else if (preferences.optString("themeStyle","tml") == "tml") 6.dp else if (compact) 20.dp else 24.dp
                                }
                                val pivot = if (!sheet) TransformOrigin.Center else if (compact) TransformOrigin(.5f,1f) else TransformOrigin(1f,.5f)
                                val shape = if (liquid && radius > 0.dp) GlassSquircleShape(radius)
                                    else androidx.compose.foundation.shape.RoundedCornerShape(radius)
                                val surface = if (liquid) Modifier.launcherGlass(GlassRole.Popup, radius)
                                    else Modifier.background(MaterialTheme.colorScheme.surface, shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                                Box(Modifier.align(position).then(if (liquid && entry.kind == LauncherPopupKind.Sheet) Modifier.padding(10.dp) else Modifier).then(dimensions).popupTransform(motion, pivot)
                                    .clip(shape).then(surface).blockPopupInput(!top)
                                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
                                    CompositionLocalProvider(entry.locals.value) {
                                        CompositionLocalProvider(LocalView provides view, LocalFocusManager provides focus,
                                            LocalInputModeManager provides inputMode, LocalSoftwareKeyboardController provides keyboard,
                                            LocalWindowInfo provides windowInfo, ParentPopup provides entry) { entry.body.value() }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The host owns the window through exit, including when a confirming action removes its calling composable. */
@Composable
internal fun LauncherPopup(onDismissRequest: () -> Unit, kind: LauncherPopupKind = LauncherPopupKind.Modal, content: @Composable () -> Unit) {
    val entries = checkNotNull(PopupEntries.current) { "LauncherPopup requires LauncherPopupHost" }
    val body = rememberUpdatedState(content)
    val dismiss = rememberUpdatedState(onDismissRequest)
    val locals = rememberUpdatedState(currentCompositionLocalContext)
    val parent = ParentPopup.current
    DisposableEffect(entries, kind, parent) {
        val entry = PopupEntry(kind,dismiss,body,locals,parent)
        entries.add(entry)
        onDispose { if (kind == LauncherPopupKind.FullScreen) entries.remove(entry) else entry.visible = false }
    }
}

// Render imports in the immersive Activity window, not in a separate dialog window.
@Composable
internal fun LauncherImportScreen(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    LauncherPopup(onDismissRequest, LauncherPopupKind.FullScreen) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.fillMaxSize().displayCutoutPadding().imePadding()) { content() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LauncherAlertDialog(
    onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier, dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null, title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    fullScreenImport: Boolean = false,
) {
    val body: @Composable () -> Unit = {
        val padding = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp <= 480) 22.dp else 27.dp
        Column(modifier.fillMaxWidth().padding(padding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                icon?.invoke()
                Box(Modifier.weight(1f)) { ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title?.invoke() } }
                IconButton(onClick = onDismissRequest, modifier = Modifier.size(34.dp)) {
                    val close = stringResource(app.com.tmlpocket.R.string.close)
                    Text("×", Modifier.clearAndSetSemantics { contentDescription = close }, style = MaterialTheme.typography.titleLarge)
                }
            }
            Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text?.invoke() }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                dismissButton?.invoke()
                confirmButton()
            }
        }
    }
    if (fullScreenImport) LauncherImportScreen(onDismissRequest, body) else LauncherPopup(onDismissRequest, content = body)
}

private data class PopupPose(val alpha: Float = 1f, val sx: Float = 1f, val sy: Float = 1f,
    val travel: Float = 0f, val backdrop: Float = 1f)
private data class PopupMotion(val pose: PopupPose, val right: Boolean, val bottom: Boolean, val jelly: Boolean) {
    val backdrop get() = pose.backdrop
}
private val easeIn = CubicBezierEasing(.42f,0f,1f,1f)
private val easeOut = CubicBezierEasing(0f,0f,.58f,1f)

private fun mix(from: PopupPose, to: PopupPose, t: Float): PopupPose {
    fun lerp(a: Float, b: Float) = a + (b - a) * t
    return PopupPose(lerp(from.alpha,to.alpha),lerp(from.sx,to.sx),lerp(from.sy,to.sy),
        lerp(from.travel,to.travel),lerp(from.backdrop,to.backdrop))
}

@Composable
private fun popupMotion(visible: Boolean, right: Boolean, bottom: Boolean, finished: () -> Unit): State<PopupMotion> {
    val preferences = PopupPreferences.current
    val animated = preferences.optBoolean("motion",true) && LocalInputModeManager.current.inputMode != InputMode.Keyboard
    val jelly = preferences.optString("themeStyle","tml") == "liquid"
    val initial = if (jelly) PopupPose(0f,.30f,if (right) .40f else .34f,1f,0f) else PopupPose(0f,.98f,.98f,1f,0f)
    val motion = remember { mutableStateOf(PopupMotion(if (animated) initial else PopupPose(), right,bottom,jelly)) }
    val complete by rememberUpdatedState(finished)
    LaunchedEffect(visible,animated,jelly,right,bottom) {
        val start = motion.value.pose
        val end = if (visible) PopupPose() else if (jelly) PopupPose(0f,.16f,.18f,1f,0f) else initial
        val duration = if (jelly) (if (visible) 420 else 350) else if (visible) 190 else 150
        fun set(pose: PopupPose) { motion.value = PopupMotion(pose,right,bottom,jelly) }
        if (animated) animate(0f,1f, animationSpec = tween(duration, easing = LinearEasing)) { t, _ ->
            val pose = when {
                !jelly -> mix(start,end,(if (visible) easeOut else easeIn).transform(t))
                visible && t < .54f -> mix(start,PopupPose(1f,1.024f,.985f),easeOut.transform(t/.54f))
                visible && t < .78f -> mix(PopupPose(1f,1.024f,.985f),PopupPose(1f,.994f,1.01f),easeOut.transform((t-.54f)/.24f))
                visible -> mix(PopupPose(1f,.994f,1.01f),end,easeOut.transform((t-.78f)/.22f))
                t < .16f -> mix(start,PopupPose(1f,1.013f,.982f),easeIn.transform(t/.16f))
                else -> mix(PopupPose(1f,1.013f,.982f),end,easeIn.transform((t-.16f)/.84f))
            }
            val shade = if (visible) start.backdrop + (1f-start.backdrop)*easeOut.transform((t*duration/180f).coerceIn(0f,1f))
                else start.backdrop * (1f-easeIn.transform(t))
            set(pose.copy(backdrop = shade))
        } else set(end)
        if (!visible) complete()
    }
    return motion
}

@Composable
internal fun EditorPanelPresence(panel: String, content: @Composable (String, Modifier) -> Unit) {
    // The web editor has separate retained surfaces for palette, inspector/selection and menu.
    for (surface in listOf("add", "inspector", "view")) key(surface) {
        val visible = if (surface == "inspector") panel.isNotEmpty() && panel != "add" && panel != "view" else panel == surface
        var previous by remember { mutableStateOf("") }
        if (visible || previous.isNotEmpty()) {
            val displayed = if (visible) panel else previous
            SideEffect { if (visible) previous = displayed }
            val motion = popupMotion(visible, false, false) { previous = "" }
            content(displayed, Modifier.popupTransform(motion, TransformOrigin.Center).blockPopupInput(!visible))
        }
    }
}

private fun Modifier.popupTransform(motion: State<PopupMotion>, pivot: TransformOrigin) = graphicsLayer {
    val frame = motion.value
    alpha = frame.pose.alpha
    scaleX = frame.pose.sx
    scaleY = frame.pose.sy
    transformOrigin = pivot
    translationX = if (frame.right) size.width * .2f * frame.pose.travel else 0f
    translationY = frame.pose.travel * when {
        frame.bottom -> size.height*.2f
        frame.right -> 0f
        frame.jelly -> 9.dp.toPx()
        else -> size.height*.05f
    }
}

internal fun Modifier.blockPopupInput(blocked: Boolean): Modifier = if (!blocked) this else
    clearAndSetSemantics {}.onPreviewKeyEvent { true }.pointerInput(Unit) {
        awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
    }

@Composable
internal fun LauncherSelectMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    var retained by remember { mutableStateOf(false) }
    if (!expanded && !retained) return
    SideEffect { if (expanded) retained = true }
    val motion = popupMotion(expanded, false, false) { retained = false }
    val density = LocalDensity.current
    val margin = with(density) { 5.dp.roundToPx() }
    var above by remember { mutableStateOf(false) }
    val position = remember(margin) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val below = anchorBounds.bottom + margin
                val over = anchorBounds.top - margin - popupContentSize.height
                above = below + popupContentSize.height > windowSize.height - margin && over >= margin
                val x = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left else anchorBounds.right-popupContentSize.width
                return IntOffset(x.coerceIn(0,(windowSize.width-popupContentSize.width).coerceAtLeast(0)),
                    (if (above) over else below).coerceIn(0,(windowSize.height-popupContentSize.height).coerceAtLeast(0)))
            }
        }
    }
    Popup(popupPositionProvider = position, onDismissRequest = { if (expanded) onDismissRequest() }, properties = PopupProperties(focusable = true)) {
        val focus = LocalFocusManager.current
        val liquid = LocalLauncherSkin.current == "liquid"
        val shape = if (liquid) GlassSquircleShape(20.dp) else androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
        val surface = if (liquid) Modifier.launcherGlass(GlassRole.Popup, 20.dp)
            else Modifier.background(MaterialTheme.colorScheme.surface,shape).border(1.dp,MaterialTheme.colorScheme.outlineVariant,shape)
        Column(modifier.width(IntrinsicSize.Max).widthIn(min = 120.dp, max = 350.dp).heightIn(max = 330.dp)
            .popupTransform(motion, TransformOrigin(0f,if (above) 1f else 0f))
            .clip(shape).then(surface).blockPopupInput(!expanded)
            .verticalScroll(rememberScrollState()).padding(4.dp).onPreviewKeyEvent {
                if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                    Key.DirectionDown -> focus.moveFocus(FocusDirection.Next)
                    Key.DirectionUp -> focus.moveFocus(FocusDirection.Previous)
                    else -> false
                }
            }, content = content)
    }
}
