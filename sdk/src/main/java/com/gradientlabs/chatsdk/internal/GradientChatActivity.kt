package com.gradientlabs.chatsdk.internal

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.gradientlabs.chatsdk.GradientChat
import com.gradientlabs.chatsdk.GradientChatAndroidView
import java.lang.ref.WeakReference

/** The full-screen chat behind the deprecated [GradientChat.present]. */
internal class GradientChatActivity : ComponentActivity() {
    private var chatView: GradientChatAndroidView? = null
    private lateinit var container: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // After process death the system recreates this activity while the
        // GradientChat singleton is gone, so there is no JWT to load with. The
        // host reopens chat via its normal flow, which re-boots with a fresh one.
        if (GradientChat.currentUserJwt() == null) {
            Log.w(TAG, "Chat opened without a booted SDK (process death or logout); closing.")
            finish()
            return
        }

        val chat = GradientChatAndroidView(this)
        chat.onCloseRequested = { finish() }
        chat.onThemeChanged = ::applyChromeTheme
        chatView = chat

        // The chat view leaves insets to its host, so this screen pads for the
        // system bars, the display cutout and the keyboard.
        container =
            FrameLayout(this).apply {
                addView(
                    chat,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        setContentView(container)
        applyChromeTheme(isDark = chat.isDark)
        ViewCompat.setOnApplyWindowInsetsListener(container) { v, insets ->
            val bars =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout()
                        or WindowInsetsCompat.Type.ime(),
                )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        instance = WeakReference(this)
    }

    // launchMode is singleTop, so present() while the chat is already on top
    // lands here instead of stacking a second WebView.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (GradientChat.currentUserJwt() == null) {
            finish()
            return
        }
        GradientChatAndroidView.identityChanged()
    }

    // The container paints the system-bar strips, and the bar icons need the
    // opposite polarity of the surface behind them.
    private fun applyChromeTheme(isDark: Boolean) {
        container.setBackgroundColor(if (isDark) GradientChatAndroidView.DARK_SURFACE else Color.WHITE)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }

    override fun onDestroy() {
        if (instance?.get() === this) instance = null
        val chat = chatView
        chatView = null
        chat?.destroy()
        super.onDestroy()
        // Not finishing means the system will recreate this screen (reclaimed
        // while in the background), so it hasn't closed. No chat view means
        // onCreate bailed before the chat opened, so there is nothing to close.
        if (isFinishing && chat != null) WidgetBridge.notifyDismissed()
    }

    companion object {
        private const val TAG = "GradientChat"

        @Volatile private var instance: WeakReference<GradientChatActivity>? = null

        /** Closes the chat screen if it's open. Returns whether one was open. */
        internal fun finishIfAlive(): Boolean {
            val activity = instance?.get() ?: return false
            activity.runOnUiThread { activity.finish() }
            return true
        }
    }
}
