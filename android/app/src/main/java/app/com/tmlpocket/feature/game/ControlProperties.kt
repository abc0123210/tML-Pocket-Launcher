package app.com.tmlpocket.feature.game

import app.com.tmlpocket.feature.launcher.ui.*

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun ControlProperties(
    ui: ControlUi,
    c: JSONObject,
    bounds: ControlBounds,
    aspect: Float,
    update: (JSONObject) -> Unit,
) {
    val saved = c.launcherData
    val style = c.paint ?: JSONObject()
    val size = c.num("Size", 1f).coerceAtLeast(.01f)
    val kind = c.kind
    val type = listOf("joystick", "button", "radialmenu")[kind]
    val data =
        saved
            ?: style.merged(
                "type" to type,
                "name" to c.controlName(ui),
                "shape" to style.optString("shape", "CIRCLE"),
                "width" to bounds.width * aspect / size,
                "height" to bounds.height / size,
            )
    fun change(vararg values: Pair<String, Any?>) = update(c.merged(*values))
    fun launcher(vararg changes: Pair<String, Any?>) {
        val next = data.merged(*changes)
        val binding = next.optString("keycode")
        val action = gameActions.indexOf(binding.removePrefix("ACTION_"))
        val nativeButton = kind == 1 && action >= 0 && !next.optBoolean("isToggle")
        next.put("nativeButton", nativeButton)
        change(
            "Action" to if (nativeButton) action else 32,
            "Launcher" to (c.optJSONObject("Launcher") ?: JSONObject()).merged("Data" to next),
            "X" to
                if (saved == null) (bounds.x - bounds.width / 2).coerceIn(0f, 1f)
                else c.num("X", .5f),
            "Y" to
                if (saved == null) (bounds.y - bounds.height / 2).coerceIn(0f, 1f)
                else c.num("Y", .5f),
        )
    }
    fun paint(vararg values: Pair<String, Any?>) {
        if (saved != null) launcher(*values, "paintOverTexture" to true)
        else
            change(
                "Appearance" to
                    (c.optJSONObject("Appearance") ?: JSONObject()).merged(
                        "Data" to data.merged(*values)
                    ),
                "CustomTexture" to null,
            )
    }
    fun nativeBinding(action: Int, key: String, mod: String): String =
        when (gameActions.getOrNull(action)) {
            "KeyboardKey" -> "NATIVE_KEYBOARD_" + key
            "ModKeybind" -> if (mod.isEmpty()) "ACTION_ModKeybind" else "TRIGGER_" + mod
            "Unbound",
            null -> "UNKNOWN"
            else -> "ACTION_" + gameActions[action]
        }
    val binding =
        saved?.optString("keycode")
            ?: nativeBinding(
                c.index("Action", gameActions),
                c.optString("KeyboardKey"),
                c.optString("ModKeybind"),
            )
    if (!data.has("keycode") && saved == null) data.put("keycode", binding)
    fun bind(value: String) {
        when {
            saved != null -> launcher("keycode" to value)
            value.startsWith("NATIVE_KEYBOARD_") ->
                change("Action" to 33, "KeyboardKey" to value.removePrefix("NATIVE_KEYBOARD_"))
            value.startsWith("ACTION_") ->
                change("Action" to gameActions.indexOf(value.removePrefix("ACTION_")))
            value == "UNKNOWN" -> change("Action" to 22)
            else -> launcher("keycode" to value)
        }
    }
    HorizontalDivider()
    LibraryField(ui.t("控件名称"), data.optString("name", c.controlName(ui))) {
        if (saved != null) change("Name" to it.take(64), "Launcher" to c.getJSONObject("Launcher").merged("Data" to saved.merged("name" to it.take(64)))) else change("Name" to it.take(64))
    }
    if (kind == 1) {
        ControlKeyMapping(ui, ui.t("按键映射"), binding, ::bind)
        if (binding == "ACTION_ModKeybind" || binding.startsWith("TRIGGER_")) {
            LibraryField(
                ui.t("模组按键标识"),
                if (binding.startsWith("TRIGGER_")) binding.removePrefix("TRIGGER_")
                else c.optString("ModKeybind"),
            ) {
                if (saved != null) launcher("keycode" to "TRIGGER_" + it)
                else change("ModKeybind" to it)
            }
        }
        LibraryChoice(
            ui.t("形状"),
            data.optString("shape", "RECTANGLE"),
            listOf("RECTANGLE" to ui.t("矩形"), "CIRCLE" to ui.t("圆形"), "POLYGON" to ui.t("多边形")),
        ) { shape ->
            if (shape == "POLYGON" && data.optJSONArray("polygonPoints").objects().size < 3)
                paint(
                    "shape" to shape,
                    "polygonPoints" to
                        JSONArray(
                            listOf(
                                params("x" to .5, "y" to 0),
                                params("x" to 1, "y" to .5),
                                params("x" to .5, "y" to 1),
                                params("x" to 0, "y" to .5),
                            )
                        ),
                )
            else paint("shape" to shape)
        }
        if (data.optString("shape") == "POLYGON") {
            val points = data.optJSONArray("polygonPoints").objects()
            points.forEachIndexed { index, point ->
                listOf("x", "y").forEach { axis ->
                    ControlRange(
                        ui.t("顶点 {number} {axis}")
                            .replace("{number}", "${index+1}")
                            .replace("{axis}", axis),
                        point.num(axis, .5f),
                        0f..1f,
                    ) { v ->
                        paint(
                            "polygonPoints" to
                                JSONArray(
                                    points.mapIndexed { i, p ->
                                        if (i == index) p.merged(axis to v) else p
                                    }
                                )
                        )
                    }
                }
                LibraryButton(ui.t("删除"), points.size > 3) {
                    paint("polygonPoints" to JSONArray(points.filterIndexed { i, _ -> i != index }))
                }
            }
            LibraryButton(ui.t("添加顶点"), points.size < 64) {
                paint("polygonPoints" to JSONArray(points + params("x" to .5, "y" to .5)))
            }
        }
        for ((field, label) in listOf("width" to "宽度", "height" to "高度")) {
            ControlRange(ui.t(label), data.num(field, .16f), .02f..1f) { value ->
                if (data.optBoolean("isSizeRatioLocked", true)) {
                    val other = if (field == "width") "height" else "width"
                    launcher(
                        field to value,
                        other to
                            (value * data.num(other, .16f) /
                                    data.num(field, .16f).coerceAtLeast(.005f))
                                .coerceIn(.005f, 3f),
                    )
                } else launcher(field to value)
            }
        }
        ControlToggle(ui.t("锁定宽高比"), data.optBoolean("isSizeRatioLocked", true)) {
            launcher("isSizeRatioLocked" to it)
        }
        ControlRange(ui.t("旋转"), data.num("rotation", 0f), -180f..180f) {
            launcher("rotation" to it)
        }
        if (data.optString("shape", "RECTANGLE") == "RECTANGLE")
            ControlRange(ui.t("圆角"), data.num("cornerRadius", 8f), 0f..80f) {
                paint("cornerRadius" to it)
            }
        ControlToggle(ui.t("游戏中可见"), data.optBoolean("isVisible", true)) {
            launcher("isVisible" to it)
        }
        ControlToggle(ui.t("点按切换按下状态"), data.optBoolean("isToggle", false)) {
            launcher("isToggle" to it)
        }
    }
    if (kind == 0) {
        if (saved == null) {
            LibraryChoice(
                ui.t("摇杆用途"),
                stickRoles[c.index("JoystickRole", stickRoles)],
                stickRoles.zip(listOf("移动", "瞄准", "钩爪", "无绑定").map(ui::t)),
            ) {
                change("JoystickRole" to stickRoles.indexOf(it), "TextureName" to "")
            }
        }
        if (data.optString("mode") != "MOUSE") {
            val directions =
                listOf("KEYBOARD_W", "KEYBOARD_D", "KEYBOARD_S", "KEYBOARD_A").mapIndexed { i, k ->
                    data.optJSONArray("joystickKeys")?.optString(i, k) ?: k
                }
            directions.forEachIndexed { i, key ->
                ControlKeyMapping(ui, ui.t(listOf("上", "右", "下", "左")[i]), key) { value ->
                    launcher(
                        "joystickKeys" to
                            JSONArray(directions.mapIndexed { j, k -> if (i == j) value else k })
                    )
                }
            }
        }
        ControlRange(ui.t("摇杆帽大小"), data.num("stickKnobSize", .36f), .05f..1f) {
            paint("stickKnobSize" to it)
        }
        ControlRange(ui.t("摇杆帽不透明度"), data.num("stickOpacity", .75f), 0f..1f) {
            paint("stickOpacity" to it)
        }
    }
    if (kind == 2) {
        val count = data.optInt("sectorCount", if (saved == null) 4 else 8).coerceIn(4, 12)
        val sectors =
            List(count) { i ->
                data.optJSONArray("sectors")?.optJSONObject(i)
                    ?: params(
                        "label" to "${i+1}",
                        "keycode" to
                            if (saved != null) "KEYBOARD_${i+1}"
                            else {
                                val actions = c.optJSONArray("RadialActions")
                                val act =
                                    actions?.opt(i)?.let {
                                        params("action" to it).index("action", gameActions, 22)
                                    } ?: 22
                                nativeBinding(
                                    act,
                                    c.optJSONArray("RadialKeyboardKeys")?.optString(i).orEmpty(),
                                    c.optJSONArray("RadialModKeybinds")?.optString(i).orEmpty(),
                                )
                            },
                    )
            }
        ControlRange(ui.t("轮盘扇区"), count.toFloat(), 4f..12f) {
            launcher("sectorCount" to it.roundToInt(), "sectors" to JSONArray(sectors))
        }
        sectors.forEachIndexed { index, sector ->
            ControlKeyMapping(
                ui,
                ui.t("扇区 {number} 绑定").replace("{number}", "${index+1}"),
                sector.optString("keycode"),
            ) { value ->
                launcher(
                    "sectorCount" to count,
                    "sectors" to
                        JSONArray(
                            sectors.mapIndexed { i, entry ->
                                if (i == index) entry.merged("keycode" to value) else entry
                            }
                        ),
                )
            }
        }
    }
    if (kind != 2) {
        ControlRange(ui.t("边框宽度"), data.num("strokeWidth", 1.5f), 0f..12f) {
            paint("strokeWidth" to it)
        }
        listOf(
                Triple("opacity", "背景不透明度", .35f),
                Triple("borderOpacity", "边框不透明度", .5f),
                Triple("textOpacity", "文字不透明度", .9f),
            )
            .forEach { (key, label, initial) ->
                ControlRange(ui.t(label), data.num(key, initial), 0f..1f) { paint(key to it) }
            }
        listOf(
                Triple("bgColor", "背景颜色", 0xff2a2a2a),
                Triple("strokeColor", "边框颜色", 0xffaaaaaa),
                Triple("textColor", "文字颜色", 0xffffffff),
            )
            .forEach { (key, label, initial) ->
                val current = data.optLong(key, initial) and 0xffffff
                var hex by remember(current) { mutableStateOf("#%06X".format(current)) }
                LibraryField(ui.t(label), hex) { input ->
                    hex = input.take(7)
                    hex.removePrefix("#")
                        .takeIf { it.length == 6 }
                        ?.toLongOrNull(16)
                        ?.let { value -> paint(key to (0xff000000 or value).toInt()) }
                }
            }
    }
    ControlRange(ui.t("单个控件大小"), size, .35f..2f) { change("Size" to it) }
    ControlRange(ui.t("控件横向位置"), c.num("X", .5f), 0f..1f) { change("X" to it) }
    ControlRange(ui.t("控件纵向位置"), c.num("Y", .5f), 0f..1f) { change("Y" to it) }
    ControlTexturePicker(ui) { image ->
        if (saved == null) change("CustomTexture" to image)
        else
            change(
                "CustomTexture" to image,
                "Launcher" to
                    c.getJSONObject("Launcher")
                        .merged("Data" to saved.merged("paintOverTexture" to false)),
            )
    }

}

