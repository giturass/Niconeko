package io.ericlee.niconeko.data.translation

import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class TranslationRepositoryTest {
    private fun answer(text: String, finish: String = "stop") = buildJsonObject {
        put("choices", buildJsonArray { add(buildJsonObject {
            put("finish_reason", finish)
            put("message", buildJsonObject { put("content", text) })
        }) })
    }.toString()

    private fun directory(): File = Files.createTempDirectory("niconeko-translation-test").toFile()

    @Test fun callsOfficialProtocolWithoutAccountAndCachesAcrossInstances() = runBlocking {
        val cache = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("【初音未来】星空的旋律")))
                val repository = TranslationRepository(cache, endpoint = server.url("/v1/chat/completions"))
                val source = "【初音ミク】星空のメロディー"
                assertEquals("【初音未来】星空的旋律", repository.translate(source))
                val request = server.takeRequest()
                assertEquals("/v1/chat/completions", request.path)
                assertEquals("POST", request.method)
                assertNull(request.getHeader("Authorization"))
                assertNull(request.getHeader("Cookie"))
                val payload = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                assertEquals(TranslationRepository.MODEL, payload["model"]?.jsonPrimitive?.content)
                assertEquals(false, payload["chat_template_kwargs"]?.jsonObject?.get("enable_thinking")?.jsonPrimitive?.boolean)
                assertTrue(payload["messages"].toString().contains(source))
                val restored = TranslationRepository(cache, endpoint = server.url("/v1/chat/completions"))
                assertEquals("【初音未来】星空的旋律", restored.translate(source))
                assertEquals(1, server.requestCount)
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun concurrentRequestsForSameTextShareOneNetworkResult() = runBlocking {
        val cache = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("原创曲")).setBodyDelay(80, TimeUnit.MILLISECONDS))
                val repository = TranslationRepository(cache, endpoint = server.url("/"))
                val result = listOf(async { repository.translate("オリジナル曲") }, async { repository.translate("オリジナル曲") }).awaitAll()
                assertEquals(listOf("原创曲", "原创曲"), result)
                assertEquals(1, server.requestCount)
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun cancellingActiveTranslationReleasesRequestAndDoesNotCacheIt() = runBlocking {
        val cache = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("取消的译文")).setBodyDelay(300, TimeUnit.MILLISECONDS))
                server.enqueue(MockResponse().setBody(answer("新的译文")))
                val repository = TranslationRepository(cache, endpoint = server.url("/"))
                val pending = launch(kotlinx.coroutines.Dispatchers.IO) { repository.translate("歌詞") }
                assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                pending.cancelAndJoin()
                assertTrue(cache.listFiles().orEmpty().isEmpty())
                assertEquals("新的译文", repository.translate("歌詞"))
                assertEquals(2, server.requestCount)
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun splitKeepsParagraphsUrlsAndUnicodeWithoutDroppingText() {
        val source = "  初めまして。\n\n" + "歌詞です🎵。".repeat(600) + " https://example.org/very/long/path?name=abc\n\nありがとう。  "
        val parts = splitTranslationText(source, limit = 80)
        assertEquals(source, parts.joinToString("") { it.text })
        assertTrue(parts.any { it.literal && it.text == "\n\n" })
        assertTrue(parts.filterNot { it.literal }.none { it.text.lastOrNull()?.isHighSurrogate() == true })
        assertEquals(1, parts.count { it.text.contains("https://example.org/very/long/path?name=abc") })
        assertTrue(parts.count { !it.literal } > 1)
    }

    @Test fun blankLinesAndUrlOnlyParagraphsRemainExact() = runBlocking {
        val cache = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("初次见面。")))
                server.enqueue(MockResponse().setBody(answer("谢谢。")))
                val repository = TranslationRepository(cache, endpoint = server.url("/"))
                assertEquals("初次见面。\n\nhttps://example.org/lyrics\n\n谢谢。",
                    repository.translate("初めまして。\n\nhttps://example.org/lyrics\n\nありがとう。"))
                assertEquals(2, server.requestCount)
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun invalidOrTruncatedTranslationIsNotCachedAndCanBeRetried() = runBlocking {
        val cache = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("未完成", "length")))
                server.enqueue(MockResponse().setBody(answer("谢谢")))
                val repository = TranslationRepository(cache, endpoint = server.url("/"))
                assertTrue(runCatching { repository.translate("ありがとう") }.exceptionOrNull() is TranslationException)
                assertEquals("谢谢", repository.translate("ありがとう"))
                assertEquals(2, server.requestCount)
                listOf("{}", "not json", answer(""), answer("<think>unfinished")).forEach {
                    assertTrue(runCatching { TranslationRepository.parseTranslation(it) }.exceptionOrNull() is TranslationException)
                }
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun retriesWaitForServerRetryAfterInsteadOfHammeringService() = runBlocking {
        val cache = directory()
        var now = 1_000L
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "90"))
                server.enqueue(MockResponse().setBody(answer("歌曲")))
                val repository = TranslationRepository(cache, endpoint = server.url("/"), now = { now })
                assertTrue(runCatching { repository.translate("曲") }.exceptionOrNull() is TranslationException)
                assertTrue(runCatching { repository.translate("曲") }.exceptionOrNull() is TranslationException)
                assertEquals(1, server.requestCount)
                now += 90_000L
                assertEquals("歌曲", repository.translate("曲"))
                assertEquals(2, server.requestCount)
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun invalidCacheEntryDoesNotBlockTranslationAndCacheIsBounded() {
        val directory = directory()
        try {
            val cache = TranslationCache(directory, maxEntries = 2)
            cache.put("a", "甲")
            cache.put("b", "乙")
            cache.put("c", "丙")
            assertTrue(directory.listFiles().orEmpty().size <= 2)
            directory.listFiles().orEmpty().forEach { it.writeText("bad json") }
            assertNull(TranslationCache(directory).get("c"))
            cache.clear()
            assertTrue(directory.listFiles().orEmpty().isEmpty())
            assertNull(cache.get("a"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun translationMustKeepSourceUrls() = runBlocking {
        val cache = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("歌词请见此处：https://wrong.example/")))
                val repository = TranslationRepository(cache, endpoint = server.url("/"))
                val error = runCatching { repository.translate("歌詞はこちら：https://example.org/lyrics") }.exceptionOrNull()
                assertTrue(error is TranslationException)
                assertTrue(error?.message.orEmpty().contains("链接"))
                assertTrue(cache.listFiles().orEmpty().isEmpty())
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun peekCachedReturnsMemoryHitAndDiskIndexEvictsOldestAcrossInstances() = runBlocking {
        val cacheDir = directory()
        val diskCacheDir = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("测试标题")))
                val repository = TranslationRepository(cacheDir, endpoint = server.url("/"))
                assertNull(repository.peekCached("テストタイトル"))
                assertEquals("测试标题", repository.translate("テストタイトル"))
                assertEquals("测试标题", repository.peekCached("テストタイトル"))
                assertEquals(1, server.requestCount)
            }
            val cache = TranslationCache(diskCacheDir, maxEntries = 2)
            cache.put("first", "一")
            cache.put("second", "二")
            assertEquals("一", cache.peekMemory("first"))
            cache.put("third", "三")
            assertEquals(2, diskCacheDir.listFiles().orEmpty().size)
            val reopened = TranslationCache(diskCacheDir, maxEntries = 2)
            assertNull(reopened.get("first"))
            assertEquals("二", reopened.get("second"))
            assertEquals("三", reopened.get("third"))
        } finally {
            cacheDir.deleteRecursively()
            diskCacheDir.deleteRecursively()
        }
    }

    @Test fun customEndpointAndApiKeySendBearerHeaderAndResetBackoffOnUpdate() = runBlocking {
        val cache = directory()
        var now = 1_000L
        try {
            MockWebServer().use { defaultServer ->
                MockWebServer().use { customServer ->
                    val customHost = "translate.example.test"
                    val certificate = HeldCertificate.Builder().addSubjectAlternativeName(customHost).build()
                    val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
                    val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
                    customServer.useHttps(serverTls.sslSocketFactory(), false)
                    val client = OkHttpClient.Builder()
                        .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
                        .dns(object : Dns {
                            override fun lookup(hostname: String): List<InetAddress> =
                                if (hostname == customHost) listOf(InetAddress.getLoopbackAddress())
                                else Dns.SYSTEM.lookup(hostname)
                        })
                        .build()

                    defaultServer.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "90"))
                    customServer.enqueue(MockResponse().setBody(answer("自定义译文")))
                    customServer.enqueue(MockResponse().setResponseCode(401))

                    val repository = TranslationRepository(
                        cache,
                        client = client,
                        endpoint = defaultServer.url("/default"),
                        now = { now },
                    )
                    assertTrue(runCatching { repository.translate("テスト") }.exceptionOrNull() is TranslationException)

                    val customUrl = customServer.url("/v1/chat/completions").newBuilder().host(customHost).build().toString()
                    assertTrue(repository.updateApiConfig(TranslationApiConfig(customUrl, "sk-test-token")))
                    assertEquals("自定义译文", repository.translate("テスト"))
                    val firstCustom = customServer.takeRequest()
                    assertEquals("/v1/chat/completions", firstCustom.path)
                    assertEquals("Bearer sk-test-token", firstCustom.getHeader("Authorization"))

                    // Unauthorized on custom endpoint mentions API Key.
                    val authError = runCatching { repository.translate("別のテキスト") }.exceptionOrNull()
                    assertTrue(authError is TranslationException)
                    assertTrue(authError?.message.orEmpty().contains("API Key"))

                    // Clearing config restores default endpoint without Authorization header.
                    defaultServer.enqueue(MockResponse().setBody(answer("默认译文")))
                    assertTrue(repository.updateApiConfig(TranslationApiConfig()))
                    assertEquals("默认译文", repository.translate("戻る"))
                    assertEquals(2, defaultServer.requestCount)
                    defaultServer.takeRequest()
                    val secondDefault = defaultServer.takeRequest()
                    assertNull(secondDefault.getHeader("Authorization"))
                }
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun invalidCustomConfigFailsGracefullyWithoutNetworkCall() = runBlocking {
        val cache = directory()
        try {
            val cleartextUrl = TranslationApiConfig("http://example.com/v1/chat/completions", "")
            assertNotNull(cleartextUrl.endpointError())
            assertFalse(cleartextUrl.isValid)
            val badUrl = TranslationApiConfig("ftp://example.com/v1", "")
            assertNotNull(badUrl.endpointError())
            assertFalse(badUrl.isValid)
            val badKey = TranslationApiConfig("https://example.com/v1", "bad\nkey")
            assertNotNull(badKey.apiKeyError())
            assertFalse(badKey.isValid)

            val repository = TranslationRepository(cache, initialApiConfig = cleartextUrl)
            val urlError = runCatching { repository.translate("テスト") }.exceptionOrNull()
            assertTrue(urlError is TranslationException)
            assertTrue(urlError?.message.orEmpty().contains("请求地址"))

            repository.updateApiConfig(badKey)
            val keyError = runCatching { repository.translate("テスト") }.exceptionOrNull()
            assertTrue(keyError is TranslationException)
            assertTrue(keyError?.message.orEmpty().contains("API Key"))
        } finally { cache.deleteRecursively() }
    }

    @Test fun japaneseTranslationUsesJapanesePromptAndIsolatesCacheFromChinese() = runBlocking {
        val cache = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("中文译文")))
                server.enqueue(MockResponse().setBody(answer("すごすぎる")))
                val repository = TranslationRepository(cache, endpoint = server.url("/v1/chat/completions"))
                val text = "太强了"
                assertEquals("中文译文", repository.translate(text))
                assertEquals("すごすぎる", repository.translateToJapanese(text))
                assertEquals(2, server.requestCount)
                val zhRequest = server.takeRequest().body.readUtf8()
                val jaRequest = server.takeRequest().body.readUtf8()
                assertTrue(zhRequest.contains("简体中文"))
                assertTrue(jaRequest.contains("日语"))
                assertEquals("中文译文", repository.peekCached(text, TranslationTarget.Chinese))
                assertEquals("すごすぎる", repository.peekCached(text, TranslationTarget.Japanese))
                // Disk caches stay isolated across instances too.
                val restored = TranslationRepository(cache, endpoint = server.url("/v1/chat/completions"))
                assertEquals("中文译文", restored.translate(text))
                assertEquals("すごすぎる", restored.translateToJapanese(text))
                assertEquals(2, server.requestCount)
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun nonTranslatableCommentFilterSkipsPureSymbolsAndLaughterOnly() {
        assertTrue(isNonTranslatableComment(""))
        assertTrue(isNonTranslatableComment("   "))
        assertTrue(isNonTranslatableComment("88888888"))
        assertTrue(isNonTranslatableComment("wwwwww"))
        assertTrue(isNonTranslatableComment("ＷＷＷ！！"))
        assertTrue(isNonTranslatableComment("！？…🎵"))
        assertTrue(isNonTranslatableComment("https://example.org/watch/sm9"))
        assertFalse(isNonTranslatableComment("草"))
        assertFalse(isNonTranslatableComment("かわいい"))
        assertFalse(isNonTranslatableComment("太强了"))
        assertFalse(isNonTranslatableComment("wow"))
        assertFalse(isNonTranslatableComment("うぽつ 8888"))
    }

    @Test fun translateBatchTranslatesMultipleCommentsInOneRequestAndCachesPerItem() = runBlocking {
        val cache = directory()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(answer("[1] 辛苦了\n[2] 好可爱\n[3] 太强了")))
                val repository = TranslationRepository(cache, endpoint = server.url("/v1/chat/completions"))
                val batch = listOf("うぽつ", "かわいい", "すごい", "うぽつ")
                val result = repository.translateBatch(batch)
                assertEquals(mapOf("うぽつ" to "辛苦了", "かわいい" to "好可爱", "すごい" to "太强了"), result)
                assertEquals(1, server.requestCount)
                assertEquals("辛苦了", repository.peekCached("うぽつ"))
                assertEquals("好可爱", repository.peekCached("かわいい"))
                assertEquals("太强了", repository.peekCached("すごい"))

                // Subsequent batch call hits cache with zero extra network calls.
                val second = repository.translateBatch(listOf("うぽつ", "すごい"))
                assertEquals(mapOf("うぽつ" to "辛苦了", "すごい" to "太强了"), second)
                assertEquals(1, server.requestCount)
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun batchParsingAndPartitioningHandleMalformedLinesAndLimits() {
        val parsed = TranslationRepository.parseBatchTranslation(
            content = "\nignored header\n[1] 第一条\n[1] 重复忽略\n[99] 越界忽略\n[2] 第二条\n",
            expectedSize = 3,
        )
        assertEquals(mapOf(0 to "第一条", 1 to "第二条"), parsed)

        val chunks = TranslationRepository.partitionTranslationBatch(
            items = listOf("aaa", "bbb", "ccc", "ddd", "eee"),
            maxItems = 2,
            maxChars = 100,
        )
        assertEquals(listOf(listOf("aaa", "bbb"), listOf("ccc", "ddd"), listOf("eee")), chunks)
    }

    @Test fun testConnectionSharesSingleConcurrencyMutexWithTranslate() = runBlocking {
        val cache = directory()
        try {
            val active = java.util.concurrent.atomic.AtomicInteger(0)
            val maxActive = java.util.concurrent.atomic.AtomicInteger(0)
            MockWebServer().use { server ->
                server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        val current = active.incrementAndGet()
                        maxActive.updateAndGet { maxOf(it, current) }
                        Thread.sleep(100)
                        active.decrementAndGet()
                        return MockResponse().setBody(answer("测试成功"))
                    }
                }
                val repository = TranslationRepository(cache, endpoint = server.url("/v1/chat/completions"))
                val translateJob = async(kotlinx.coroutines.Dispatchers.IO) { repository.translate("テスト") }
                val testJob = async(kotlinx.coroutines.Dispatchers.IO) { repository.testConnection(TranslationApiConfig()) }
                assertEquals("测试成功", translateJob.await())
                assertEquals("测试成功", testJob.await())
                assertEquals(1, maxActive.get())
                assertEquals(2, server.requestCount)
            }
        } finally { cache.deleteRecursively() }
    }

    @Test fun clearCacheImmediatelyClearsMemoryAndPreventsDiskResurrection() = runBlocking {
        val cacheDir = directory()
        try {
            val cache = TranslationCache(cacheDir)
            cache.put("hello", "你好")
            assertEquals("你好", cache.peekMemory("hello"))
            cache.clearMemoryAndBumpGeneration()
            assertNull(cache.peekMemory("hello"))
            cache.clear()
            assertNull(cache.get("hello"))
            assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
        } finally { cacheDir.deleteRecursively() }
    }
}
