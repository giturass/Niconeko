package io.ericlee.niconeko.data

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchSuggestionControllerTest {
    @Test fun `typing is debounced and old responses cannot replace new candidates`() = runTest {
        val oldResult = CompletableDeferred<List<String>>()
        val calls = mutableListOf<String>()
        val controller = SearchSuggestionController({ query ->
            calls += query
            if (query == "old") withContext(NonCancellable) { oldResult.await() } else listOf("new candidate")
        }, backgroundScope)
        controller.submit("o")
        advanceTimeBy(199)
        assertTrue(calls.isEmpty())
        controller.submit("old")
        advanceTimeBy(200); runCurrent()
        controller.submit("new")
        assertTrue(controller.state.value.candidates.isEmpty())
        advanceTimeBy(200); runCurrent()
        oldResult.complete(listOf("old candidate")); runCurrent()
        assertEquals(listOf("old", "new"), calls)
        assertEquals(SearchSuggestionState("new", listOf("new candidate")), controller.state.value)
    }

    @Test fun `clearing or leaving search cancels requests and late responses`() = runTest {
        val result = CompletableDeferred<List<String>>()
        val controller = SearchSuggestionController({ withContext(NonCancellable) { result.await() } }, backgroundScope)
        controller.submit("query")
        advanceTimeBy(200); runCurrent()
        controller.submit("")
        result.complete(listOf("late")); runCurrent()
        assertEquals(SearchSuggestionState(), controller.state.value)
        controller.submit("pending")
        controller.cancel()
        advanceTimeBy(200); runCurrent()
        assertEquals(SearchSuggestionState(), controller.state.value)
    }

    @Test fun `five entry cache uses recent queries and errors remain retryable`() = runTest {
        val calls = mutableListOf<String>()
        var fail = true
        val controller = SearchSuggestionController({ query ->
            calls += query
            if (query == "failure" && fail) throw IOException("network")
            listOf(query)
        }, this)
        for (query in listOf("1", "2", "3", "4", "5", "1", "6", "2")) {
            controller.submit(query); advanceUntilIdle()
        }
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "2"), calls)
        controller.submit("failure"); advanceUntilIdle()
        assertNotNull(controller.state.value.error)
        fail = false
        controller.submit("failure"); advanceUntilIdle()
        assertEquals(SearchSuggestionState("failure", listOf("failure")), controller.state.value)
    }
}
