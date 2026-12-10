package io.ericlee.niconeko.ui.player

import io.ericlee.niconeko.data.comments.DanmakuComment
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommentSendControllerTest {
    @Test fun `sending uses position captured when input opened despite playback or seek changes`() = runTest {
        val submitted = mutableListOf<Pair<String, Long>>()
        var playingPosition = 12345L
        val controller = CommentSendController(this, post = { body, time, _ ->
            submitted += body to time
            comment(body, time)
        }, onPosted = {})
        controller.open(playingPosition)
        controller.edit("中文弹幕")
        playingPosition += 5000
        playingPosition = 90000L
        assertEquals(90000L, playingPosition)
        controller.send()
        advanceUntilIdle()
        assertEquals(listOf("中文弹幕" to 12345L), submitted)
    }

    @Test fun `double tap submits once and success callback waits for real confirmation`() = runTest {
        val response = CompletableDeferred<DanmakuComment>()
        val posted = mutableListOf<DanmakuComment>()
        var requests = 0
        val controller = CommentSendController(this, post = { _, _, _ ->
            requests++
            response.await()
        }, onPosted = posted::add)
        controller.open(1000)
        controller.edit("你好")
        controller.send()
        controller.send()
        runCurrent()
        assertEquals(1, requests)
        assertTrue(controller.state.value.open)
        assertTrue(controller.state.value.sending)
        assertEquals("你好", controller.state.value.body)
        assertTrue(posted.isEmpty())
        assertNull(controller.state.value.notice)
        controller.edit("发送中的修改")
        assertEquals("你好", controller.state.value.body)
        val confirmed = comment("你好", 1000)
        response.complete(confirmed)
        advanceUntilIdle()
        assertEquals(listOf(confirmed), posted)
        assertFalse(controller.state.value.open)
        assertFalse(controller.state.value.sending)
        assertEquals("", controller.state.value.body)
        assertEquals("弹幕已发送", controller.state.value.notice)
        controller.clearNotice()
        assertNull(controller.state.value.notice)
        controller.send()
        advanceUntilIdle()
        assertEquals(1, requests)
    }

    @Test fun `failed request retains draft and captured position until explicit successful retry`() = runTest {
        var fail = true
        val attempts = mutableListOf<Pair<String, Long>>()
        val posted = mutableListOf<DanmakuComment>()
        val controller = CommentSendController(this, post = { body, time, _ ->
            attempts += body to time
            if (fail) throw IOException("服务端禁止发送弹幕。")
            comment(body, time)
        }, onPosted = posted::add)
        controller.open(2000)
        controller.edit("保留的原文")
        controller.send()
        advanceUntilIdle()
        assertTrue(controller.state.value.open)
        assertFalse(controller.state.value.sending)
        assertEquals("保留的原文", controller.state.value.body)
        assertEquals(2000L, controller.state.value.positionMs)
        assertEquals("服务端禁止发送弹幕。", controller.state.value.error)
        assertNull(controller.state.value.notice)
        assertTrue(posted.isEmpty())
        fail = false
        controller.edit("修改后的原文")
        assertNull(controller.state.value.error)
        controller.send()
        advanceUntilIdle()
        assertEquals(listOf("保留的原文" to 2000L, "修改后的原文" to 2000L), attempts)
        assertEquals(listOf(comment("修改后的原文", 2000)), posted)
    }

    @Test fun `missing service error message still leaves a visible failure without success`() = runTest {
        val controller = CommentSendController(this, post = { _, _, _ -> throw IOException() }, onPosted = { fail("No confirmation") })
        controller.open(0)
        controller.edit("你好")
        controller.send()
        advanceUntilIdle()
        assertTrue(controller.state.value.open)
        assertFalse(controller.state.value.error.isNullOrBlank())
        assertEquals("你好", controller.state.value.body)
        assertNull(controller.state.value.notice)
    }

    @Test fun `cancel rejects a late confirmation even when source ignores coroutine cancellation`() = runTest {
        val late = CompletableDeferred<DanmakuComment>()
        val posted = mutableListOf<DanmakuComment>()
        val controller = CommentSendController(backgroundScope, post = { _, _, _ ->
            withContext(NonCancellable) { late.await() }
        }, onPosted = posted::add)
        controller.open(5000)
        controller.edit("取消的草稿")
        controller.send()
        runCurrent()
        controller.cancel()
        assertFalse(controller.state.value.open)
        assertFalse(controller.state.value.sending)
        late.complete(comment("取消的草稿", 5000))
        runCurrent()
        assertTrue(posted.isEmpty())
        assertEquals("取消的草稿", controller.state.value.body)
        assertNull(controller.state.value.notice)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.open)
    }

    @Test fun `reopening captures a new position and old confirmation cannot close the new input`() = runTest {
        val late = CompletableDeferred<DanmakuComment>()
        val posted = mutableListOf<DanmakuComment>()
        var requests = 0
        val submitted = mutableListOf<Pair<String, Long>>()
        val controller = CommentSendController(backgroundScope, post = { body, time, _ ->
            submitted += body to time
            if (++requests == 1) withContext(NonCancellable) { late.await() } else comment(body, time)
        }, onPosted = posted::add)
        controller.open(1000)
        controller.edit("第一次")
        controller.send()
        runCurrent()
        controller.open(40000)
        controller.edit("第二次")
        assertEquals(40000L, controller.state.value.positionMs)
        late.complete(comment("第一次", 1000))
        runCurrent()
        assertTrue(controller.state.value.open)
        assertEquals("第二次", controller.state.value.body)
        assertTrue(posted.isEmpty())
        controller.send()
        runCurrent()
        assertEquals(listOf("第一次" to 1000L, "第二次" to 40000L), submitted)
        assertEquals(listOf(comment("第二次", 40000)), posted)
        assertFalse(controller.state.value.open)
    }

    @Test fun `late failure from canceled request cannot overwrite a newly opened draft`() = runTest {
        val late = CompletableDeferred<Unit>()
        val controller = CommentSendController(backgroundScope, post = { _, _, _ ->
            withContext(NonCancellable) { late.await() }
            throw IOException("旧请求失败")
        }, onPosted = { fail("No confirmation") })
        controller.open(1000)
        controller.edit("旧草稿")
        controller.send()
        runCurrent()
        controller.cancel()
        controller.open(2000)
        controller.edit("新草稿")
        late.complete(Unit)
        runCurrent()
        assertTrue(controller.state.value.open)
        assertEquals("新草稿", controller.state.value.body)
        assertEquals(2000L, controller.state.value.positionMs)
        assertNull(controller.state.value.error)
        assertFalse(controller.state.value.sending)
    }

    @Test fun `closed or blank composers cannot send and reopening retains draft at new position`() = runTest {
        var requests = 0
        val controller = CommentSendController(this, post = { body, time, _ -> requests++; comment(body, time) }, onPosted = {})
        controller.edit("已保存的草稿")
        controller.send()
        advanceUntilIdle()
        assertEquals(0, requests)
        controller.open(-100)
        assertEquals(0L, controller.state.value.positionMs)
        controller.edit(" \n\t")
        controller.send()
        advanceUntilIdle()
        assertEquals(0, requests)
        controller.edit("保存草稿")
        controller.cancel()
        controller.open(123000)
        assertEquals("保存草稿", controller.state.value.body)
        assertEquals(123000L, controller.state.value.positionMs)
        controller.send()
        advanceUntilIdle()
        assertEquals(1, requests)
    }

    @Test fun `commands are captured with body and cannot change during the request`() = runTest {
        val response = CompletableDeferred<DanmakuComment>()
        var submitted: List<String>? = null
        val controller = CommentSendController(this, post = { _, _, commands ->
            submitted = commands
            response.await()
        }, onPosted = {})
        controller.open(1000)
        controller.edit("样式弹幕")
        controller.editCommands("red ue big 184")
        controller.send()
        runCurrent()
        controller.editCommands("blue shita small")
        assertEquals("red ue big 184", controller.state.value.commands)
        assertEquals(listOf("red", "ue", "big", "184"), submitted)
        response.complete(comment("样式弹幕", 1000))
        advanceUntilIdle()
    }

    @Test fun `invalid commands fail before sending and retain the original draft`() = runTest {
        var requests = 0
        val controller = CommentSendController(this, post = { body, time, _ ->
            requests++
            comment(body, time)
        }, onPosted = {})
        controller.open(9000)
        controller.edit("保留正文")
        controller.editCommands("not_a_supported_command")
        controller.send()
        advanceUntilIdle()
        assertEquals(0, requests)
        assertTrue(controller.state.value.open)
        assertEquals("保留正文", controller.state.value.body)
        assertFalse(controller.state.value.error.isNullOrBlank())
        controller.editCommands("184")
        controller.send()
        advanceUntilIdle()
        assertEquals(1, requests)
    }

    @Test fun `a live acknowledgement shows success without inventing a local comment`() = runTest {
        val response = CompletableDeferred<Unit>()
        val posted = mutableListOf<DanmakuComment>()
        val controller = CommentSendController(this, post = { _, _, _ ->
            response.await()
            null
        }, onPosted = posted::add)
        controller.open(5000)
        controller.edit("直播评论")
        controller.send()
        runCurrent()
        assertTrue(controller.state.value.sending)
        assertNull(controller.state.value.notice)
        response.complete(Unit)
        advanceUntilIdle()
        assertTrue(posted.isEmpty())
        assertFalse(controller.state.value.open)
        assertEquals("弹幕已发送", controller.state.value.notice)
    }

    @Test fun `input limit counts unicode code points before requesting a post key`() = runTest {
        var requests = 0
        val controller = CommentSendController(this, post = { body, time, _ ->
            requests++
            comment(body, time)
        }, onPosted = {})
        controller.open(1000)
        controller.edit("😀".repeat(76))
        controller.send()
        advanceUntilIdle()
        assertEquals(0, requests)
        assertFalse(controller.state.value.error.isNullOrBlank())
        controller.edit("😀".repeat(75))
        controller.send()
        advanceUntilIdle()
        assertEquals(1, requests)
    }

    @Test fun `manual Japanese translation updates draft supports restore and avoids re-translating on send`() = runTest {
        var translateCalls = 0
        val submitted = mutableListOf<String>()
        val controller = CommentSendController(
            scope = this,
            post = { body, time, _ -> submitted += body; comment(body, time) },
            onPosted = {},
            translateToJapanese = { text ->
                translateCalls++
                "JA:$text"
            },
        )
        controller.open(3000)
        controller.edit("太强了")
        controller.translateDraftToJapanese()
        advanceUntilIdle()
        assertEquals(1, translateCalls)
        assertEquals("JA:太强了", controller.state.value.body)
        assertEquals("太强了", controller.state.value.originalBody)
        assertEquals("JA:太强了", controller.state.value.translatedSource)

        controller.restoreOriginalBody()
        assertEquals("太强了", controller.state.value.body)
        assertNull(controller.state.value.originalBody)
        assertNull(controller.state.value.translatedSource)

        controller.translateDraftToJapanese()
        advanceUntilIdle()
        assertEquals(2, translateCalls)
        controller.send(translateBeforeSend = true)
        advanceUntilIdle()
        assertEquals(2, translateCalls)
        assertEquals(listOf("JA:太强了"), submitted)
        assertNull(controller.state.value.originalBody)
        assertNull(controller.state.value.translatedSource)
    }

    @Test fun `send with translateBeforeSend translates before posting and blocks sending on failure`() = runTest {
        var failTranslate = true
        val submitted = mutableListOf<Pair<String, Long>>()
        val controller = CommentSendController(
            scope = this,
            post = { body, time, _ -> submitted += body to time; comment(body, time) },
            onPosted = {},
            translateToJapanese = { text ->
                if (failTranslate) throw IOException("翻译服务繁忙")
                "すごい：$text"
            },
        )
        controller.open(4500)
        controller.edit("好厉害")
        controller.send(translateBeforeSend = true)
        advanceUntilIdle()
        assertTrue(submitted.isEmpty())
        assertTrue(controller.state.value.open)
        assertEquals("好厉害", controller.state.value.body)
        assertEquals("翻译服务繁忙", controller.state.value.error)

        failTranslate = false
        controller.send(translateBeforeSend = true)
        advanceUntilIdle()
        assertEquals(listOf("すごい：好厉害" to 4500L), submitted)
        assertFalse(controller.state.value.open)
        assertEquals("弹幕已发送", controller.state.value.notice)
    }

    @Test fun `Japanese translation exceeding 75 code points stops before posting and lets user edit or restore`() = runTest {
        var postCalls = 0
        val longJapanese = "あ".repeat(76)
        val controller = CommentSendController(
            scope = this,
            post = { body, time, _ -> postCalls++; comment(body, time) },
            onPosted = {},
            translateToJapanese = { longJapanese },
        )
        controller.open(1000)
        controller.edit("简短中文")
        controller.send(translateBeforeSend = true)
        advanceUntilIdle()
        assertEquals(0, postCalls)
        assertTrue(controller.state.value.open)
        assertEquals(longJapanese, controller.state.value.body)
        assertEquals("简短中文", controller.state.value.originalBody)
        assertTrue(controller.state.value.error.orEmpty().contains("75"))
    }

    @Test fun `cancel rejects a late Japanese translation even when translator ignores cancellation`() = runTest {
        val late = CompletableDeferred<String>()
        var postCalls = 0
        val controller = CommentSendController(
            scope = backgroundScope,
            post = { body, time, _ -> postCalls++; comment(body, time) },
            onPosted = {},
            translateToJapanese = { withContext(NonCancellable) { late.await() } },
        )
        controller.open(1000)
        controller.edit("旧输入")
        controller.send(translateBeforeSend = true)
        runCurrent()
        assertTrue(controller.state.value.translating)
        controller.cancel()
        assertFalse(controller.state.value.translating)
        controller.open(2000)
        controller.edit("新输入")
        late.complete("遅れた日本語")
        runCurrent()
        assertEquals(0, postCalls)
        assertEquals("新输入", controller.state.value.body)
        assertTrue(controller.state.value.open)
    }

    private fun comment(body: String, time: Long) = DanmakuComment("1173108780:main:ack", body, time, listOf("184"))
}
