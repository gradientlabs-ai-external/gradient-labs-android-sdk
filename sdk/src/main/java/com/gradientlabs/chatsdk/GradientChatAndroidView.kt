package com.gradientlabs.chatsdk

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.gradientlabs.chatsdk.internal.InteractiveToolCompletionStore
import com.gradientlabs.chatsdk.internal.PendingConversationCommands
import com.gradientlabs.chatsdk.internal.PendingInteractiveToolCompletion
import com.gradientlabs.chatsdk.internal.WidgetBridge
import com.gradientlabs.chatsdk.internal.WidgetPageState
import com.gradientlabs.chatsdk.internal.WidgetUrl
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

/**
 * The chat, as a view to place in your own screen. In Compose use
 * [GradientChatView] instead, which wraps this.
 *
 * The chat loads when the view is first attached to a window, so set
 * [showNavigationBar] before adding it to your layout. Call [destroy] when the
 * screen that owns the view is destroyed.
 *
 * Your screen owns everything around the chat: system bar and keyboard insets
 * (size the view so the keyboard doesn't cover it), the status bar, and
 * closing. Attachments need the hosting activity to be a
 * [androidx.activity.ComponentActivity].
 *
 * Only the most recently shown view is live. Another one stops reporting to
 * [GradientChatListener] and ignores [GradientChat] calls until it is shown again.
 */
class GradientChatAndroidView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : FrameLayout(context, attrs) {
        /**
         * Whether the chat draws its own bar with Back, End chat and Start new
         * chat. Set it to false when your screen has its own navigation, then
         * offer the same actions through [GradientChat.endConversation] and
         * [GradientChat.startNewConversation].
         */
        var showNavigationBar: Boolean = true
            set(value) {
                if (field == value) return
                field = value
                applyIdentity()
            }

        // Set by the deprecated full-screen screen, which closes itself and
        // restyles the system bars.
        internal var onCloseRequested: (() -> Unit)? = null
        internal var onThemeChanged: ((Boolean) -> Unit)? = null
        internal var isDark = false
            private set

        private val widgetOrigin = GradientChat.widgetOrigin()
        private val isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        private lateinit var webView: WebView

        private var destroyed = false
        private val page = WidgetPageState()
        private val pendingCommands = PendingConversationCommands()
        private var widgetReady = false
        private var interactiveToolDispatchGeneration = 0L
        private var expectingMainFrameLoadStart = false
        private var mainFrameLoadFailed = false

        // Holds the WebView's file-chooser callback while the system picker is open.
        private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
        private var fileChooserLauncher: ActivityResultLauncher<Intent>? = null

