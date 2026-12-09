package com.gradientlabs.chatsdk

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.webkit.WebViewCompat
import com.gradientlabs.chatsdk.internal.GradientChatActivity
import com.gradientlabs.chatsdk.internal.WidgetBridge
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

object GradientChat {
    private const val TAG = "GradientChat"
    private const val PROD_WIDGET_ORIGIN = "https://chat-sdk-widget.vercel.app"

    @Volatile private var appContext: Context? = null

    @Volatile private var config: GradientChatConfig? = null

    @Volatile private var debugConfig: GradientChatDebugConfig? = null

    // Bumped by every logout, so a chat page knows to sign out before it shows the next user.
    private var sessionGeneration = 0L

    private val sessionLock = Any()

    internal val listeners = CopyOnWriteArrayList<GradientChatListener>()

    /**
     * Initialise the SDK. Call once before showing the chat (e.g. in your
     * Application). [debug] is for local development only — omit in production.
     */
    fun boot(
        context: Context,
        config: GradientChatConfig,
        debug: GradientChatDebugConfig? = null,
    ) {
        appContext = context.applicationContext
        this.config = config
        // Debug overrides are a trust boundary: an overridden widgetOrigin
        // receives the user JWT and the privileged WebView bridge. Only honour
        // them in debuggable builds.
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debug != null && !debuggable) {
            Log.w(TAG, "Ignoring GradientChatDebugConfig: the host app is not debuggable.")
            this.debugConfig = null
        } else {
            this.debugConfig = debug
        }
        GradientChatAndroidView.identityChanged()
    }

    /**
     * Whether this device's Android System WebView can run the chat. When it
     * returns false, the chat still loads but no callbacks, JWT refreshes, deep
     * links or close requests reach the app, so route the user to another
     * support channel (or ask them to update Android System WebView) instead.
     * Safe to call before [boot].
     */
    fun isSupported(context: Context): Boolean =
        WebViewCompat.getCurrentWebViewPackage(context) != null &&
            WidgetBridge.isWebMessageListenerSupported()

    /**
     * Opens the chat as its own full-screen screen. [boot] must have been
     * called first. No-op (with a warning) after [logout] until a fresh JWT is
     * supplied via [setUserJwt] or [boot].
     */
    @Deprecated(
        "Place GradientChatView (Compose) or GradientChatAndroidView in your own screen instead. " +
            "present() will be removed in a future release.",
    )
    fun present(activity: Activity) {
        val cfg = config ?: error("GradientChat.boot(...) must be called before present(...)")
        if (cfg.userJwt.isEmpty()) {
            Log.w(
                TAG,
                "present() ignored: logout() cleared the user JWT. Provide a " +
                    "fresh JWT via setUserJwt(...) or boot(...) first.",
            )
            return
        }
        activity.startActivity(Intent(activity, GradientChatActivity::class.java))
    }

    /**
     * Closes the chat screen opened by [present], if it's open. Unlike
     * [logout], the JWT stays so the conversation resumes next time.
     */
    @Deprecated("Goes away with present(). A chat placed in your own screen closes when your screen does.")
    fun dismiss() {
        GradientChatActivity.finishIfAlive()
    }

    /**
     * Replace the user JWT (e.g. after re-minting on a [GradientChatAuthError],
     * or when a user logs back in after [logout]).
     *
     * [conversationToken] rides alongside the JWT but is never embedded in it.
     * null (the default) or "" leaves any stored token unchanged; a non-empty
     * value replaces it.
     */
    fun setUserJwt(
        jwt: String,
        conversationToken: String? = null,
    ) {
        synchronized(sessionLock) {
            val current = config ?: error("GradientChat.boot(...) must be called first")
            val resolvedToken = conversationToken?.takeIf { it.isNotEmpty() } ?: current.conversationToken
            config =
                current.copy(
                    userJwt = jwt,
                    conversationToken = resolvedToken,
                )
        }
        GradientChatAndroidView.identityChanged()
    }

    /**
     * Register a listener for SDK callbacks (auth errors, chat events,
     * availability and close requests). Each registered listener receives every
     * callback. Adding the same instance twice is a no-op.
     *
     * Recommended scope: register once in `Application.onCreate` so the listener
     * lives for the process lifetime. Activity-scoped listeners must call
     * [removeListener] in `onDestroy` to avoid leaks.
     */
    fun addListener(listener: GradientChatListener) {
        listeners.addIfAbsent(listener)
    }

    /** Unregister a listener previously passed to [addListener]. No-op if not registered. */
    fun removeListener(listener: GradientChatListener) {
        listeners.remove(listener)
    }

    /**
     * Complete a native flow started by an interactive tool.
     *
     * [onCompletion] runs only after the widget reports that the backend accepted
     * the result, or when delivery fails. A failed result can safely be retried
     * with the same request ID. If no chat view is on screen, or it is being
     * recreated, the SDK keeps the result pending and sends it once the widget
     * is ready again.
     */
    fun completeInteractiveTool(
        requestId: String,
        result: Map<String, Any?>,
        onCompletion: (GradientChatInteractiveToolCompletion) -> Unit = {},
    ) {
        if (requestId.isBlank()) {
            onCompletion(GradientChatInteractiveToolCompletion.Failed("invalid_request_id"))
            return
        }
        val resultJson =
            runCatching { JSONObject(result).toString() }
                .getOrElse {
                    onCompletion(GradientChatInteractiveToolCompletion.Failed("invalid_result"))
                    return
                }
        GradientChatAndroidView.completeInteractiveTool(
            requestId,
            resultJson,
            onCompletion,
        )
    }

    /**
     * End the conversation in progress, as the chat's own "End chat" button
     * does but without its confirmation prompt. [onResult] receives false, and
     * nothing happens, when no chat view is on screen or no conversation is in
     * progress. On true, [GradientChatEvent.Ended] follows once the backend
     * confirms. Called on the main thread.
     */
    fun endConversation(onResult: (Boolean) -> Unit = {}) {
        GradientChatAndroidView.runConversationCommand("endConversation", onResult)
    }

    /**
     * Start a fresh conversation after the current one has ended, as the
     * chat's own "Start new chat" button does. [onResult] receives false, and
     * nothing happens, when no chat view is on screen or the current
     * conversation is still in progress. On true, [GradientChatEvent.Started]
     * follows. Called on the main thread.
     */
    fun startNewConversation(onResult: (Boolean) -> Unit = {}) {
        GradientChatAndroidView.runConversationCommand("startNewConversation", onResult)
    }

    /**
     * Call when the user logs out of the host app. Clears the user JWT, the
     * conversation token and the tags, and signs the chat out if it is on
     * screen (a chat opened with the deprecated [present] closes instead). The
     * chat stays signed out until a fresh JWT is supplied via [setUserJwt] or
     * [boot]. Idempotent.
     */
    fun logout() {
        if (appContext == null) {
            // Before boot() there is no JWT or chat view to clear, so there
            // is genuinely nothing to do.
            Log.w(TAG, "logout() called before boot(); nothing to clear.")
            return
        }
        synchronized(sessionLock) {
            config = config?.loggedOut()
            sessionGeneration++
        }
        GradientChatAndroidView.failInteractiveToolCompletions("logged_out")
        if (!GradientChatActivity.finishIfAlive()) GradientChatAndroidView.identityChanged()
    }

    internal class Session(
        val generation: Long,
        val userJwt: String?,
        val conversationToken: String?,
        val tags: List<String>,
    )

    /** The current user, read in one step so a concurrent [logout] can't mix two users. */
    internal fun session(): Session =
        synchronized(sessionLock) {
            Session(sessionGeneration, currentUserJwt(), currentConversationToken(), currentTags())
        }

    internal fun widgetOrigin(): String = debugConfig?.widgetOrigin ?: PROD_WIDGET_ORIGIN

    internal fun shortSession(): Boolean = debugConfig?.shortSession ?: false

    /** The JWT the chat view should load with, or null if not booted / logged out. */
    internal fun currentUserJwt(): String? = config?.userJwt?.takeIf { it.isNotEmpty() }

    /**
     * The conversation token to send with the current session, or null when
     * none is set. null or "" means "don't send the field".
     */
    internal fun currentConversationToken(): String? = config?.conversationToken

    internal fun currentTags(): List<String> = config?.tags.orEmpty()
}
