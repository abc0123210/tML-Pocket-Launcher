package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.foundation.layout.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun LibraryPage(page: String, ui: LauncherUi) {
    key(page, ui.state.optString("activeInstance")) {
        when (page) {
            "games" -> LibraryGames(ui)
            "versions" -> LibraryCatalog(ui) { ui.navigate("installed-versions") }
            "installed-versions" -> LibraryVersions(ui)
            "instances" -> LibraryInstances(ui)
            "mods" -> LibraryMods(ui)
            "packs" -> LibraryPacks(ui)
            "textures" -> LibraryTextures(ui)
            "patches" -> LibraryPatches(ui)
            "backups" -> LibraryBackups(ui)
            "files" -> LibraryImports(ui)
        }
    }
}

internal fun JSONObject.libraryString(key: String): String = if (isNull(key)) "" else optString(key)

internal fun JSONArray?.libraryStrings(): List<String> =
    if (this == null) emptyList() else List(length()) { optString(it) }

internal fun librarySize(bytes: Long): String = when {
    bytes < 0 -> "—"
    bytes < 1024 -> "$bytes B"
    bytes < 1_048_576 -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1048576.0)
}

internal suspend fun LauncherUi.libraryCall(block: suspend () -> Unit) {
    try {
        block()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (failure: Exception) {
        notify(t(failure.localizedMessage ?: "操作失败，请刷新后重试。"))
    }
}

@Composable
internal fun LibraryList(content: LazyListScope.() -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        content = content,
    )
}

// resource-browser.css uses CSS ease on two independent transitions.
private val catalogEase = androidx.compose.animation.core.CubicBezierEasing(.25f, .1f, .25f, 1f)

@Composable
internal fun CatalogFold(expanded: Boolean, content: @Composable () -> Unit) {
    if (!LocalLauncherMotion.current) {
        if (expanded) content()
        return
    }
    val height = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntSize>(200, easing = catalogEase)
    val opacity = androidx.compose.animation.core.tween<Float>(180, easing = catalogEase)
    androidx.compose.animation.AnimatedVisibility(
        visible = expanded,
        enter = androidx.compose.animation.expandVertically(height, expandFrom = Alignment.Top) + androidx.compose.animation.fadeIn(opacity),
        exit = androidx.compose.animation.shrinkVertically(height, shrinkTowards = Alignment.Top) + androidx.compose.animation.fadeOut(opacity),
    ) {
        Box(Modifier.blockPopupInput(!expanded)) { content() }
    }
}