@Composable
private fun ControlTexturePicker(ui: ControlUi, onChoose: (String) -> Unit) {
    val context = LocalContext.current
    val choose by rememberUpdatedState(onChoose)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null)
                ui.run {
                    val data =
                        withContext(Dispatchers.IO) {
                            val error = ui.t("无法读取贴图，请选择符合尺寸和大小要求的 PNG。")
                            val bytes =
                                context.contentResolver.openInputStream(uri)?.use { input ->
                                    val out = ByteArrayOutputStream()
                                    val buffer = ByteArray(8192)
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        require(out.size() + count <= 128 * 1024) { error }
                                        out.write(buffer, 0, count)
                                    }
                                    out.toByteArray()
                                } ?: error(error)
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            require(
                                bounds.outMimeType == "image/png" &&
                                    bounds.outWidth in 1..256 &&
                                    bounds.outHeight in 1..256
                            ) {
                                error
                            }
                            "data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                        }
                    choose(data)
                }
        }
    Text(ui.t("PNG，最大 256 × 256 像素、128 KiB"), style = MaterialTheme.typography.bodySmall)
    LibraryButton(ui.t("选择 PNG")) { picker.launch("image/png") }
}

private val typingKeys =
    listOf(
        "Escape F1 F2 F3 F4 F5 F6 F7 F8 F9 F10 F11 F12",
        "OemTilde D1 D2 D3 D4 D5 D6 D7 D8 D9 D0 OemMinus OemPlus Back",
        "Tab Q W E R T Y U I O P OemOpenBrackets OemCloseBrackets OemPipe",
        "CapsLock A S D F G H J K L OemSemicolon OemQuotes Enter",
        "LeftShift Z X C V B N M OemComma OemPeriod OemQuestion RightShift",
        "LeftControl LeftWindows LeftAlt Space RightAlt RightWindows Apps RightControl",
    )
