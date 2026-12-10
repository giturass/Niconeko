package io.ericlee.niconeko.data.account

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccountSocialControllerTest {
    @Test fun `guest and duplicate selection do not request counts`() = runTest {
        val requested = mutableListOf<String>()
        val controller = AccountSocialController(backgroundScope, source {
            requested += it
            AccountSocialCounts(12, 3)
        })
        controller.select(null, 0); controller.refresh(); runCurrent()
        assertTrue(requested.isEmpty())
        controller.select("1", 1); controller.select("1", 1); controller.refresh(); runCurrent()
        assertEquals(listOf("1"), requested)
        assertEquals(AccountSocialCounts(12, 3), controller.state.value.counts)
    }

    @Test fun `switch account rejects previous late success and clears old counts`() = runTest {
        val late = CompletableDeferred<AccountSocialCounts>()
        val controller = AccountSocialController(backgroundScope, source { id ->
            if (id == "1") withContext(NonCancellable) { late.await() } else AccountSocialCounts(22, 4)
        })
        controller.select("1", 1); runCurrent()
        controller.select("2", 2)
        assertNull(controller.state.value.counts)
        runCurrent()
        late.complete(AccountSocialCounts(999, 99)); runCurrent()
        assertEquals("2", controller.state.value.userId)
        assertEquals(2L, controller.state.value.accountRevision)
        assertEquals(AccountSocialCounts(22, 4), controller.state.value.counts)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `logout rejects a previous late error`() = runTest {
        val late = CompletableDeferred<Unit>()
        val controller = AccountSocialController(backgroundScope, source {
            withContext(NonCancellable) { late.await(); throw IOException("旧账号失败") }
        })
        controller.select("1", 1); runCurrent()
        controller.select(null, 2)
        late.complete(Unit); runCurrent()
        assertNull(controller.state.value.userId)
        assertNull(controller.state.value.counts)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.loading)
    }

    @Test fun `same user with replaced session revision refreshes counts`() = runTest {
        var requests = 0L
        val controller = AccountSocialController(backgroundScope, source { AccountSocialCounts(++requests, 0) })
        controller.select("1", 1); runCurrent()
        controller.select("1", 2); runCurrent()
        assertEquals(2L, requests)
        assertEquals(AccountSocialCounts(2, 0), controller.state.value.counts)
        assertEquals(2L, controller.state.value.accountRevision)
    }

    @Test fun `failed counts are unknown and retry can recover without an account change`() = runTest {
        var failed = true
        val controller = AccountSocialController(backgroundScope, source {
            if (failed) throw IOException("粉丝和关注数加载失败。")
            AccountSocialCounts(0, 0)
        })
        controller.select("1", 1); runCurrent()
        assertNull(controller.state.value.counts)
        assertNotNull(controller.state.value.error)
        assertFalse(controller.state.value.loading)
        failed = false
        controller.refresh(); runCurrent()
        assertEquals(AccountSocialCounts(0, 0), controller.state.value.counts)
        assertNull(controller.state.value.error)
    }

    @Test fun `cancelled request cannot publish and a fresh request can resume`() = runTest {
        val late = CompletableDeferred<AccountSocialCounts>()
        var requests = 0
        val controller = AccountSocialController(backgroundScope, source {
            if (++requests == 1) withContext(NonCancellable) { late.await() } else AccountSocialCounts(7, 8)
        })
        controller.select("1", 1); runCurrent()
        controller.cancel()
        assertFalse(controller.state.value.loading)
        controller.refresh(); runCurrent()
        late.complete(AccountSocialCounts(1, 2)); runCurrent()
        assertEquals(AccountSocialCounts(7, 8), controller.state.value.counts)
        assertNull(controller.state.value.error)
    }

    @Test fun `cancel preserves already known counts while rejecting pending refresh`() = runTest {
        val late = CompletableDeferred<AccountSocialCounts>()
        var requests = 0
        val known = AccountSocialCounts(12, 0)
        val controller = AccountSocialController(backgroundScope, source {
            if (++requests == 2) withContext(NonCancellable) { late.await() } else known
        })
        controller.select("1", 1); runCurrent()
        controller.refresh(); runCurrent()
        controller.cancel()
        assertEquals(known, controller.state.value.counts)
        assertFalse(controller.state.value.loading)
        controller.refresh(); runCurrent()
        late.complete(AccountSocialCounts(999, 99)); runCurrent()
        assertEquals(AccountSocialState("1", 1, known), controller.state.value)
        assertEquals(3, requests)
    }

    @Test fun `previous late failure cannot clear new account counts`() = runTest {
        val late = CompletableDeferred<Unit>()
        val known = AccountSocialCounts(12, 0)
        val controller = AccountSocialController(backgroundScope, source { id ->
            if (id == "1") withContext(NonCancellable) { late.await(); throw IOException("private old error") }
            known
        })
        controller.select("1", 1); runCurrent()
        controller.select("2", 2); runCurrent()
        late.complete(Unit); runCurrent()
        assertEquals(AccountSocialState("2", 2, known), controller.state.value)
    }

    @Test fun `same account credential change rejects a previous late response`() = runTest {
        val late = CompletableDeferred<AccountSocialCounts>()
        var requests = 0
        val known = AccountSocialCounts(12, 0)
        val controller = AccountSocialController(backgroundScope, source {
            if (++requests == 1) withContext(NonCancellable) { late.await() } else known
        })
        controller.select("1", 1); runCurrent()
        controller.select("1", 2); runCurrent()
        late.complete(AccountSocialCounts(999, 99)); runCurrent()
        assertEquals(AccountSocialState("1", 2, known), controller.state.value)
    }

    @Test fun `arbitrary backend error cannot leak into the Chinese count error`() = runTest {
        val controller = AccountSocialController(backgroundScope, source {
            throw IOException("private raw backend response")
        })
        controller.select("1", 1); runCurrent()
        assertEquals("粉丝和关注数加载失败，请重试。", controller.state.value.error)
        assertNull(controller.state.value.counts)
    }

    private fun source(load: suspend (String) -> AccountSocialCounts) = object : AccountSocialSource {
        override suspend fun counts(userId: String) = load(userId)
    }
}
