package com.gradientlabs.chatsdk.internal

/** Conversation command callbacks waiting for the widget's reply. Each completes exactly once. Main thread only. */
internal class PendingConversationCommands {
    private class Entry(val onResult: (Boolean) -> Unit)

    private val pending = linkedSetOf<Entry>()

    /** Tracks [onResult] and returns the callback that completes it. */
    fun track(onResult: (Boolean) -> Unit): (Boolean) -> Unit {
        val entry = Entry(onResult)
        pending += entry
        return { result -> if (pending.remove(entry)) entry.onResult(result) }
    }

    fun failAll() {
        val entries = pending.toList()
        pending.clear()
        entries.forEach { it.onResult(false) }
    }
}