private val navigationKeys =
    listOf(
        "PrintScreen Scroll Pause",
        "Insert Home PageUp",
        "Delete End PageDown",
        "Up Left Down Right",
        "NumLock Divide Multiply Subtract",
        "NumPad7 NumPad8 NumPad9 Add",
        "NumPad4 NumPad5 NumPad6",
        "NumPad1 NumPad2 NumPad3 Enter",
        "NumPad0 Decimal",
    )

@Composable
private fun ControlKeyMapping(
    ui: ControlUi,
    label: String,
    value: String,
    change: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    val action = gameActions.indexOf(value.removePrefix("ACTION_"))
    LibraryButton(
        label +
            " · " +
            if (action >= 0) ui.t(actionLabels[action]) else value.removePrefix("NATIVE_KEYBOARD_")
    ) {
        page = 0
        open = true
    }
    if (open)
        ControlPanel(ui, label, { open = false }) {
            LibraryActions {
                listOf("键盘", "导航与数字键", "游戏与鼠标").forEachIndexed { i, name ->
                    FilterChip(
                        selected = page == i,
                        onClick = { page = i },
                        label = { Text(ui.t(name)) },
                    )
                }
            }
            if (page < 2) {
                (if (page == 0) typingKeys else navigationKeys).forEach { row ->
                    LibraryActions {
                        row.split(" ").forEach { key ->
                            TextButton(
                                onClick = {
                                    change("NATIVE_KEYBOARD_" + key)
                                    open = false
                                }
                            ) {
                                Text(key)
                            }
                        }
                    }
                    HorizontalDivider()
                }
            } else
                LibraryActions {
                    val options =
                        listOf(
                            "UNKNOWN" to "无绑定",
                            "MOUSE_LEFT" to "鼠标左键",
                            "MOUSE_RIGHT" to "鼠标右键",
                            "MOUSE_MIDDLE" to "鼠标中键",
                        ) +
                            gameActions.mapIndexedNotNull { i, name ->
                                if (i in setOf(21, 22, 32, 33)) null
                                else ("ACTION_" + name) to actionLabels[i]
                            }
                    options.forEach { (code, text) ->
                        LibraryButton(ui.t(text)) {
                            change(code)
                            open = false
                        }
                    }
                }
        }
}

@Composable
internal fun ControlPanel(
    ui: ControlUi,
    title: String,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    LauncherPopup(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text(ui.t("关闭")) }
                }
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
internal fun ControlRange(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    change: (Float) -> Unit,
) {
    var displayed by remember(value) { mutableFloatStateOf(value.coerceIn(range)) }
    Text(label + " · " + "%.2f".format(displayed))
    Slider(
        displayed,
        { displayed = it },
        valueRange = range,
        onValueChangeFinished = { change(displayed) },
    )
}

