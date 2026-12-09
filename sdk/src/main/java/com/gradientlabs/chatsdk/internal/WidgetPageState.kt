package com.gradientlabs.chatsdk.internal

/** What the chat page has loaded, and what it needs to match the SDK's current user. Main thread only. */
internal class WidgetPageState {
    enum class Action { NONE, LOAD, UPDATE }

    var documentRequested = false
        private set
    private var lastLoadedFragment: String? = null
    private var lastLoadedConversationToken: String? = null
    private var sessionGeneration: Long? = null

    /**
     * Moves the page to the SDK session [generation]. Returns true when the
     * page still shows a document from an earlier session, which must be
     * signed out before the next user is applied.
     */
    fun enterSession(generation: Long): Boolean {
        val previous = sessionGeneration
        sessionGeneration = generation
        if (previous == null || previous == generation) return false
        lastLoadedFragment = null
        lastLoadedConversationToken = null
        return documentRequested
    }

    fun conversationToken(configured: String?): String? = configured ?: lastLoadedConversationToken

    fun apply(
        fragment: String,
        conversationToken: String?,
    ): Action {
        if (fragment == lastLoadedFragment) return Action.NONE
        lastLoadedFragment = fragment
        lastLoadedConversationToken = conversationToken
        if (documentRequested) return Action.UPDATE
        documentRequested = true
        return Action.LOAD
    }

    /** The main frame failed to load, so the next [apply] loads the page again. */
    fun loadFailed() {
        documentRequested = false
        lastLoadedFragment = null
    }
}
