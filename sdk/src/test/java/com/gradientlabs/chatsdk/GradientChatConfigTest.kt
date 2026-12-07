package com.gradientlabs.chatsdk

import org.junit.Assert.assertEquals
import org.junit.Test

class GradientChatConfigTest {
    @Test
    fun loggedOutClearsUserStateAndKeepsWidgetKey() {
        val config =
            GradientChatConfig(
                widgetKey = "wpk_test",
                userJwt = "jwt",
                conversationToken = "token",
                tags = listOf("vip"),
            )

        assertEquals(
            GradientChatConfig(widgetKey = "wpk_test", userJwt = "", conversationToken = null, tags = emptyList()),
            config.loggedOut(),
        )
    }
}
