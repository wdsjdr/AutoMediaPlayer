package com.example.automediaplayer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference

/**
 * 副驾歌姬承载控件（WebView 容器，模型与运行时资产由使用方自行放入 `assets/live2d/`）。
 *
 * 仅当 `assets/live2d/` 存在且非空时，内部才创建一个透明背景的 WebView，通过
 * [WebViewAssetLoader] 从 `assets/live2d/` 离线加载页面与运行时；公开版未内置该目录，
 * 控件不会创建 WebView，副驾界面由控制器直接回退为专辑封面。
 *
 * 安全约束：不联网（`blockNetworkLoads = true`，且所有非 assets/live2d 请求一律 403 拦截），
 * 不启用 DOM Storage / 文件访问 / 内容访问，不申请任何新权限，不使用麦克风。
 *
 * 公开 API 名称固定，供副驾 Presentation 集成使用：
 * [onReady] / [onTap] / [onError] / [setSinging] / [react] / [resetMood] / [greeting] / [destroy]。
 * 在 [onReady] 触发之前调用的指令会排队，待页面就绪后按序执行；[destroy] 之后调用安全忽略。
 */
class PassengerMascotView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    /** 页面与模型加载完成（主线程回调）；若在已就绪后才设置，会立即回调一次。 */
    var onReady: (() -> Unit)? = null
        set(value) {
            field = value
            if (value != null && ready && !destroyed) {
                mainHandler.post { if (ready && !destroyed) value() }
            }
        }

    /** 歌姬被点击 / 轻触（主线程回调）。 */
    var onTap: (() -> Unit)? = null

    /** 页面或模型加载失败（主线程回调，参数为可读的错误描述）。 */
    var onError: ((String) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingScripts = mutableListOf<String>()
    private var webView: WebView? = null
    private var ready = false
    private var destroyed = false

    init {
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false
        val assetsAvailable = runCatching {
            !context.applicationContext.assets.list(LIVE2D_ASSET_DIR).isNullOrEmpty()
        }.getOrDefault(false)
        if (assetsAvailable) {
            val wv = createWebView(context.applicationContext)
            webView = wv
            addView(wv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    /** 开启 / 关闭持续唱歌（跟唱）嘴动模式；暂停时传 false。 */
    fun setSinging(singing: Boolean) {
        if (destroyed) return
        val script = if (singing) SINGING_ON_SCRIPT else SINGING_OFF_SCRIPT
        runScript(script, dedupeKey = SINGING_DEDUPE_KEY)
    }

    /** 临时情绪：至少支持 "happy" / "shy" / "surprised" / "sleepy"（未知值回退到 happy）。 */
    fun react(kind: String) {
        if (destroyed) return
        val safe = JSONObject.quote(kind.trim().take(MAX_KIND_LENGTH))
        runScript("window.Whale && window.Whale.react($safe);")
    }

    /** 清除当前情绪，恢复默认待机表情。 */
    fun resetMood() {
        if (destroyed) return
        runScript("window.Whale && window.Whale.resetMood();")
    }

    /** 打招呼：开心表情 + Scene 动作，随后回到 Idle。 */
    fun greeting() {
        if (destroyed) return
        runScript("window.Whale && window.Whale.greeting();")
    }

    /** 幂等释放 WebView 及其 JS 桥；释放后所有 API 调用均安全忽略。 */
    fun destroy() {
        if (destroyed) return
        destroyed = true
        ready = false
        pendingScripts.clear()
        mainHandler.removeCallbacksAndMessages(null)
        val wv = webView
        webView = null
        if (wv != null) {
            runCatching { wv.stopLoading() }
            runCatching { wv.removeJavascriptInterface(BRIDGE_NAME) }
            runCatching { removeView(wv) }
            runCatching { wv.destroy() }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!destroyed) {
            webView?.let { wv ->
                runCatching { wv.resumeTimers() }
                runCatching { wv.onResume() }
            }
        }
    }

    override fun onDetachedFromWindow() {
        if (!destroyed) {
            val wv = webView
            if (ready && wv != null) {
                // 离开窗口先停止跟唱，再把 WebView 计时器暂停，避免后台空转。
                runCatching { wv.evaluateJavascript(SINGING_OFF_SCRIPT, null) }
            } else {
                // 尚未就绪：替换排队指令，确保之后就绪时也不会自动开唱。
                runScript(SINGING_OFF_SCRIPT, dedupeKey = SINGING_DEDUPE_KEY)
            }
            wv?.let {
                runCatching { it.onPause() }
                runCatching { it.pauseTimers() }
            }
        }
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------------
    // WebView 创建与配置
    // ---------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(appContext: Context): WebView {
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(appContext))
            .build()

        val wv = WebView(appContext)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            @Suppress("DEPRECATION")
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            // 等价于“只允许本地 assets 被拦截器提供”：任何漏网请求也会被 shouldInterceptRequest 直接 403。
            blockNetworkLoads = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            mediaPlaybackRequiresUserGesture = false
        }
        wv.setBackgroundColor(Color.TRANSPARENT)
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        wv.isVerticalScrollBarEnabled = false
        wv.isHorizontalScrollBarEnabled = false
        wv.overScrollMode = View.OVER_SCROLL_NEVER

        wv.addJavascriptInterface(Bridge(this), BRIDGE_NAME)
        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
                Log.d(
                    TAG,
                    "[${consoleMessage?.messageLevel()}] ${consoleMessage?.message()} " +
                        "@${consoleMessage?.sourceId()}:${consoleMessage?.lineNumber()}",
                )
                return true
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                return if (isAllowedAssetUrl(request.url)) {
                    assetLoader.shouldInterceptRequest(request.url) ?: blockedResponse()
                } else {
                    blockedResponse()
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // 仅允许停留在本地 index.html，禁止任何页面跳转 / 外部链接。
                return request.url.toString() != INDEX_URL
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    handleError(error.description?.toString() ?: "page load error")
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                if (request.isForMainFrame) {
                    handleError("HTTP ${errorResponse.statusCode}")
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail,
            ): Boolean {
                handleError("render process gone")
                mainHandler.post { destroy() }
                return true
            }
        }
        wv.loadUrl(INDEX_URL)
        return wv
    }

    private fun isAllowedAssetUrl(url: android.net.Uri): Boolean {
        if (url.scheme != "https" || url.host != ASSET_HOST) return false
        val path = url.path ?: return false
        return path.startsWith(LIVE2D_ASSET_PREFIX) && !path.contains("..")
    }

    private fun blockedResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        403,
        "Forbidden",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )

    // ---------------------------------------------------------------------
    // JS 指令执行（onReady 前排队）
    // ---------------------------------------------------------------------

    private fun runScript(script: String, dedupeKey: String? = null) {
        if (destroyed) return
        if (!ready) {
            if (dedupeKey != null) {
                pendingScripts.removeAll { it.contains(dedupeKey) }
            }
            if (pendingScripts.size >= MAX_PENDING_SCRIPTS) {
                pendingScripts.removeAt(0)
            }
            pendingScripts.add(script)
            return
        }
        evaluateOnMain(script)
    }

    private fun evaluateOnMain(script: String) {
        if (destroyed) return
        val wv = webView ?: return
        val run = Runnable {
            if (!destroyed && ready) {
                runCatching { wv.evaluateJavascript(script, null) }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            run.run()
        } else {
            mainHandler.post(run)
        }
    }

    // ---------------------------------------------------------------------
    // JS 桥回调（来自 WebView 后台线程，统一投递到主线程）
    // ---------------------------------------------------------------------

    private fun handleReady() {
        mainHandler.post {
            if (destroyed || ready) return@post
            ready = true
            val queued = pendingScripts.toList()
            pendingScripts.clear()
            for (script in queued) evaluateOnMain(script)
            onReady?.invoke()
        }
    }

    private fun handleTap() {
        mainHandler.post {
            if (!destroyed) onTap?.invoke()
        }
    }

    private fun handleError(message: String) {
        mainHandler.post {
            if (!destroyed) onError?.invoke(message)
        }
    }

    private class Bridge(view: PassengerMascotView) {
        private val ref = WeakReference(view)

        @JavascriptInterface
        fun onReady() {
            ref.get()?.handleReady()
        }

        @JavascriptInterface
        fun onTap() {
            ref.get()?.handleTap()
        }

        @JavascriptInterface
        fun onError(message: String?) {
            ref.get()?.handleError(message.orEmpty().ifEmpty { "live2d error" })
        }
    }

    private companion object {
        const val TAG = "PassengerMascot"
        const val ASSET_HOST = "appassets.androidplatform.net"
        const val LIVE2D_ASSET_DIR = "live2d"
        const val LIVE2D_ASSET_PREFIX = "/assets/live2d/"
        const val INDEX_URL = "https://appassets.androidplatform.net/assets/live2d/index.html"
        const val BRIDGE_NAME = "AndroidBridge"
        const val MAX_PENDING_SCRIPTS = 16
        const val MAX_KIND_LENGTH = 32
        const val SINGING_DEDUPE_KEY = "Whale.setSinging("
        const val SINGING_ON_SCRIPT = "window.Whale && window.Whale.setSinging(true);"
        const val SINGING_OFF_SCRIPT = "window.Whale && window.Whale.setSinging(false);"
    }
}
