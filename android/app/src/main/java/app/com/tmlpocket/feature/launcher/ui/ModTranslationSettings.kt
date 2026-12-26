package app.com.tmlpocket.feature.launcher.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.com.tmlpocket.feature.installation.domain.TranslationExportStore.Kind
import app.com.tmlpocket.feature.installation.domain.TranslationExportStore.Snapshot
import app.com.tmlpocket.feature.launcher.CorrectionRow
import app.com.tmlpocket.feature.launcher.ImportPreview
import app.com.tmlpocket.feature.launcher.InstalledModTranslator
import app.com.tmlpocket.feature.launcher.TranslationFailure
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.TranslationTitle
import app.com.tmlpocket.feature.mods.WorkshopCorrection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

private enum class TranslationOverlay { Import, CorrectionsImport, Delete, Edit, Clear, Target, Manage, ExportPack, Preview }

private fun LauncherUi.translationLanguageName(code: String): String = t(when (code) {
    "zh-Hans" -> "Simplified Chinese"
    "ru" -> "Russian"
    "es" -> "Spanish"
    "pt" -> "Portuguese"
    "en" -> "English"
    else -> code
})

/** Hosts translation settings overlays while Rust owns the surrounding settings page. */
@Composable
internal fun TranslationPackageHost(ui: LauncherUi, cfg: RustSettingsState) {
    val service = InstalledModTranslator.get(LocalContext.current)
    val state by service.state.collectAsState()
    val scope = rememberCoroutineScope()
    var overlay by rememberSaveable { mutableStateOf<TranslationOverlay?>(null) }
    val preview by service.pendingReview.collectAsState()
    LaunchedEffect(preview?.operationId, cfg.translationBusy, overlay) {
        if (!cfg.translationBusy) {
            if (preview != null && overlay == null) overlay = TranslationOverlay.Preview
            if (preview == null && overlay == TranslationOverlay.Preview) overlay = null
        }
    }
    var correctionRows by remember { mutableStateOf<List<CorrectionRow>>(emptyList()) }
    var editingRow by remember { mutableStateOf<CorrectionRow?>(null) }
    var correctionFilter by rememberSaveable { mutableStateOf("all") }
    var correctionQuery by rememberSaveable { mutableStateOf("") }
    SideEffect {
        cfg.translationPackage = state
        cfg.overlayTranslation = overlay != null
    }
    fun message(error: Exception) {
        val key = (error as? TranslationFailure)?.key ?: "Translation package unavailable"
        ui.notify(ui.t(key))
    }
    fun runOperation(action: suspend () -> Unit) {
        if (cfg.translationBusy) return
        cfg.translationBusy = true
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message(failure) }
            finally { cfg.translationBusy = false }
        }
    }
    val startExport = rememberTranslationExport(ui, service, cfg, overlay == null && preview == null, ::runOperation)
    val playing = ui.launching || ui.state.optBoolean("gameRunning")
    SideEffect { service.setPlaying(playing) }
    // setLauncherLanguage initializes the service under its startup mutex. Do not race two recoveries.
    LaunchedEffect(service, ui.language) {
        try { service.setLauncherLanguage(ui.language) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { message(failure) }
    }
    LaunchedEffect(cfg.translationAction) {
        val action = cfg.translationAction
        if (action.isEmpty()) return@LaunchedEffect
        cfg.translationAction = ""
        if (overlay != null || cfg.translationBusy) return@LaunchedEffect
        overlay = when (action) {
            "translation.import" -> TranslationOverlay.Import
            "translation.importCorrections" -> TranslationOverlay.CorrectionsImport
            "translation.delete" -> if (state.installed) TranslationOverlay.Delete else null
            "translation.edit" -> if (state.installed || state.managedLanguage in state.managedLanguages) TranslationOverlay.Edit else null
            "translation.clear" -> TranslationOverlay.Clear
            "translation.target" -> TranslationOverlay.Target
            "translation.manage" -> TranslationOverlay.Manage
            "translation.exportPack" -> if (state.installed) TranslationOverlay.ExportPack else null
            "translation.export" -> {
                if (state.counts.values.sum() == 0) ui.notify(ui.t("No saved corrections"))
                else startExport(state.managedLanguage, false)
                null
            }
            "translation.on", "translation.off" -> { runOperation { service.enable(action == "translation.on") }; null }
            else -> null
        }
    }
    val dismiss = { if (overlay != TranslationOverlay.Preview) overlay = null }
    when (overlay) {
        TranslationOverlay.Import, TranslationOverlay.CorrectionsImport -> {
            val correctionsOnly = overlay == TranslationOverlay.CorrectionsImport
            LibraryFilePicker(ui, if (correctionsOnly) "translation-corrections" else "translation", dismiss) { files, _ ->
                if (cfg.translationBusy) error("Processing…")
                cfg.translationBusy = true
                try {
                    if (correctionsOnly) service.prepareCorrectionsImport(files, state.managedLanguage)
                    else service.preparePackageImport(files)
                    overlay = TranslationOverlay.Preview
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { message(failure) }
                finally { cfg.translationBusy = false }
            }
        }
        TranslationOverlay.Target -> LanguageChoiceDialog(ui, "Target language", state.targetChoice.ifBlank { "follow" }, allowFollow = true, onDismiss = dismiss) { choice ->
            dismiss(); runOperation { service.setTargetChoice(if (choice == "follow") "" else choice) }
        }
        TranslationOverlay.Manage -> LanguageChoiceDialog(ui, "Currently managing", state.managedLanguage, allowFollow = false, onDismiss = dismiss) { language ->
            dismiss(); runOperation { service.setManagedLanguage(language) }
        }
        TranslationOverlay.Preview -> preview?.let { value ->
            var manageImportedLanguage by rememberSaveable(value.operationId) { mutableStateOf(true) }
            val askManage = value.fullPack && value.language != state.managedLanguage
            ImportPreviewDialog(ui, value, askManage, manageImportedLanguage, cfg.translationBusy,
                onManageChoice = { manageImportedLanguage = it }, onCancel = {
                    runOperation { service.cancel(value.operationId) }
                }, onConfirm = {
                    runOperation {
                        val refreshed = service.commit(value, manageImportedLanguage)
                        if (refreshed != null) ui.notify(ui.t("Preview expired. Review the changes again."))
                        else {
                            overlay = null
                            ui.notify(ui.t(if (value.fullPack) "Translation package imported" else "Corrections imported"))
                        }
                    }
                })
        }
        TranslationOverlay.ExportPack -> LauncherAlertDialog(onDismissRequest = dismiss,
            title = { Text(ui.t("Export translation package?")) },
            text = { Text(ui.t("Full package export includes resources, original text, and your corrections.")) },
            confirmButton = { Button(onClick = { dismiss(); startExport(state.managedLanguage, true) }) { Text(ui.t("Export translation package")) } },
            dismissButton = { TextButton(onClick = dismiss) { Text(ui.t("Cancel")) } })
        TranslationOverlay.Edit -> {
            LaunchedEffect(state.managedLanguage, state.revision) { correctionRows = service.corrections(state.managedLanguage) }
            if (editingRow == null) CorrectionListDialog(ui, correctionRows, correctionFilter, correctionQuery,
                onFilter = { correctionFilter = it }, onQuery = { correctionQuery = it }, onClose = dismiss,
                onEdit = { editingRow = it })
            else CorrectionEditorDialog(ui, editingRow!!, onClose = { editingRow = null }, onSave = { row ->
                runOperation { service.saveCorrection(row); correctionRows = service.corrections(state.managedLanguage); editingRow = null }
            }, onReset = { row -> runOperation { service.resetCorrection(row); correctionRows = service.corrections(state.managedLanguage); editingRow = null } })
        }
        TranslationOverlay.Clear -> ConfirmTranslationAction(ui, "Clear cached translations? Your corrections will be kept.", "Delete", dismiss) {
            runOperation { service.clearAutomaticCache(state.managedLanguage) }
        }
        TranslationOverlay.Delete -> ConfirmTranslationAction(ui,
            ui.t("Remove installed translation package for {language}? Your corrections will be kept.")
                .replace("{language}", ui.translationLanguageName(state.managedLanguage)), "Delete", dismiss) {
            runOperation { service.removePack(state.managedLanguage) }
        }
        null -> Unit
    }
}

/** The picker callback is bound to the exact private snapshot, not the current management language. */
@Composable
private fun rememberTranslationExport(
    ui: LauncherUi,
    service: InstalledModTranslator,
    cfg: RustSettingsState,
    canPrompt: Boolean,
    runOperation: (suspend () -> Unit) -> Unit,
): (String, Boolean) -> Unit {
    val pending by service.pendingExport.collectAsState()
    // Retain the launch token across rotation. A restarted process must ask for a new destination.
    var picking by rememberSaveable(stateSaver = TranslationDocument.pickerState) { mutableStateOf<String?>(null) }
    var deferred by remember { mutableStateOf(false) }
    fun receive(uri: Uri?, kind: TranslationDocument) {
        val expected = picking ?: return
        if (!kind.matches(expected)) return
        picking = null
        if (uri != null && pending?.filename == expected) runOperation {
            service.deliverExport(expected, uri)
            ui.notify(ui.t(if (kind == TranslationDocument.PACK) "Translation package exported" else "Corrections exported"))
        }
    }
    val corrections = rememberLauncherForActivityResult(TranslationDocument.CORRECTIONS.contract) {
        receive(it, TranslationDocument.CORRECTIONS)
    }
    val packages = rememberLauncherForActivityResult(TranslationDocument.PACK.contract) {
        receive(it, TranslationDocument.PACK)
    }
    val backups = rememberLauncherForActivityResult(TranslationDocument.BACKUP.contract) {
        receive(it, TranslationDocument.BACKUP)
    }
    fun choose(snapshot: Snapshot) {
        if (picking != null) return
        picking = snapshot.filename
        try {
            when (snapshot.kind) {
                Kind.PACK -> packages.launch(TranslationDocument.PACK.nameFor(snapshot.language))
                Kind.CORRECTIONS -> corrections.launch(TranslationDocument.CORRECTIONS.nameFor(snapshot.language))
                Kind.BACKUP -> backups.launch(TranslationDocument.BACKUP.nameFor(snapshot.language))
            }
        } catch (_: android.content.ActivityNotFoundException) {
            picking = null
            ui.notify(ui.t("Translation package unavailable"))
        }
    }
    val snapshot = pending
    if (snapshot != null && picking == null && !cfg.translationBusy && canPrompt && !deferred) {
        LauncherAlertDialog(
            onDismissRequest = { deferred = true },
            title = { Text(ui.t(if (snapshot.kind == Kind.PACK) "Export translation package" else "Export corrections")) },
            text = {
                val message = if (snapshot.kind == Kind.BACKUP) {
                    "Corrections for {language} exceed one file. Save a ZIP of JSONL parts. Unzip it and import selected parts within the limit."
                } else "A private copy for {language} is ready. Choose a new file to retry, or discard the copy."
                Text(ui.t(message).replace("{language}", ui.translationLanguageName(snapshot.language)))
            },
            confirmButton = { Button(onClick = { choose(snapshot) }) {
                Text(ui.t(if (snapshot.kind == Kind.BACKUP) "Save" else "Retry"))
            } },
            dismissButton = { TextButton(onClick = {
                runOperation { service.discardExport(snapshot.filename) }
            }) { Text(ui.t("Discard")) } },
        )
    }
    return { language, complete ->
        deferred = false
        if (pending == null && picking == null) runOperation {
            val prepared = service.prepareExport(language, complete)
            // Explain a split recovery backup before opening a ZIP destination picker.
            if (prepared.kind != Kind.BACKUP) choose(prepared)
        }
    }
}

@Composable
private fun LanguageChoiceDialog(ui: LauncherUi, title: String, selected: String, allowFollow: Boolean, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    val service = InstalledModTranslator.get(LocalContext.current)
    val state by service.state.collectAsState()
    val choices = buildList {
        if (allowFollow) add("follow")
        if (allowFollow) addAll(state.installedLanguages) else addAll(state.managedLanguages + state.managedLanguage)
    }.distinct()
    LauncherAlertDialog(onDismissRequest = onDismiss, title = { Text(ui.t(title)) }, text = {
        Column {
            choices.forEach { code ->
                val label = if (code == "follow") ui.t("Follow launcher") else ui.translationLanguageName(code)
                Row(Modifier.fillMaxWidth().clickable { onChoose(code) }.padding(vertical = 10.dp)) {
                    RadioButton(selected == code || (code == "follow" && selected.isBlank()), onClick = { onChoose(code) })
                    Text(label, Modifier.padding(start = 8.dp, top = 12.dp))
                }
            }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text(ui.t("Close")) } })
}

@Composable
private fun ImportPreviewDialog(
    ui: LauncherUi,
    preview: ImportPreview,
    askManage: Boolean,
    manageImportedLanguage: Boolean,
    busy: Boolean,
    onManageChoice: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    var acceptInvalid by rememberSaveable(preview.operationId) { mutableStateOf(false) }
    var confirmLegacy by rememberSaveable(preview.operationId) { mutableStateOf(false) }
    LauncherAlertDialog(onDismissRequest = { if (!busy) onCancel() },
        title = { Text(ui.t("Review import")) },
        text = {
            key(preview.operationId) {
                LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    item {
                        if (askManage) {
                            Text(ui.t("This package is for {language}. Your translation target and launcher language will not change.")
                                .replace("{language}", ui.translationLanguageName(preview.language)))
                            Row(Modifier.fillMaxWidth().clickable { onManageChoice(true) }) {
                                RadioButton(manageImportedLanguage, { onManageChoice(true) })
                                Text(ui.t("Install and manage this language"), Modifier.padding(top = 12.dp))
                            }
                            Row(Modifier.fillMaxWidth().clickable { onManageChoice(false) }) {
                                RadioButton(!manageImportedLanguage, { onManageChoice(false) })
                                Text(ui.t("Install only; keep current management language"), Modifier.padding(top = 12.dp))
                            }
                        }
                        if (preview.legacyLanguage) Row(Modifier.clickable { confirmLegacy = !confirmLegacy }) {
                            Checkbox(confirmLegacy, { confirmLegacy = it })
                            Text(ui.t("This older correction file has no language field. Confirm that it belongs to this language."), Modifier.padding(top = 12.dp))
                        }
                        Text(ui.translationLanguageName(preview.language))
                        if (preview.replacing) Text(ui.t("This will replace the installed translation resources."))
                        Text(ui.t("Local corrections not listed here will be kept."))
                        Text("${ui.t("Added")}: ${preview.added}")
                        Text("${ui.t("Overwritten")}: ${preview.overwritten}")
                        Text("${ui.t("Identical")}: ${preview.identical}")
                        Text("${ui.t("Invalid rows")}: ${preview.invalid}")
                        Text("${ui.t("Duplicate rows")}: ${preview.duplicates}")
                    }
                    items(preview.differences) { (before, after) ->
                        HorizontalDivider()
                        val kind = when (after.kind) {
                            "title" -> "Mod name"
                            "full" -> "Full description correction"
                            "global" -> "Global"
                            else -> "Passages"
                        }
                        Text(listOf(ui.t(kind), after.workshopId).filter(String::isNotEmpty).joinToString(" · "))
                        if (before != null && before.source != after.source) Text("${ui.t("Previous source")}: ${before.source}")
                        Text(after.source, style = MaterialTheme.typography.bodySmall)
                        Text("${before?.target ?: ui.t("New correction")} → ${after.target}", color = MaterialTheme.colorScheme.primary)
                    }
                    if (preview.invalid > 0 && !preview.fullPack) item {
                        Row(Modifier.clickable { acceptInvalid = !acceptInvalid }) {
                            Checkbox(acceptInvalid, { acceptInvalid = it }); Text(ui.t("Skip invalid rows and continue?"), Modifier.padding(top = 12.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { Button(enabled = !busy && (!preview.legacyLanguage || confirmLegacy) &&
            (preview.invalid == 0 || (!preview.fullPack && acceptInvalid)), onClick = onConfirm) { Text(ui.t("Import")) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onCancel) { Text(ui.t("Cancel")) } })
}

@Composable
private fun CorrectionListDialog(
    ui: LauncherUi,
    rows: List<CorrectionRow>,
    filter: String,
    query: String,
    onFilter: (String) -> Unit,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    onEdit: (CorrectionRow) -> Unit,
) {
    val visible = rows.filter { row ->
        (filter == "all" || row.kind == filter) &&
            (query.isBlank() || row.source.contains(query, true) || row.target.contains(query, true) || row.workshopId.contains(query))
    }
    LauncherPopup(onDismissRequest = onClose) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row { Text(ui.t("Correct a translation"), Modifier.weight(1f)); TextButton(onClick = onClose) { Text(ui.t("Close")) } }
            OutlinedTextField(query, onQuery, Modifier.fillMaxWidth(), label = { Text(ui.t("Search corrections")) }, singleLine = true)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("all" to "All", "title" to "Names", "full" to "Full descriptions", "segment" to "Passages", "global" to "Global")
                    .forEach { (id, label) -> FilterChip(selected = filter == id, onClick = { onFilter(id) }, label = { Text(ui.t(label)) }) }
            }
            if (visible.isEmpty()) Text(ui.t(if (rows.isEmpty()) "No saved corrections" else "No matching corrections"))
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(visible, key = { "${it.kind}:${it.workshopId}:${it.source}" }) { row ->
                    Column(Modifier.fillMaxWidth().clickable { onEdit(row) }.padding(vertical = 9.dp)) {
                        Text(ui.t(when (row.kind) { "title" -> "Mod name"; "full" -> "Full description correction"; "global" -> "Global"; else -> "Mod description" }))
                        if (row.kind == "global") Text(ui.t("This affects every exact match everywhere."), style = MaterialTheme.typography.bodySmall)
                        Text(row.source, maxLines = 3)
                        Text(row.target, color = MaterialTheme.colorScheme.primary, maxLines = 3)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun CorrectionEditorDialog(ui: LauncherUi, original: CorrectionRow, onClose: () -> Unit, onSave: (CorrectionRow) -> Unit, onReset: (CorrectionRow) -> Unit) {
    var target by remember(original) { mutableStateOf(original.target) }
    val overLimit = remember(original.kind, target) {
        original.kind == "full" && WorkshopCorrection.exceedsLimit(target)
    }
    var showSource by rememberSaveable(original) { mutableStateOf(original.kind == "full") }
    var confirmReset by remember { mutableStateOf(false) }
    LauncherPopup(onDismissRequest = onClose) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(ui.t("Correct a translation"), style = MaterialTheme.typography.titleMedium)
            Row { TextButton(onClick = { showSource = !showSource }) { Text(ui.t("Show source text")) }; TextButton(onClick = onClose) { Text(ui.t("Cancel")) } }
            if (showSource) Text(original.source, maxLines = if (original.kind == "full") Int.MAX_VALUE else 6)
            if (original.kind == "global") Text(ui.t("This affects every exact match everywhere."))
            OutlinedTextField(target, { target = it }, Modifier.fillMaxWidth(), label = { Text(ui.t("Translation")) }, minLines = if (original.kind == "full") 8 else 2)
            if (overLimit) Text(ui.t("Correction text exceeds the 256 KiB limit."), color = MaterialTheme.colorScheme.error)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { confirmReset = true }) { Text(ui.t("Reset correction")) }
                TextButton(onClick = onClose) { Text(ui.t("Cancel")) }
                Button(enabled = !overLimit && target.isNotBlank(), onClick = { onSave(original.copy(target = target)) }) { Text(ui.t("Save")) }
            }
        }
    }
    if (confirmReset) LauncherAlertDialog(onDismissRequest = { confirmReset = false }, title = { Text(ui.t("Reset correction?")) },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(ui.t("Cancel")) } },
        confirmButton = { Button(onClick = { confirmReset = false; onReset(original) }) { Text(ui.t("Reset correction")) } })
}

@Composable
private fun ConfirmTranslationAction(ui: LauncherUi, title: String, confirm: String, dismiss: () -> Unit, action: () -> Unit) {
    LauncherAlertDialog(onDismissRequest = dismiss, title = { Text(ui.t(title)) },
        confirmButton = { Button(onClick = { dismiss(); action() }) { Text(ui.t(confirm)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(ui.t("Cancel")) } })
}

internal data class TranslationResult(
    val values: Map<String, String> = emptyMap(), val pending: Boolean = false,
    val titles: Map<TranslationTitle, String> = emptyMap(),
    val scoped: Map<TranslationScope, Map<String, String>> = emptyMap(),
) {
    val hasTranslation get() = values.isNotEmpty() || titles.isNotEmpty() || scoped.isNotEmpty()
    fun title(input: TranslationTitle) = titles[input] ?: input.source
    fun text(scope: TranslationScope, source: String) = scoped[scope]?.get(source) ?: source
    fun label(original: Boolean): String = when {
        pending -> "Translating"
        !hasTranslation -> ""
        original -> "Show translation"
        else -> "Show original"
    }
    fun display(original: Boolean): Map<String, String> = if (original) emptyMap() else values
}

@Composable
internal fun rememberTranslationResult(
    ui: LauncherUi, texts: List<String>, context: TranslationScope = TranslationScope(),
): TranslationResult {
    val service = InstalledModTranslator.get(LocalContext.current)
    val state by service.state.collectAsState()
    val foreground by service.foreground.collectAsState()
    if (texts.isEmpty() || ui.launching || ui.state.optBoolean("gameRunning")) return TranslationResult()
    if (!foreground || !state.activeFor(ui.language)) return TranslationResult()
    val source = remember(texts, context) { context.translationSources(texts) }
    if (source.isEmpty()) return TranslationResult()
    return key(state.revision, state.effectiveTargetLanguage, context, source) {
        val revision = state.revision
        val result by produceState(TranslationResult(pending = true)) {
            val final = translateTextBatches(source, context, { batch, scope, preview ->
                service.translate(revision, batch, scope, preview)
            }) { value = TranslationResult(it, pending = true) }
            value = TranslationResult(final)
        }
        result
    }
}

internal fun TranslationScope.translationSources(texts: Collection<String>) = texts.distinct().filter { text ->
    (complete && scene == "overview" && text.isNotBlank()) || text.any { it in 'A'..'Z' || it in 'a'..'z' }
}

internal typealias TranslateTextBatch = suspend (List<String>, TranslationScope, (Map<String, String>) -> Unit) -> Map<String, String>

internal suspend fun translateTextBatches(
    source: List<String>, context: TranslationScope, translate: TranslateTextBatch,
    progress: (Map<String, String>) -> Unit,
): Map<String, String> {
    val ready = mutableMapOf<String, String>()
    try {
        val batches = source.chunked(24)
        batches.forEachIndexed { i, batch ->
            // Provisional values must not survive a failed batch or a final fallback to source.
            val translated = translate(batch, context) { immediate -> progress(ready + immediate) }
            ready.putAll(translated.filter { (a, b) -> a != b })
            if (i < batches.lastIndex) progress(ready.toMap())
        }
    } catch (_: TimeoutCancellationException) {
        return ready
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return ready
    }
    return ready
}
