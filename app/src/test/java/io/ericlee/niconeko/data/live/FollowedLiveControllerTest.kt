package io.ericlee.niconeko.data.live

import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FollowedLiveControllerTest {
    @Test fun `first load failure is observable and successful retry clears it`() = runTest {
        var fail = true
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> {
                if (fail) throw IOException("private network details")
                return emptyList()
            }
        }
        val controller = FollowedLiveController(this, source, { "user_session_verified" }, { 0L })
        controller.accountChanged(1, true)
        controller.refresh(); runCurrent()
        assertNotNull(controller.state.value.error)
        assertFalse(controller.state.value.error!!.contains("private network details"))
        assertFalse(controller.state.value.loaded)
        assertFalse(controller.state.value.loading)
        fail = false
        controller.refresh(); runCurrent()
        assertNull(controller.state.value.error)
        assertTrue(controller.state.value.loaded)
    }

    @Test fun `failed refresh preserves confirmed programs with a visible error`() = runTest {
        var fail = false
        val program = LiveProgram("lv1", "真实节目")
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> {
                if (fail) throw LiveDiscoveryException("关注直播服务暂不可用（HTTP 503）")
                return listOf(program)
            }
        }
        val controller = FollowedLiveController(this, source, { "user_session_verified" }, { 0L })
        controller.accountChanged(1, true)
        controller.refresh(); runCurrent()
        fail = true
        controller.refresh(); runCurrent()
        assertEquals(listOf(program), controller.state.value.programs)
        assertTrue(controller.state.value.loaded)
        assertNotNull(controller.state.value.error)
        controller.accountChanged(2, true)
        assertTrue(controller.state.value.programs.isEmpty())
        assertNull(controller.state.value.error)
    }

    @Test fun `expired session removes private programs and exposes the login error`() = runTest {
        val source = object : FollowedLiveSource {
            override suspend fun followedOnAir(sessionCookie: String): List<LiveProgram> =
                throw LiveDiscoveryException("登录已失效", requiresLogin = true)
        }
        val controller = FollowedLiveController(this, source, { "user_session_verified" }, { 0L })
        controller.accountChanged(1, true)
        controller.refresh(); runCurrent()
        assertTrue(controller.state.value.requiresLogin)
        assertEquals("登录已失效", controller.state.value.error)
        assertTrue(controller.state.value.programs.isEmpty())
    }
}
