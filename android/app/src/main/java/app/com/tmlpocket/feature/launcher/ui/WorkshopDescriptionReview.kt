package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.com.tmlpocket.feature.launcher.CorrectionRow
import app.com.tmlpocket.feature.launcher.InstalledModTranslator
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.WorkshopReview
import app.com.tmlpocket.feature.mods.WorkshopCorrection
import android.content.ClipData
import android.content.ClipboardManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DetailTranslationControls(val showCorrection: Boolean = false, val viewLabel: String = "", val canToggle: Boolean = false)

internal fun detailTranslationControls(
    enabled: Boolean, workshop: Boolean, overview: Boolean, original: Boolean,
    title: TranslationResult, body: TranslationResult, config: TranslationResult,
    description: TranslationResult = TranslationResult(),
): DetailTranslationControls {
    if (!enabled) return DetailTranslationControls()
    val correct = workshop && overview
    val pending = title.pending || body.pending || config.pending || description.pending
    val available = title.hasTranslation || body.hasTranslation || config.hasTranslation || description.hasTranslation
    val label = when { pending -> "Translating"; !available && !correct -> ""; original -> "Show translation"; else -> "Show original" }
    return DetailTranslationControls(correct, label, available && !pending)
}

private data class ReviewSelection(val kind: String, val source: String, val row: CorrectionRow? = null)

/** Frozen when the popup opens. Never persist a full document or a draft in a Bundle. */
internal data class WorkshopReviewSession(
    val scope: TranslationScope, val language: String, val title: String,
    val translatedTitle: String, val description: String, val complete: Boolean,
) {
    fun matches(current: TranslationScope, target: String) = scope.workshopId == current.workshopId &&
        scope.scene == current.scene && language == target
}

