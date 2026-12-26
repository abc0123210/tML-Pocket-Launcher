package app.com.tmlpocket.feature.launcher

import android.annotation.SuppressLint
import app.com.tmlpocket.feature.mods.LocalBatchEngine
import app.com.tmlpocket.feature.mods.TranslationScope
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.com.tmlpocket.feature.installation.domain.TranslationPack
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
internal class ModTranslationWorker(
    private val context: Context,
    private val pack: TranslationPack,
    private val foreground: () -> Boolean,
) : LocalBatchEngine {
    private val origin = "https://mod-translation.invalid/"
    private var browser: WebView? = null
    private var loading: CompletableDeferred<Unit>? = null
    private var configured: CompletableDeferred<Unit>? = null
    private var polling: CompletableDeferred<String>? = null
    private var sequence = 0L
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val releaseIdleModel = Runnable { close() }

    private val calls = Mutex()
    private val engineAssets = setOf("engine/translator-worker.js", "engine/bergamot-translator-worker.js",
        "engine/bergamot-translator-worker.wasm")
    private val config = pack.workerConfig().toString()

    override suspend fun process(
        texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit,
    ) = calls.withLock { execute(texts, scope, false, preview) }

    // Both lazy initialization paths run on the caller's file/IO dispatcher, not the UI thread.
    val pipeline by lazy { TranslationPipeline(pack, this) }

    suspend fun probe() = pipeline.probe { sample, scope ->
        calls.withLock { execute(listOf(sample), scope, true) {}.single() }
    }

    private suspend fun execute(
        texts: List<String>, scope: TranslationScope, forceModel: Boolean, preview: suspend (List<String>) -> Unit,
    ): List<String> = withContext(Dispatchers.Main.immediate) {
        check(foreground()) { "Launcher is in the background" }
        handler.removeCallbacks(releaseIdleModel)
        try {
            withTimeout(90_000) {
                val view = browser ?: open()
                val id = ++sequence
                val info = JSONObject().put("scene", scope.scene).put("modId", scope.modId).put("workshopId", scope.workshopId)
                info.put("topic", scope.topic)
                view.evaluateJavascript("window.submitBatch($id," + JSONArray(texts) + ",$info,$forceModel);void 0", null)
                val reply = awaitReply(view, id, preview)
                if (reply.has("error")) throw TranslationFailure(when (reply.optString("error")) {
                    "policy-load" -> "Could not load the translation policy."
                    "policy-run" -> "The translation policy failed."
                    "invalid-result" -> "Invalid translation response."
                    else -> "Translation model failed."
                })
                val values = reply.getJSONArray("values")
                if (values.length() != texts.size) throw TranslationFailure("Invalid translation response.")
                List(values.length()) { values.getString(it) }.also {
                    handler.postDelayed(releaseIdleModel, 15_000)
                }
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private suspend fun awaitReply(view: WebView, id: Long, preview: suspend (List<String>) -> Unit): JSONObject {
        while (true) {
            delay(30)
            check(view === browser && foreground())
            val value = CompletableDeferred<String>()
            polling = value
            val response = try {
                view.evaluateJavascript("window.takeBatch($id)") { value.complete(it ?: "null") }
                value.await()
            } finally {
                polling = null
            }
            check(view === browser && foreground())
            if (response == "null") continue
            val message = JSONObject(response)
            check(message.getLong("id") == id)
            val partial = message.optJSONArray("preview") ?: return message
            preview(List(partial.length()) { partial.getString(it) })
        }
    }

    internal val isOpen get() = browser != null

    private suspend fun open(): WebView {
        val ready = CompletableDeferred<Unit>()
        val view = WebView(context)
        browser = view
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val url = request.url.toString()
                if (url == origin) return WebResourceResponse("text/html", "utf-8", context.assets.open("mod-translation.html"))
                val path = url.removePrefix(origin)
                if (url.startsWith(origin) && (path in engineAssets || path in pack.readable) && request.method == "GET") {
                    val mime = when {
                        path.endsWith(".js") -> "text/javascript"
                        path.endsWith(".wasm") -> "application/wasm"
                        else -> "application/octet-stream"
                    }
                    if (path in engineAssets) return WebResourceResponse(mime, null, context.assets.open("translation/$path"))
                    File(pack.directory, path).takeIf { it.isFile }?.let {
                        val stream = runCatching { it.inputStream() }.getOrNull()
                        if (stream != null) return WebResourceResponse(mime, null, stream)
                    }
                }
                return WebResourceResponse("text/plain", "utf-8", 404, "Missing", emptyMap(), ByteArrayInputStream(byteArrayOf()))
            }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (browser === view) release(rendererGone = true)
                ready.completeExceptionally(IllegalStateException("Translation renderer stopped"))
                return true
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (url == origin) ready.complete(Unit)
            }
        }
        view.loadUrl(origin)
        loading = ready
        val configuration = CompletableDeferred<Unit>()
        configured = configuration
        try {
            ready.await()
            check(view === browser && foreground())
            view.evaluateJavascript("window.configure($config);window.isConfigured();") { value ->
                if (value == "true") configuration.complete(Unit)
                else configuration.completeExceptionally(IllegalStateException("Translation configuration failed"))
            }
            configuration.await()
            check(view === browser && foreground())
            return view
        } finally {
            loading = null
            configured = null
        }
    }

    fun close() = release(rendererGone = false)

    private fun release(rendererGone: Boolean) {
        handler.removeCallbacks(releaseIdleModel)
        val view = browser ?: return
        browser = null
        val closed = IllegalStateException("Translation renderer closed")
        loading?.completeExceptionally(closed)
        configured?.completeExceptionally(closed)
        polling?.completeExceptionally(closed)
        try {
            if (!rendererGone) {
                view.stopLoading()
                view.evaluateJavascript("window.shutdown && window.shutdown();void 0", null)
            }
        } finally {
            view.destroy()
        }
    }
}
