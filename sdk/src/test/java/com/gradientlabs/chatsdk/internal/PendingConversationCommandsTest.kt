package com.gradientlabs.chatsdk.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class PendingConversationCommandsTest {
    @Test
    fun replyCompletesTheCommandOnce() {
        val commands = PendingConversationCommands()
        val results = mutableListOf<Boolean>()

        val complete = commands.track { results += it }
        complete(true)
        complete(true)
        commands.failAll()

        assertEquals(listOf(true), results)
    }

    @Test
    fun failAllCompletesEveryPendingCommandWithFalseAndIgnoresLateReplies() {
        val commands = PendingConversationCommands()
        val first = mutableListOf<Boolean>()
        val second = mutableListOf<Boolean>()

        val completeFirst = commands.track { first += it }
        commands.track { second += it }
        commands.failAll()
        completeFirst(true)
        commands.failAll()

        assertEquals(listOf(false), first)
        assertEquals(listOf(false), second)
    }
}