@Composable
internal fun WorkshopTranslationEditor(
    ui: LauncherUi, session: WorkshopReviewSession, contextChanged: Boolean,
    onClose: () -> Unit, onSaved: () -> Unit,
) {
    val (scope, language, title, translatedTitle, description, fullDescriptionAvailable) = session
    val service = InstalledModTranslator.get(LocalContext.current)
    val state by service.state.collectAsState()
    var passages by remember(description) { mutableStateOf<List<String>?>(null) }
    var selection by remember { mutableStateOf<ReviewSelection?>(null) }
    var rows by remember(scope.workshopId, language, state.revision) { mutableStateOf<List<CorrectionRow>>(emptyList()) }
    var dirty by remember(scope.workshopId, language) { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val fullActive = fullDescriptionAvailable && rows.any { it.kind == "full" }
    LaunchedEffect(scope.workshopId, language, state.revision, description) {
        val segments = withContext(Dispatchers.Default) { WorkshopReview.segments(description).distinct() }
        rows = service.workshopCorrections(language, scope.workshopId, segments)
        passages = segments
    }
    fun requestClose() {
        when {
            dirty -> confirmDiscard = true
            contextChanged || selection == null -> onClose()
            else -> selection = null
        }
    }
    LaunchedEffect(contextChanged) {
        if (contextChanged) {
            if (dirty) confirmDiscard = true else onClose()
        }
    }
    LauncherPopup(onDismissRequest = ::requestClose) {
        val current = selection
        if (passages == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (current == null) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(ui.t("Correct a translation"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = ::requestClose) { Text(ui.t("Cancel")) }
                }
                LazyColumn(Modifier.weight(1f, fill = false), state = listState) {
                    item {
                        CorrectionSourceRow(ui, "Mod name", title, rows.firstOrNull { it.kind == "title" }) {
                            selection = ReviewSelection("title", title, rows.firstOrNull { it.kind == "title" })
                        }
                        HorizontalDivider()
                        if (fullDescriptionAvailable) {
                            val full = rows.firstOrNull { it.kind == "full" }
                            val sourceChanged = full != null && full.source != WorkshopCorrection.normalizeNewlines(description)
                            CorrectionSourceRow(ui, "Full description correction", full?.source ?: description,
                                full, subtitle = buildList {
                                    if (full != null) add(ui.t("Full correction is active. Passage corrections are hidden until reset."))
                                    if (sourceChanged) add(ui.t("The original description changed. Your correction was kept."))
                                }.joinToString(" · ")) {
                                selection = ReviewSelection("full", WorkshopCorrection.normalizeNewlines(description), full)
                            }
                            HorizontalDivider()
                        }
                        if (fullActive) {
                            Text(ui.t("Full correction is active. Passage corrections are hidden until reset."), Modifier.padding(top = 10.dp),
                                color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                        } else {
                            Text(ui.t("Mod description"), Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge)
                            when { passages == null -> LinearProgressIndicator(Modifier.fillMaxWidth()); passages.orEmpty().isEmpty() -> Text(ui.t("No editable passages")); else -> Text(ui.t("Select an original passage")) }
                        }
                    }
                    if (!fullActive) items(passages.orEmpty()) { source ->
                        val row = rows.firstOrNull { it.kind == "segment" && it.source == source }
                        CorrectionSourceRow(ui, "Original English", source, row) { selection = ReviewSelection("segment", source, row) }
                        HorizontalDivider()
                    }
                    item {
                        val global = rows.filter { it.kind == "global" }
                        Text(ui.t("Global"), Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                        global.forEach { row -> CorrectionSourceRow(ui, "Global", row.source, row) { selection = ReviewSelection("global", row.source, row) } }
                        TextButton(onClick = { selection = ReviewSelection("global", "", null) }) { Text(ui.t("Add global correction")) }
                    }
                }
            }
        } else {
            key(current.kind, current.source) {
                WorkshopCorrectionEditor(ui, scope, current, translatedTitle, language,
                    contextChanged = contextChanged, onDirty = { dirty = true },
                    onCancel = ::requestClose, onSaved = onSaved)
            }
        }
    }
    if (confirmDiscard) LauncherAlertDialog(onDismissRequest = { confirmDiscard = false },
        title = { Text(ui.t("Discard unsaved correction?")) },
        confirmButton = { Button(onClick = { confirmDiscard = false; dirty = false; if (contextChanged) onClose() else selection = null }) { Text(ui.t("Discard")) } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(ui.t("Keep editing")) } })
}

@Composable
private fun CorrectionSourceRow(ui: LauncherUi, label: String, source: String, correction: CorrectionRow?, subtitle: String = "", onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(ui.t(label), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        Text(source, fontSize = 13.sp, maxLines = 5)
        if (correction != null) Text(correction.target, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 3)
        if (subtitle.isNotEmpty()) Text(subtitle, color = MaterialTheme.colorScheme.tertiary, fontSize = 12.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkshopCorrectionEditor(
    ui: LauncherUi, scope: TranslationScope, selection: ReviewSelection, translatedTitle: String, language: String,
    contextChanged: Boolean, onDirty: () -> Unit,
    onCancel: () -> Unit, onSaved: () -> Unit,
) {
    val service = InstalledModTranslator.get(LocalContext.current)
    val jobs = rememberCoroutineScope()
    val kind = selection.kind
    val source = selection.source
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val preview = if (!contextChanged && selection.row == null && kind in setOf("segment", "full")) {
        rememberTranslationResult(ui, listOf(source), scope.copy(complete = kind == "full"))
    } else null
    var edited by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(selection.row?.target ?: if (kind == "title") translatedTitle else "") }
    var sourceText by remember { mutableStateOf(source) }
    fun edit(value: String) {
        draft = value
        edited = true
        onDirty()
    }
    var expandedSource by rememberSaveable { mutableStateOf(kind == "full") }
    var saving by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(preview?.values?.get(source), selection.row) {
        if (!edited && selection.row == null && draft.isEmpty()) preview?.values?.get(source)?.let { draft = it }
    }
    fun save(reset: Boolean) {
        if (saving) return
        saving = true
        jobs.launch {
            try {
                if (reset) service.resetCorrection(checkNotNull(selection.row))
                else service.saveCorrection(CorrectionRow(language, kind, if (kind == "global") "" else scope.workshopId, sourceText, draft))
                onSaved()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                error = ui.t((failure as? app.com.tmlpocket.feature.launcher.TranslationFailure)?.key
                    ?: "Could not update this correction. Try again.")
            }
            finally { saving = false }
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(ui.t(when (kind) { "title" -> "Mod name"; "full" -> "Full description correction"; "global" -> "Global"; else -> "Original English" }), style = MaterialTheme.typography.labelLarge)
        if (contextChanged) Text("$language · ${scope.workshopId}", color = MaterialTheme.colorScheme.tertiary)
        if (kind == "full") {
            if (selection.row != null && selection.row.source != source) {
                Text(ui.t("The original description changed. Your correction was kept."), color = MaterialTheme.colorScheme.tertiary)
                if (expandedSource) {
                    Text(ui.t("Previous source"))
                    SelectionContainer { Text(selection.row.source, style = MaterialTheme.typography.bodySmall) }
                    Text(ui.t("Current source"))
                }
            }
            FlowRow {
                TextButton(onClick = { expandedSource = !expandedSource }) { Text(ui.t(if (expandedSource) "Hide source text" else "Show source text")) }
                TextButton(onClick = { clipboard?.setPrimaryClip(ClipData.newPlainText(ui.t("Original English"), source)) }) { Text(ui.t("Copy")) }
                TextButton(enabled = !saving, onClick = {
                    val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    if (text.isNullOrBlank()) error = ui.t("No text to paste")
                    else { edit(text); error = "" }
                }) { Text(ui.t("Paste full translation")) }
                TextButton(enabled = draft.isNotBlank(), onClick = { showPreview = !showPreview }) { Text(ui.t("Preview")) }
            }
            if (expandedSource) SelectionContainer { Text(sourceText, style = MaterialTheme.typography.bodySmall) }
        } else if (kind == "global") {
            OutlinedTextField(sourceText, { sourceText = it; onDirty() }, Modifier.fillMaxWidth(), readOnly = selection.row != null, label = { Text(ui.t("Original English")) })
            Text(ui.t("This affects every exact match everywhere."), color = MaterialTheme.colorScheme.tertiary)
        } else SelectionContainer { Text(sourceText, style = MaterialTheme.typography.bodyMedium) }
        if (kind != "global") Text(ui.t(if (kind == "title") "Only the translated name of this Workshop item will change. Keep all numbers." else "Applies only to matching text in this Workshop overview. Keep all numbers and symbols."), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(draft, { edit(it); error = "" }, enabled = !saving, label = { Text(ui.t("Translation")) }, modifier = Modifier.fillMaxWidth(), singleLine = kind == "title", minLines = if (kind == "full") 8 else 1, maxLines = if (kind == "title") 1 else Int.MAX_VALUE, placeholder = { if (preview?.pending == true) Text(ui.t("Translating")) })
        if (showPreview && kind == "full") {
            val accent = MaterialTheme.colorScheme.primary
            val dark = MaterialTheme.colorScheme.surface.isDarkSurface()
            Text(remember(draft, dark, accent) { formatTerrariaRichText(draft, dark, accent) })
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            TextButton(enabled = !saving && selection.row != null, onClick = { resetting = true }) { Text(ui.t("Reset correction")) }
            TextButton(enabled = !saving, onClick = onCancel) { Text(ui.t("Cancel")) }
            Button(enabled = !saving && draft.isNotBlank() && (kind != "global" || sourceText.isNotBlank()), onClick = { save(false) }) { Text(ui.t("Save")) }
        }
    }
    if (resetting) LauncherAlertDialog(onDismissRequest = { resetting = false }, title = { Text(ui.t("Reset correction?")) },
        dismissButton = { TextButton(onClick = { resetting = false }) { Text(ui.t("Cancel")) } },
        confirmButton = { Button(onClick = { resetting = false; save(true) }) { Text(ui.t("Reset correction")) } })
}
