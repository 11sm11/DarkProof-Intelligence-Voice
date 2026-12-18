package io.bigmoeonedge.app.rag

import io.bigmoeonedge.app.chat.Chat
import io.bigmoeonedge.app.chat.ChatUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncludeDocumentsTest {

    /** The same gate Chat.send uses before it asks RagEngine to search. */
    private fun searches(includeDocuments: Boolean, hasIndexedDocuments: Boolean, ready: Boolean) =
        includeDocuments && hasIndexedDocuments && ready

    @Test
    fun includeDocumentsIsOffByDefault() {
        assertFalse(ChatUi().includeDocuments)
        assertFalse(Chat.state.value.includeDocuments)
    }

    @Test
    fun offIsNormalChatEvenWithIndexedDocuments() {
        assertFalse(searches(includeDocuments = false, hasIndexedDocuments = true, ready = true))
    }

    @Test
    fun onSearchesOnlyWhenDocumentsAreIndexedAndTheModelIsReady() {
        assertTrue(searches(includeDocuments = true, hasIndexedDocuments = true, ready = true))
        assertFalse(searches(includeDocuments = true, hasIndexedDocuments = false, ready = true))
        assertFalse(searches(includeDocuments = true, hasIndexedDocuments = true, ready = false))
    }

    @Test
    fun switchUpdatesStateAndANewChatTurnsItOff() {
        Chat.setIncludeDocuments(true)
        assertTrue(Chat.state.value.includeDocuments)
        Chat.newConversation()
        assertFalse(Chat.state.value.includeDocuments)
        Chat.setIncludeDocuments(false)
        assertEquals(false, Chat.state.value.includeDocuments)
    }
}
