package com.gradientlabs.chatsdk.internal

import com.gradientlabs.chatsdk.internal.WidgetPageState.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetPageStateTest {
    @Test
    fun firstApplyLoadsThenChangesUpdateTheLoadedPage() {
        val page = WidgetPageState()
        assertFalse(page.enterSession(0))

        assertEquals(Action.LOAD, page.apply("#a", "token-a"))
        assertEquals(Action.NONE, page.apply("#a", "token-a"))
        assertEquals(Action.UPDATE, page.apply("#a2", "token-a"))
    }

    @Test
    fun logoutWhileAwaySignsThePageOutOnceAndDropsThePreviousUsersToken() {
        val page = WidgetPageState()
        page.enterSession(0)
        page.apply("#user-a", page.conversationToken("token-a"))

        assertTrue(page.enterSession(1))
        assertNull(page.conversationToken(null))
        assertEquals(Action.UPDATE, page.apply("#user-b", null))

        // A second apply for the same session, such as a logout callback
        // that arrives late, must not sign the new user out.
        assertFalse(page.enterSession(1))
        assertEquals(Action.NONE, page.apply("#user-b", null))
    }

    @Test
    fun sameSessionKeepsTheLoadedConversationToken() {
        val page = WidgetPageState()
        page.enterSession(0)
        page.apply("#a", page.conversationToken("token-a"))

        assertFalse(page.enterSession(0))
        assertEquals("token-a", page.conversationToken(null))
    }

    @Test
    fun logoutBeforeAnyLoadHasNothingToSignOut() {
        val page = WidgetPageState()
        page.enterSession(0)

        assertFalse(page.enterSession(1))
    }

    @Test
    fun failedLoadReloadsOnceOnTheNextApplyWithUnchangedIdentity() {
        val page = WidgetPageState()
        page.enterSession(0)
        page.apply("#a", null)

        page.loadFailed()

        assertFalse(page.documentRequested)
        assertEquals(Action.LOAD, page.apply("#a", null))
        assertEquals(Action.NONE, page.apply("#a", null))
    }
}