@Composable
internal fun CatalogLoading(label: String) {
    val rotation = if (LocalLauncherMotion.current) {
        androidx.compose.animation.core.rememberInfiniteTransition(label = "resource-spin").animateFloat(
            initialValue = 0f, targetValue = 360f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                androidx.compose.animation.core.tween(900, easing = androidx.compose.animation.core.LinearEasing)),
            label = "resource-spin angle")
    } else null
    Row(Modifier.heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(progress = { .25f },
            modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = (rotation?.value ?: 0f) - 45f },
            color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.outlineVariant,
            strokeWidth = 2.dp, strokeCap = androidx.compose.ui.graphics.StrokeCap.Butt, gapSize = 0.dp)
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun LibraryCard(title: String, detail: CharSequence = "", icon: (@Composable () -> Unit)? = null, headerAction: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit = {}) {
    val liquid = LocalLauncherSkin.current == "liquid"
    val cardShape = if (liquid) GlassSquircleShape(24.dp) else RoundedCornerShape(10.dp)
    Surface(modifier = Modifier.fillMaxWidth().then(if (liquid) Modifier.launcherGlass(GlassRole.Panel, 24.dp) else Modifier), shape = cardShape,
        border = if (liquid) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = if (liquid) Color.Transparent else MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = if (liquid) 14.dp else 10.dp, vertical = if (liquid) 11.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                icon?.invoke()
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    if (detail.isNotBlank()) {
                        val subtitle = detail as? AnnotatedString ?: AnnotatedString(detail.toString())
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                headerAction?.invoke()
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryActions(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        content()
    }
}

@Composable
internal fun LibraryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val liquid = LocalLauncherSkin.current == "liquid"
    val shape = if (liquid) androidx.compose.foundation.shape.CircleShape else RoundedCornerShape(12.dp)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = if (liquid) Modifier.launcherGlass(GlassRole.Control, 22.dp, capsule = true).then(if (enabled) Modifier.launcherGlassPress(22.dp, capsule = true) else Modifier) else Modifier,
        shape = shape,
        border = if (liquid) null else ButtonDefaults.outlinedButtonBorder(enabled),
        contentPadding = PaddingValues(horizontal = if (liquid) 13.dp else 9.dp, vertical = 4.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun LibrarySurfaceButton(text: String, selected: Boolean = false, enabled: Boolean = true,
    onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false, dropdown: Boolean = false, textColor: Color? = null) {
    val liquid = LocalLauncherSkin.current == "liquid"
    val shape = if (liquid) androidx.compose.foundation.shape.CircleShape else MaterialTheme.shapes.small
    val colors = MaterialTheme.colorScheme
    val edge = if (selected) colors.primary else colors.onSurface.copy(alpha = if (enabled) .8f else .38f)
    val surface = if (liquid) Modifier.launcherGlass(if (selected) GlassRole.Selected else GlassRole.Control, 22.dp, capsule = true).then(if (enabled) Modifier.launcherGlassPress(22.dp, capsule = true) else Modifier)
        else Modifier.shadow(2.dp, shape).clip(shape).background(colors.secondaryContainer).border(1.dp,edge,shape)
    val input = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(modifier.then(surface).clickable(interactionSource = input, indication = if (liquid) null else LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = if (compact) (if (liquid) 11.dp else 7.dp) else 14.dp), contentAlignment = Alignment.Center) {
        val style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelLarge
        val ink = (textColor ?: if (selected) colors.primary else colors.onSurface).copy(alpha = if (enabled) 1f else .48f)
        if (dropdown) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = style, color = ink, maxLines = 1)
            Icon(painterResource(app.com.tmlpocket.R.drawable.launcher_chevron), null, Modifier.size(12.dp).rotate(90f), tint = colors.onSurfaceVariant)
        } else Text(text, style = style, color = ink, maxLines = 1)
    }
}

@Composable
internal fun LibraryToggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label)
        LauncherSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun LibraryField(label: String, value: String, onValueChange: (String) -> Unit) {
    val liquid = LocalLauncherSkin.current == "liquid"
    OutlinedTextField(value = value, onValueChange = onValueChange, label = { Text(label) }, singleLine = true,
        shape = if (liquid) RoundedCornerShape(22.dp) else RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun LibraryChoice(label: String, selected: String, options: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        LibraryButton("$label · " + (options.firstOrNull { it.first == selected }?.second ?: selected)) { open = true }
        LauncherSelectMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onSelect(value) })
            }
        }
    }
}

@Composable
internal fun LibraryConfirm(ui: LauncherUi, label: String, title: String, message: String, enabled: Boolean = true, onConfirm: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    LibraryButton(ui.t(label), enabled) { open = true }
    if (open) LauncherAlertDialog(onDismissRequest = { open = false }, title = { Text(title) }, text = { Text(message) },
        confirmButton = { Button(enabled = enabled, onClick = { open = false; onConfirm() }) { Text(ui.t(label)) } },
        dismissButton = { TextButton(onClick = { open = false }) { Text(ui.t("取消")) } })
}

@Composable
internal fun LibraryDetails(ui: LauncherUi, title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    LibraryButton(ui.t("详情")) { open = true }
    if (open) LauncherAlertDialog(onDismissRequest = { open = false }, title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content) },
        confirmButton = { TextButton(onClick = { open = false }) { Text(ui.t("关闭")) } })
}
