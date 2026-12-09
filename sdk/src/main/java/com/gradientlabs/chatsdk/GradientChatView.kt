package com.gradientlabs.chatsdk

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The chat, as a composable to place in your own screen. [GradientChat.boot]
 * supplies the user it loads for.
 *
 * Your screen owns everything around the chat: system bar and keyboard insets
 * (for example `Modifier.imePadding()`), the status bar, and closing. Set
 * [showNavigationBar] to false when your screen has its own navigation, then
 * offer the bar's actions through [GradientChat.endConversation] and
 * [GradientChat.startNewConversation].
 *
 * Show one chat at a time. Leaving the composition closes the chat's
 * connection; the conversation resumes when the composable is shown again.
 */
@Composable
fun GradientChatView(
    modifier: Modifier = Modifier,
    showNavigationBar: Boolean = true,
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            GradientChatAndroidView(context).also { it.showNavigationBar = showNavigationBar }
        },
        update = { it.showNavigationBar = showNavigationBar },
        onRelease = { it.destroy() },
    )
}
