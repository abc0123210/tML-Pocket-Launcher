package app.com.tmlpocket.feature.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.util.Base64
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal data class SharedPack(val name: String, val mods: List<String>)
private val modId = Regex("[A-Za-z0-9_]+")
private const val shareFlags = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

private fun normalized(name: String, ids: List<String>): SharedPack {
    val mods = ids.map(String::trim).filter(String::isNotEmpty).distinct()
    require(name.isNotBlank() && mods.size in 1..200 && mods.all(modId::matches)) { "模组包名称或清单无效" }
    return SharedPack(name.trim().take(80), mods)
}

private fun encode(pack: SharedPack): String {
    val valid = normalized(pack.name, pack.mods)
    val json = params("n" to valid.name, "m" to JSONArray(valid.mods)).toString()
    return "TMLP1:" + Base64.encodeToString(json.toByteArray(), shareFlags)
}

private fun decode(raw: String): SharedPack {
    val input = raw.trim()
    val token = when {
        input.startsWith("TMLP1:") -> try {
            Base64.decode(input.substring(6), shareFlags).toString(Charsets.UTF_8)
        } catch (_: IllegalArgumentException) { error("分享码格式无效或已损坏") }
        input.startsWith("{") || input.startsWith("[") -> input
        else -> error("分享码应以 TMLP1: 开头或为模组 JSON 清单")
    }
    val data = try { JSONTokener(token).nextValue() }
        catch (_: org.json.JSONException) { error("分享码格式无效或已损坏") }
    val obj = data as? JSONObject
    val mods = data as? JSONArray ?: obj?.optJSONArray("m") ?: obj?.optJSONArray("mods") ?: error("分享码缺少模组清单")
    val name = ((obj?.opt("n") as? String) ?: (obj?.opt("name") as? String)).orEmpty().ifBlank { "Shared Modpack" }
    return normalized(name, (0 until mods.length()).mapNotNull { mods.opt(it) as? String })
}

private fun shareQr(code: String): ImageBitmap? {
    if (code.length > 230) return null
    val matrix = Encoder.encode(code, ErrorCorrectionLevel.L, mapOf(EncodeHintType.QR_MASK_PATTERN to 0)).matrix
    val side = matrix.width + 8
    val pixels = IntArray(side * side) { android.graphics.Color.WHITE }
    for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
        if (matrix.get(x, y).toInt() == 1) pixels[(y + 4) * side + x + 4] = 0xff111111.toInt()
    }
    return android.graphics.Bitmap.createBitmap(pixels, side, side, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
internal fun SharePackDialog(ui: LauncherUi, pack: SharedPack, close: () -> Unit) {
    val code = remember(pack) { runCatching { encode(pack) }.getOrNull() }
    if (code == null) {
        LauncherAlertDialog(close, { LibraryButton(ui.t("关闭"), onClick = close) }, title = { Text(ui.t("无法生成分享码")) },
            text = { Text(ui.t("模组包名称或清单无效")) })
        return
    }
    val bitmap = remember(code) { shareQr(code) }
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    LauncherAlertDialog(close, title = { Text(ui.t("分享模组包 · {name}").replace("{name}", pack.name)) }, text = {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(ui.t("好友粘贴分享码或扫码即可一键下载并同步相同模组清单"))
            if (bitmap != null) Image(bitmap, ui.t("模组包分享二维码"), Modifier.size(196.dp)
                .background(Color.White, RoundedCornerShape(10.dp)).padding(6.dp), filterQuality = FilterQuality.None)
            else Text(ui.t("模组数量较多，二维码容量不足，请直接复制下方分享码发送给好友。"), fontSize = 12.sp)
            SelectionContainer {
                Text(code, Modifier.fillMaxWidth().heightIn(max = 96.dp).background(Color.Gray.copy(alpha = .14f), RoundedCornerShape(8.dp))
                    .verticalScroll(rememberScrollState()).padding(8.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }
    }, dismissButton = { LibraryButton(ui.t("关闭"), onClick = close) }, confirmButton = {
        LauncherButton({
            clipboard.setPrimaryClip(ClipData.newPlainText(pack.name, code))
            ui.notify("已复制模组包分享码")
        }, highlighted = true) { Text(ui.t("复制分享码")) }
    })
}

@Composable
internal fun ImportShareCodeDialog(ui: LauncherUi, installed: Set<String>, close: () -> Unit) {
    val queue = LocalStoreDownloads.current
    var raw by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val result = remember(raw) { if (raw.isBlank()) null else runCatching { decode(raw) } }
    val pack = result?.getOrNull()
    val missing = pack?.mods.orEmpty().filterNot { it.lowercase() in installed }
    LauncherAlertDialog({ if (!busy) close() }, fullScreenImport = true, title = { Text(ui.t("输入联机模组包分享码")) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(ui.t("粘贴好友发送的 TMLP1: 分享码，自动保存预设并下载缺失的工坊模组"))
            OutlinedTextField(raw, { raw = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
                label = { Text(ui.t("分享码或 JSON")) }, placeholder = { Text(ui.t("粘贴 TMLP1:... 分享码")) })
            result?.exceptionOrNull()?.let { Text(ui.t(it.message.orEmpty()), color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            if (pack != null) {
                Text(pack.name + " · " + ui.t("{count} 个模组").replace("{count}", pack.mods.size.toString()))
                Text(if (missing.isEmpty()) ui.t("全部模组已安装，导入后将立即启用该联机清单。")
                    else ui.t("缺少 {count} 个模组，导入后将自动加入工坊下载队列：").replace("{count}", missing.size.toString()) +
                        missing.take(8).joinToString(", ") + (if (missing.size > 8) " (+%d)".format(missing.size - 8) else ""), fontSize = 12.sp)
            }
        }
    }, dismissButton = { LibraryButton(ui.t("取消"), !busy, close) }, confirmButton = {
        LauncherButton({
            if (pack != null) {
                busy = true
                ui.run {
                    try {
                        ui.request("packs.save", params("name" to pack.name, "mods" to JSONArray(pack.mods)))
                        if (missing.isEmpty()) {
                            ui.request("packs.apply", params("name" to pack.name))
                            ui.notify(ui.t("已导入并启用模组包 {name}").replace("{name}", pack.name))
                        } else {
                            missing.forEach { id -> queue.enqueue("workshop.download", params("appId" to 1281930, "expectedMod" to id, "title" to id), id, ui.t("tModLoader 创意工坊")) }
                            ui.notify(ui.t("已保存 {name}，正在下载 {count} 个缺失模组，完成后点击应用即可")
                                .replace("{name}", pack.name).replace("{count}", missing.size.toString()))
                        }
                        close()
                    } finally { busy = false }
                }
            }
        }, enabled = pack != null && !busy, highlighted = true) {
            Text(ui.t(if (missing.isEmpty()) "导入并立即启用" else "保存并下载缺失模组"))
        }
    })
}
