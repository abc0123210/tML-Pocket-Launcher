package app.com.tmlpocket.feature.stores

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.com.tmlpocket.R
import app.com.tmlpocket.feature.launcher.LauncherSettings
import app.com.tmlpocket.feature.launcher.ui.LauncherTheme
import org.json.JSONObject
import androidx.compose.ui.Alignment

class GogLoginActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val address = intent.getStringExtra("url")?.let(Uri::parse)
        if (address == null || address.scheme != "https" || address.encodedAuthority != "auth.gog.com" || address.encodedPath != "/auth") {
            finish()
            return
        }
        title = "GOG · auth.gog.com"
        val settings = LauncherSettings(this)
        val preferences = settings.read()
        val localized = settings.localizedContext(preferences)
        val labels = JSONObject(resources.openRawResource(R.raw.launcher_en).bufferedReader().use { it.readText() })
        fun label(text: String) = if (localized.resources.configuration.locales[0].language == "zh") text else labels.optString(text, text)

        val openFailed = if (savedInstanceState == null) !openGogPage(address) else false
        setContent {
            LauncherTheme(preferences) {
                var callback by remember { mutableStateOf("") }
                var error by rememberSaveable { mutableStateOf(if (openFailed) label("无法打开系统浏览器") else "") }
                fun openLogin() {
                    error = if (openGogPage(address)) "" else label("无法打开系统浏览器")
                }
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 440.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(title.toString(), style = MaterialTheme.typography.titleLarge)
                        Text(label("在浏览器完成 GOG 登录，复制最后一页的完整网址，回到这里粘贴。"))
                        OutlinedTextField(value = callback, onValueChange = { callback = it; error = "" },
                            label = { Text(label("登录后的完整网址")) }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                        Button(enabled = callback.isNotBlank(), onClick = {
                            val code = gogCallbackCode(Uri.parse(callback.trim()), address)
                            if (code == null) error = label("请使用本次登录后以 embed.gog.com/on_login_success 开头的完整 HTTPS 网址。")
                            else {
                                callback = ""
                                setResult(RESULT_OK, Intent().putExtra("code", code))
                                finish()
                            }
                        }) { Text(label("完成登录")) }
                        Row {
                            TextButton(onClick = { openLogin() }) { Text(label("打开 GOG 官方登录")) }
                            TextButton(onClick = { finish() }) { Text(localized.getString(android.R.string.cancel)) }
                        }
                    }
                }
            }
        }
    }

    private fun openGogPage(address: Uri): Boolean = try {
        startActivity(Intent(Intent.ACTION_VIEW, address).addCategory(Intent.CATEGORY_BROWSABLE))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

internal fun gogCallbackCode(uri: Uri, initial: Uri): String? {
    if (uri.scheme != "https" || uri.encodedAuthority != "embed.gog.com" || uri.encodedPath != "/on_login_success") return null
    val state = uri.getQueryParameter("state")
    if (state != null && state != initial.getQueryParameter("state")) return null
    return uri.getQueryParameter("code")?.takeIf { it.isNotBlank() && it.length <= 8192 }
}