        // Routes the system back button into the widget first: when the WebView
        // has in-page history (the full-screen image viewer pushes a state),
        // back dismisses that overlay. With no in-page history the callback is
        // disabled and back goes to the host's own navigation.
        private val backCallback =
            object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    if (webView.canGoBack()) {
                        webView.goBack()
                        post { isEnabled = !destroyed && webView.canGoBack() }
                    } else {
                        isEnabled = false
                        (findActivity() as? OnBackPressedDispatcherOwner)?.onBackPressedDispatcher?.onBackPressed()
                    }
                }
            }

        init {
            addWebView()
            // First-paint background from the OS preference; the widget echoes
            // its resolved theme through the bridge once loaded, which corrects
            // for the company setting.
            applyTheme(isDark = isSystemDark())
            // The host positions this view clear of the system bars and the
            // keyboard, so the page inside must not pad for them a second time.
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, _ -> WindowInsetsCompat.CONSUMED }
            current = WeakReference(this)
        }

        /** Releases the WebView. The view can't be used afterwards. */
        fun destroy() {
            if (destroyed) return
            destroyed = true
            fileChooserCallback?.onReceiveValue(null)
            fileChooserCallback = null
            fileChooserLauncher?.unregister()
            fileChooserLauncher = null
            backCallback.remove()
            if (current?.get() === this) current = null
            pendingCommands.failAll()
            removeView(webView)
            webView.destroy()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (destroyed) return
            (findActivity() as? OnBackPressedDispatcherOwner)?.onBackPressedDispatcher?.addCallback(backCallback)
            shown()
        }

        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            if (isVisible && isAttachedToWindow && !destroyed) shown()
        }

        override fun onDetachedFromWindow() {
            backCallback.remove()
            super.onDetachedFromWindow()
        }

        // A view kept alive while another chat was shown takes back the SDK's
        // calls, and catches up on any logout or new user it missed.
        private fun shown() {
            if (current?.get() !== this) {
                current = WeakReference(this)
                interactiveToolDispatchGeneration = nextInteractiveToolDispatchGeneration.getAndIncrement()
                interactiveToolCompletions.advanceGeneration(interactiveToolDispatchGeneration)
                dispatchPendingInteractiveToolCompletions()
            }
            applyIdentity()
        }

        private fun addWebView() {
            webView = createWebView()
            WidgetBridge.install(webView, widgetOrigin) { current?.get() === this }
            addView(
                webView,
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }

        private fun replaceDeadWebView() {
            pendingCommands.failAll()
            fileChooserCallback?.onReceiveValue(null)
            fileChooserCallback = null
            widgetReady = false
            backCallback.isEnabled = false
            removeView(webView)
            webView.destroy()
            addWebView()
            loadFailed()
        }

        // Lets the next show of this view, or the next JWT, load the page again.
        private fun loadFailed() {
            page.loadFailed()
            WidgetBridge.notifyUnavailable(GradientChatUnavailableReason.FAILED_TO_LOAD)
        }

        @SuppressLint("SetJavaScriptEnabled")
        private fun createWebView(): WebView =
            WebView(context).apply {
                // Transparent WebView: the default opaque white canvas flashes
                // before the widget paints and shows through overscroll, which
                // is glaring when the widget is dark. This view's background
                // behind it tracks the widget's resolved theme (see applyTheme).
                setBackgroundColor(Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // Widget only loads its remote https origin; deny the page direct
                // file:// / content:// access. Attachment uploads go through the
                // system picker in onShowFileChooser below, which doesn't need these.
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                WebView.setWebContentsDebuggingEnabled(isDebuggable)
                webViewClient = OffOriginInterceptingClient(widgetOrigin)
                webChromeClient = widgetChromeClient()
            }

        // Brings the page in line with the SDK's current JWT, conversation token,
        // tags and this view's settings. The first call loads the page. Later
        // calls change only the URL fragment, which the widget picks up without
        // reloading, so the live conversation stays on screen.
        private fun applyIdentity() {
            if (destroyed || !isAttachedToWindow && !page.documentRequested) return
            val session = GradientChat.session()
            if (page.enterSession(session.generation)) {
                webView.evaluateJavascript("window.GradientWidget?.logout()", null)
            }
            val jwt = session.userJwt
            if (jwt == null) {
                if (!page.documentRequested) {
                    Log.w(TAG, "Chat view shown without a user JWT; it loads once boot(...) or setUserJwt(...) supplies one.")
                }
                return
            }
            val token = page.conversationToken(session.conversationToken)
            val fragment =
                WidgetUrl.fragment(
                    jwt = jwt,
                    conversationToken = token,
                    tags = session.tags,
                    shortSession = GradientChat.shortSession() && isDebuggable,
                    showNavigationBar = showNavigationBar,
                )
            when (page.apply(fragment, token)) {
                WidgetPageState.Action.NONE -> Unit
                // replace() keeps the WebView's history at one entry, so the
                // system back button still leaves the chat on the first press.
                WidgetPageState.Action.UPDATE -> webView.evaluateJavascript("location.replace(${jsString(fragment)})", null)
                WidgetPageState.Action.LOAD -> {
                    beginNewWidgetDocument()
                    expectingMainFrameLoadStart = true
                    webView.loadUrl("$widgetOrigin/$fragment")
                }
            }
        }

        private fun runConversationCommand(
            name: String,
            onResult: (Boolean) -> Unit,
        ) {
            if (destroyed || !widgetReady) {
                onResult(false)
                return
            }
            val complete = pendingCommands.track(onResult)
            webView.evaluateJavascript("window.GradientWidget?.$name?.() === true") { complete(it == "true") }
        }

        private fun mainFrameLoadStarted() {
            if (expectingMainFrameLoadStart) {
                expectingMainFrameLoadStart = false
                return
            }
            beginNewWidgetDocument()
        }

        private fun beginNewWidgetDocument() {
            // A destroyed view can still receive a late onPageStarted callback;
            // it must not retire the replacement view's newer document.
            if (current?.get() !== this) return
            widgetReady = false
            interactiveToolDispatchGeneration =
                nextInteractiveToolDispatchGeneration.getAndIncrement()
            interactiveToolCompletions.advanceGeneration(interactiveToolDispatchGeneration)
        }

        private fun widgetReady() {
            widgetReady = true
            dispatchPendingInteractiveToolCompletions()
        }

        private fun dispatchPendingInteractiveToolCompletions() {
            if (destroyed || !widgetReady) return
            interactiveToolCompletions.snapshot().forEach(::dispatchInteractiveToolCompletion)
        }

        private fun dispatchInteractiveToolCompletion(completion: PendingInteractiveToolCompletion) {
            // The callback may arrive after this WebView has loaded another
            // document, so it must resolve against the generation it dispatched to.
            val dispatchGeneration = interactiveToolDispatchGeneration
            if (
                !interactiveToolCompletions.beginDispatch(
                    completion.requestId,
                    dispatchGeneration,
                )
            ) {
                return
            }
            val attemptId = dispatchGeneration.toString()
            val script =
                "window.GradientWidget?.completeInteractiveTool(" +
                    "${JSONObject.quote(completion.requestId)}, ${completion.resultJson}, " +
                    "${JSONObject.quote(attemptId)})"
            try {
                webView.evaluateJavascript(script) { dispatchResult ->
                    if (
                        dispatchResult != "true" &&
                        isCurrentWidgetGeneration(dispatchGeneration)
                    ) {
                        interactiveToolCompletions.failDispatch(
                            completion.requestId,
                            dispatchGeneration,
                            "widget_dispatch_failed",
                        )
                    }
                }
            } catch (_: Throwable) {
                if (isCurrentWidgetGeneration(dispatchGeneration)) {
                    interactiveToolCompletions.failDispatch(
                        completion.requestId,
                        dispatchGeneration,
                        "widget_dispatch_failed",
                    )
                }
            }
        }

        // Colour mirrors the widget's surface token, so the transparent WebView
        // never shows a mismatched strip while it paints or overscrolls.
        private fun applyTheme(isDark: Boolean) {
            this.isDark = isDark
            setBackgroundColor(if (isDark) DARK_SURFACE else Color.WHITE)
            onThemeChanged?.invoke(isDark)
        }

        private fun isSystemDark(): Boolean =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

        private fun findActivity(): Activity? {
            var ctx: Context? = context
            while (ctx is ContextWrapper) {
                if (ctx is Activity) return ctx
                ctx = ctx.baseContext
            }
            return null
        }

        // Single-quoted JS string literal, escaped so a hostile value can't break
        // out of the quotes when passed to evaluateJavascript.
        private fun jsString(value: String): String {
            val escaped =
                value
                    .replace("\\", "\\\\")
                    .replace("'", "\\'")
                    .replace("\n", "\\n")
                    .replace("\r", "\\r")
            return "'$escaped'"
        }

        private fun fileChooserLauncher(): ActivityResultLauncher<Intent>? {
            fileChooserLauncher?.let { return it }
            val owner = findActivity() as? ActivityResultRegistryOwner
            if (owner == null) {
                Log.w(TAG, "Attachments need the hosting activity to be a ComponentActivity.")
                return null
            }
            return owner.activityResultRegistry
                .register(FILE_CHOOSER_KEY, ActivityResultContracts.StartActivityForResult()) { result ->
                    // FileChooserParams.parseResult returns null for a multi-selection on
                    // some Android versions even when the ClipData holds the URIs, so read
                    // them directly: ClipData for multiple, getData() for a single file.
                    val data = result.data
                    val clip = data?.clipData
                    val single = data?.data
                    val uris: Array<Uri>? =
                        when {
                            result.resultCode != Activity.RESULT_OK -> null
                            clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
                            single != null -> arrayOf(single)
                            else -> null
                        }
                    fileChooserCallback?.onReceiveValue(uris)
                    fileChooserCallback = null
                }.also { fileChooserLauncher = it }
        }

        private fun widgetChromeClient() =
            object : WebChromeClient() {
                // Page console output can quote the page URL, whose fragment carries the user JWT.
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true

                // A WebView opens no file picker on its own; this bridges the widget's
                // <input type="file"> to the system picker and returns the selection.
                override fun onShowFileChooser(
                    webView: WebView?,
                    callback: ValueCallback<Array<Uri>>?,
                    params: FileChooserParams?,
                ): Boolean {
                    val intent = params?.createIntent() ?: return false
                    val launcher = fileChooserLauncher() ?: return false
                    // createIntent() doesn't carry the multi-select flag, so an
                    // <input multiple> would only ever return one file without this.
                    if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    // Cancel any in-flight request so its callback isn't left hanging.
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = callback
                    return try {
                        launcher.launch(intent)
                        true
                    } catch (_: ActivityNotFoundException) {
                        fileChooserCallback?.onReceiveValue(null)
                        fileChooserCallback = null
                        true
                    }
                }
            }

        private inner class OffOriginInterceptingClient(origin: String) : WebViewClient() {
            private val originUri = Uri.parse(origin)

            override fun onPageStarted(
                view: WebView,
                url: String?,
                favicon: Bitmap?,
            ) {
                mainFrameLoadFailed = false
                mainFrameLoadStarted()
                super.onPageStarted(view, url, favicon)
            }

            override fun onPageCommitVisible(
                view: WebView,
                url: String?,
            ) {
                super.onPageCommitVisible(view, url)
                if (!mainFrameLoadFailed) view.visibility = VISIBLE
            }

            override fun doUpdateVisitedHistory(
                view: WebView,
                url: String?,
                isReload: Boolean,
            ) {
                super.doUpdateVisitedHistory(view, url, isReload)
                backCallback.isEnabled = view.canGoBack()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                // On-origin navigations stay in the widget. Compare parsed
                // scheme+host+port, not a string prefix: a navigation to the bare
                // origin (no trailing slash) must not be treated as off-origin.
                val url = request.url
                if (isSameOrigin(url)) return false
                // Everything else goes to the system (browser, dialer, mail, …). We
                // always claim to have handled it: never load off-origin content in
                // this WebView, even if no app can open the URL. Strip the fragment
                // first: widget URLs carry the user JWT in the fragment and it
                // must never leak to an external app.
                try {
                    val intent = Intent(Intent.ACTION_VIEW, url.buildUpon().fragment(null).build())
                    val activity = findActivity()
                    if (activity != null) {
                        activity.startActivity(intent)
                    } else {
                        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                } catch (_: Throwable) {
                    // No app to handle it; drop the navigation rather than loading
                    // it here.
                }
                return true
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                // Sub-resource failures are the widget's problem; a main-frame
                // failure means the chat is blank, so tell the host.
                if (!request.isForMainFrame) return
                Log.w(TAG, "Widget load failed: ${error.errorCode} ${error.description}")
                // WebView's own error page prints the full URL, and the fragment
                // carries the user JWT. Keep it off screen until a load succeeds.
                mainFrameLoadFailed = true
                view.visibility = INVISIBLE
                loadFailed()
            }

            // Without this, the system ending the WebView's renderer also ends the host app.
            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail,
            ): Boolean {
                if (view === webView && !destroyed) replaceDeadWebView()
                return true
            }

            private fun isSameOrigin(uri: Uri): Boolean =
                uri.scheme.equals(originUri.scheme, ignoreCase = true) &&
                    uri.host.equals(originUri.host, ignoreCase = true) &&
                    portOf(uri) == portOf(originUri)

            private fun portOf(uri: Uri): Int =
                when {
                    uri.port != -1 -> uri.port
                    uri.scheme.equals("https", ignoreCase = true) -> 443
                    uri.scheme.equals("http", ignoreCase = true) -> 80
                    else -> -1
                }
        }

        internal companion object {
            private const val TAG = "GradientChat"
            private const val FILE_CHOOSER_KEY = "com.gradientlabs.chatsdk.file-chooser"

            // The widget's dark --surface token (#020617).
            internal const val DARK_SURFACE = 0xFF020617.toInt()

            @Volatile private var current: WeakReference<GradientChatAndroidView>? = null

            private val interactiveToolCompletions = InteractiveToolCompletionStore()
            private val nextInteractiveToolDispatchGeneration = AtomicLong(1)

            private fun onCurrent(block: (GradientChatAndroidView) -> Unit) {
                val view = current?.get() ?: return
                onMainThread { block(view) }
            }

            private fun onMainThread(block: () -> Unit) {
                if (Looper.myLooper() == Looper.getMainLooper()) block() else Handler(Looper.getMainLooper()).post(block)
            }

            /** The JWT, conversation token or tags changed; bring the live chat in line. */
            internal fun identityChanged() = onCurrent { it.applyIdentity() }

            /** The widget resolved its effective theme; match the view's background. */
            internal fun widgetThemeChangedIfAlive(isDark: Boolean) = onCurrent { it.applyTheme(isDark) }

            internal fun widgetReadyIfAlive() = onCurrent { it.widgetReady() }

            /**
             * The user tapped Back in the widget's own navigation bar. The
             * deprecated full-screen screen closes itself; a chat placed in the
             * host's own screen asks the host.
             */
            internal fun closeRequested() {
                val close = current?.get()?.onCloseRequested
                if (close != null) close() else GradientChat.listeners.forEach { it.onChatCloseRequested() }
            }

            internal fun runConversationCommand(
                name: String,
                onResult: (Boolean) -> Unit,
            ) {
                onMainThread {
                    val view = current?.get()
                    if (view == null) onResult(false) else view.runConversationCommand(name, onResult)
                }
            }

            internal fun completeInteractiveTool(
                requestId: String,
                resultJson: String,
                callback: (GradientChatInteractiveToolCompletion) -> Unit,
            ) {
                val added =
                    interactiveToolCompletions.add(
                        PendingInteractiveToolCompletion(requestId, resultJson, callback),
                    )
                if (!added) {
                    callback(GradientChatInteractiveToolCompletion.Failed("already_pending"))
                    return
                }
                onCurrent { it.dispatchPendingInteractiveToolCompletions() }
            }

            internal fun isCurrentWidgetGeneration(generation: Long): Boolean = current?.get()?.interactiveToolDispatchGeneration == generation

            internal fun interactiveToolCompletionReceived(
                requestId: String,
                accepted: Boolean,
                errorCode: String?,
                dispatchGeneration: Long,
            ) {
                val outcome =
                    if (accepted) {
                        GradientChatInteractiveToolCompletion.Accepted
                    } else {
                        GradientChatInteractiveToolCompletion.Failed(errorCode ?: "unknown")
                    }
                interactiveToolCompletions.resolveDispatch(
                    requestId,
                    dispatchGeneration,
                    outcome,
                )
            }

            internal fun failInteractiveToolCompletions(errorCode: String) {
                interactiveToolCompletions.failAll(errorCode)
            }
        }
    }
