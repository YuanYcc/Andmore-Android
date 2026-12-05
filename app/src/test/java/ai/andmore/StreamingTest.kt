package ai.andmore

import ai.andmore.agent.*
import ai.andmore.auth.CHATGPT_NAME
import ai.andmore.tools.DailyPlatforms
import ai.andmore.tools.WebSearch
import ai.andmore.tools.SearchProvider
import ai.andmore.tools.SearchConnection
import ai.andmore.tools.searchAddress
import ai.andmore.store.Preferences
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class StreamingTest {
    private fun fixture(mapHosts: Set<String> = emptySet(), block: suspend (MockWebServer, Http) -> Unit) = runBlocking {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val server = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val client = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { web ->
            web.useHttps(server.sslSocketFactory(), false)
            web.start()
            val http = Http(OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                if (url.host in mapHosts) {
                    val local = web.url(url.encodedPath).newBuilder().encodedQuery(url.encodedQuery).build()
                    chain.proceed(request.newBuilder().url(local).build())
                } else chain.proceed(request)
            }
                .sslSocketFactory(client.sslSocketFactory(), client.trustManager).build())
            block(web, http)
        }
    }

    @Test
    fun stopKeepsFragmentsThatHaveNotReachedTheUiAndRejectsLateFragments() {
        val buffer = ReplyBuffer()
        assertTrue(buffer.append("第一段"))
        assertEquals("第一段", buffer.snapshot())
        assertTrue(buffer.append("第二段"))
        assertFalse(buffer.append("第三段"))
        assertEquals("第一段第二段第三段", buffer.close())
        assertFalse(buffer.append("过期分片"))
        assertEquals("第一段第二段第三段", buffer.snapshot())
    }

    @Test
    fun steamCardsUseAppIdEvenWhenTheTitleOrTrackingQueryChanges() {
        val first = ResultCard(Kind.GAME, "Portal", "Steam", "https://store.steampowered.com/app/620/")
        val second = first.copy(title = "Portal 2", url = "https://store.steampowered.com/app/620/Portal_2/?cc=hk")
        assertEquals(first.identityKey(), second.identityKey())
        assertNotEquals(first.identityKey(), first.copy(url = "https://store.steampowered.com/app/400/").identityKey())
    }

    @Test
    fun publicReviewReadFollowsOnlyMatchingHttpsRoutes() = fixture { server, http ->
        val route = "/appreviews/620"
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "$route/?json=1"))
        server.enqueue(MockResponse().setBody("""{"success":1}"""))
        val url = server.url(route).toString()
        assertEquals(1, http.getPublicRedirects(url, "json" to "1") { it.trimEnd('/') == route }.int("success"))
        assertEquals("$route?json=1", server.takeRequest().path)
        assertEquals("$route/?json=1", server.takeRequest().path)

        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/"))
        val denied = serviceAttempt { http.getPublicRedirects(url) { it.trimEnd('/') == route } }
        assertTrue(serviceMessage(checkNotNull(denied.exceptionOrNull())).contains("HTTP 302"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun searchProviderSelectionResolvesTheProvidersOwnStoredOrDefaultAddress() {
        val oldPreferences = json.decodeFromString<Preferences>(
            """{"searchBase":"https://example.test/brave"}"""
        )
        val parallel = oldPreferences.copy(searchProvider = SearchProvider.PARALLEL)
        assertEquals("https://api.parallel.ai/v1/search", parallel.searchAddress(parallel.searchProvider))
        assertEquals("https://example.test/brave", parallel.searchAddress(parallel.searchProvider.other))
        val custom = parallel.copy(parallelSearchBase = "https://example.test/parallel")
        val brave = custom.copy(searchProvider = SearchProvider.BRAVE)
        assertEquals("https://example.test/brave", brave.searchAddress(brave.searchProvider))
        assertEquals("https://example.test/parallel", brave.searchAddress(brave.searchProvider.other))
    }

    @Test
    fun parallelV1UsesNativePostAndNormalizesIndexedSources() = fixture { server, http ->
        server.enqueue(MockResponse().setBody("""{"search_id":"search-fixture","results":[
            {"title":"Android 文档","url":"https://developer.android.com/","publish_date":"2026-11-25",
             "excerpts":["第一段","第二段"]},
            {"title":"不安全的地址","url":"http://example.test/","excerpts":["忽略"]}
        ]}"""))
        val search = WebSearch(http, SearchConnection(SearchProvider.PARALLEL, "fixture-parallel", server.url("/v1/search").toString()))
        val result = search.search("Android API", "pw", scope = "developer.android.com")
        assertEquals(SearchProvider.PARALLEL, result.provider)
        val card = result.cards.single()
        assertEquals(Kind.WEB, card.kind)
        assertEquals("Parallel AI", card.source)
        assertEquals("2026-11-25", card.subtitle)
        assertEquals("第一段 第二段", card.detail)
        assertEquals("https://developer.android.com/", card.url)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/search", request.path)
        assertEquals("fixture-parallel", request.getHeader("x-api-key"))
        assertNull(request.getHeader("X-Subscription-Token"))
        val body = jsonObject(request.body.readUtf8())
        assertEquals("Android API", body["search_queries"].items().single().text())
        assertEquals("fast", body.str("mode"))
        assertNull(body["max_results"])
        val advanced = body["advanced_settings"].fields()
        assertEquals(8, advanced.int("max_results"))
        val policy = advanced["source_policy"].fields()
        assertEquals("developer.android.com", policy["include_domains"].items().single().text())
        assertTrue(policy.str("after_date").matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
    }

    @Test
    fun parallelFailureFallsBackToBraveCompatibleGetWithItsOwnCredentials() = fixture { server, http ->
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setBody("""{"web":{"results":[
            {"title":"Brave result","url":"https://example.test/","description":"Matched","age":"昨天"}
        ]}}"""))
        val search = WebSearch(http,
            SearchConnection(SearchProvider.PARALLEL, "fixture-parallel", server.url("/v1/search").toString()),
            SearchConnection(SearchProvider.BRAVE, "fixture-brave", server.url("/brave-compat").toString()))
        val result = search.search("Android", "pd", scope = "example.test")
        assertEquals(SearchProvider.BRAVE, result.provider)
        assertEquals(SearchProvider.PARALLEL, result.fallbackFrom)
        assertTrue(result.fallbackReason.orEmpty().contains("401"))
        assertEquals("Brave Search", result.cards.single().source)
        assertEquals("Parallel AI", result.metadata("Android").str("fallback_from"))
        assertEquals("fixture-parallel", server.takeRequest().getHeader("x-api-key"))
        val backup = server.takeRequest()
        assertEquals("GET", backup.method)
        assertEquals("site:example.test Android", backup.requestUrl?.queryParameter("q"))
        assertEquals("pd", backup.requestUrl?.queryParameter("freshness"))
        assertEquals("fixture-brave", backup.getHeader("X-Subscription-Token"))
        assertNull(backup.getHeader("x-api-key"))
    }

    @Test
    fun malformedBraveResponseFallsBackButAValidEmptyResponseDoesNot() = fixture { server, http ->
        server.enqueue(MockResponse().setBody("""{"unexpected":"wrong schema"}"""))
        server.enqueue(MockResponse().setBody("""{"results":[]}"""))
        server.enqueue(MockResponse().setBody("""{"query":{"original":"Android"},"web":{"results":[]}}"""))
        val search = WebSearch(http,
            SearchConnection(SearchProvider.BRAVE, "fixture-brave", server.url("/brave-compat").toString()),
            SearchConnection(SearchProvider.PARALLEL, "fixture-parallel", server.url("/v1/search").toString()))
        val redirected = search.search("Android")
        assertEquals(SearchProvider.PARALLEL, redirected.provider)
        assertEquals(SearchProvider.BRAVE, redirected.fallbackFrom)
        assertTrue(redirected.cards.isEmpty())
        val empty = search.search("Android")
        assertEquals(SearchProvider.BRAVE, empty.provider)
        assertNull(empty.fallbackFrom)
        assertTrue(empty.cards.isEmpty())
        assertEquals(3, server.requestCount)
    }

    private fun stream(vararg events: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(events.joinToString("") { "data: $it\n\n" })

    @Test
    fun openAiStreamsFragmentsAndPostsToolResultsWithOriginalCallId() = fixture { server, http ->
        server.enqueue(stream(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_123","function":{"name":"get_local_time","arguments":"{"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"}"}}]},"finish_reason":"tool_calls"}]}""",
            "[DONE]"
        ))
        server.enqueue(stream(
            """{"choices":[{"delta":{"content":"现在"},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"content":"是九点"},"finish_reason":"stop"}]}""", "[DONE]"
        ))
        val model = ModelConfig("OpenAI", server.url("/v1").toString(), "LOCAL_TEST_CREDENTIAL", "test")
        val s = StreamingModels(http).session(model, "system", listOf(Message("user", "几点")), emptyList())
        val call = s.next { }.single()
        assertEquals("call_123", call.id)
        assertEquals("get_local_time", call.name)
        assertTrue(call.valid)
        s.returnResults(listOf(call to ToolResult("测试时钟", obj("hour" to 9), live = false)))
        val text = StringBuilder()
        assertTrue(s.next { text.append(it) }.isEmpty())
        assertEquals("现在是九点", text.toString())
        assertEquals("/v1/chat/completions", server.takeRequest().path)
        val sent = jsonObject(server.takeRequest().body.readUtf8())["messages"].items().last().fields()
        assertEquals("call_123", sent.str("tool_call_id"))
        assertEquals("link_or_local", jsonObject(sent.str("content")).str("origin"))
    }

    @Test
    fun geminiPreservesThoughtSignatureAndFunctionResponseIds() = fixture { server, http ->
        server.enqueue(stream(
            """{"candidates":[{"content":{"parts":[{"thought":true,"text":"hidden"},{"thoughtSignature":"opaque","functionCall":{"id":"native_1","name":"lookup","args":{"q":"gta"}}}]},"finishReason":"STOP"}]}"""
        ))
        server.enqueue(stream("""{"candidates":[{"content":{"parts":[{"text":"完成"}]},"finishReason":"STOP"}]}"""))
        val session = StreamingModels(http).session(ModelConfig("Gemini", server.url("/v1beta").toString(),
            "LOCAL_TEST_CREDENTIAL", "gemini-test"), "sys", listOf(Message("user", "query", Picture("YQ=="))), emptyList())
        val text = StringBuilder()
        val call = session.next { text.append(it) }.single()
        assertTrue(text.isEmpty())
        session.returnResults(listOf(call to ToolResult("来源")))
        assertTrue(session.next { text.append(it) }.isEmpty())
        assertEquals("完成", text.toString())
        val first = server.takeRequest()
        assertEquals("/v1beta/models/gemini-test:streamGenerateContent?alt=sse", first.path)
        assertTrue(first.body.readUtf8().contains("inlineData"))
        val body = jsonObject(server.takeRequest().body.readUtf8())["contents"].items()
        assertEquals("opaque", body[1].fields()["parts"].items()[1].fields().str("thoughtSignature"))
        assertEquals("native_1", body.last().fields()["parts"].items().single().fields()["functionResponse"].fields().str("id"))
    }

    @Test
    fun retriesReadOn503AndSurfacesUnauthorizedModel() = fixture { server, http ->
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        assertEquals(true, http.get(server.url("/read").toString()).bool("ok"))
        assertEquals(2, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"secret":"never printed"}"""))
        val session = StreamingModels(http).session(ModelConfig("OpenAI", server.url("/v1").toString(),
            "LOCAL_TEST_CREDENTIAL", "test"), "", emptyList(), emptyList())
        val e = serviceAttempt { session.next {} }.exceptionOrNull()
        assertTrue(e is HttpStatus)
        assertFalse(serviceMessage(e!!).contains("never printed"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun rejectsTruncatedStreamAndPlainHttp() = fixture { server, http ->
        server.enqueue(stream("""{"choices":[{"delta":{"content":"partial"}}]}"""))
        val session = StreamingModels(http).session(ModelConfig("OpenAI", server.url("/v1").toString(),
            "LOCAL_TEST_CREDENTIAL", "test"), "", emptyList(), emptyList())
        assertTrue(serviceAttempt { session.next {} }.exceptionOrNull() is ServiceError)
        assertTrue(runCatching { Http.endpoint("http://localhost/v1") }.exceptionOrNull() is ServiceError)
    }

    @Test
    fun chatGptUsesSelectedModelAndReplaysNamespacedToolResults() = fixture { server, http ->
        server.enqueue(stream(
            """{"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","id":"rs_fixture","encrypted_content":"opaque"},{"type":"function_call","namespace":"andmore","name":"get_local_time","call_id":"call_fixture","arguments":"{}"}]}}"""
        ))
        server.enqueue(stream(
            """{"type":"response.output_text.delta","delta":"现在"}""",
            """{"type":"response.output_text.delta","delta":"是九点"}""",
            """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"现在是九点"}]}]}}"""
        ))
        var tokenCalls = 0
        val model = ModelConfig(CHATGPT_NAME, server.url("/v1").toString(), "", "selected-model") { "token-${++tokenCalls}" }
        val tool = Tool("get_local_time", "时间", "查询时间", obj("type" to "object"), emptySet(), "测试") {
            ToolResult("测试时钟")
        }
        val session = StreamingModels(http).session(model, "instructions",
            listOf(Message("user", "图片", Picture("YQ=="))), listOf(tool))
        val call = session.next {}.single()
        assertEquals("get_local_time", call.name)
        session.returnResults(listOf(call to ToolResult("测试时钟", obj("hour" to 9))))
        val text = StringBuilder()
        assertTrue(session.next { text.append(it) }.isEmpty())
        assertEquals("现在是九点", text.toString())
        val initial = server.takeRequest()
        assertEquals("/v1/responses", initial.path)
        assertEquals("Bearer token-1", initial.getHeader("Authorization"))
        val body = jsonObject(initial.body.readUtf8())
        assertEquals("selected-model", body.str("model"))
        assertEquals(false, body.bool("store"))
        assertEquals(true, body.bool("stream"))
        assertEquals("namespace", body["tools"].items().single().fields().str("type"))
        assertTrue(body.toString().contains("input_image"))
        val followup = server.takeRequest()
        assertEquals("Bearer token-2", followup.getHeader("Authorization"))
        val input = jsonObject(followup.body.readUtf8())["input"].items().map { it.fields() }
        assertTrue(input.any { it.str("encrypted_content") == "opaque" })
        assertEquals("call_fixture", input.last().str("call_id"))
        assertEquals("function_call_output", input.last().str("type"))
    }

    @Test
    fun apiModelCatalogListsSelectableIdsWithProviderHeaders() = fixture { server, http ->
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"one"},{"id":"two"},{"id":"one"}]}"""))
        val open = apiModels(http, "兼容", server.url("/v1/chat/completions").toString(), "fixture")
        assertEquals(listOf("one", "two"), open.map { it.id })
        assertEquals("/v1/models", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"models":[{"name":"models/gemini-fixture","displayName":"Gemini","supportedGenerationMethods":["generateContent"]},{"name":"models/embedding","supportedGenerationMethods":["embedContent"]}]}"""))
        val google = apiModels(http, "Gemini", server.url("/v1beta").toString(), "fixture")
        assertEquals(listOf("gemini-fixture"), google.map { it.id })
        assertEquals("fixture", server.takeRequest().getHeader("x-goog-api-key"))
    }

    @Test
    fun compatibleStreamingAddsUsageOnlyWhenRequestedAndRecordsActualTokens() = fixture { server, http ->
        val response = { stream(
            """{"model":"gpt-6-luna","choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""",
            """{"model":"gpt-6-luna","choices":[],"usage":{"prompt_tokens":100,"completion_tokens":12,"prompt_tokens_details":{"cached_tokens":60}}}""",
            "[DONE]"
        ).setHeader("x-ratelimit-remaining-tokens", "4321").setHeader("x-ratelimit-reset-tokens", "15s") }
        val config = ModelConfig("兼容", server.url("/proxy/v1").toString(), "fixture", "routing-alias")
        for (requestUsage in listOf(false, true)) {
            server.enqueue(response())
            val meter = UsageMeter()
            val session = StreamingModels(http).session(config.copy(requestUsage = requestUsage, onUsage = meter::record),
                "", listOf(Message("user", "hi")), emptyList())
            assertTrue(session.next {}.isEmpty())
            assertEquals("0.0000106", meter.summary()?.usd)
            assertEquals(4321L, meter.summary()?.tokensRemaining)
            val body = jsonObject(server.takeRequest().body.readUtf8())
            assertEquals(if (requestUsage) true else null, body["stream_options"].fields().bool("include_usage"))
        }
    }

    @Test
    fun gmailReadsOnlyMetadataAndDouyinRejectsUnverifiedCardLinks() =
        fixture(setOf("gmail.googleapis.com", "open.douyin.com")) { server, http ->
            val platforms = DailyPlatforms(http, WebSearch(http, SearchConnection(SearchProvider.BRAVE, "", "")))
            server.enqueue(MockResponse().setBody("""{"messages":[{"id":"prod_fixture"}]}"""))
            server.enqueue(MockResponse().setBody("""{"id":"prod_fixture","threadId":"thread_fixture","internalDate":"1000","payload":{"headers":[{"name":"Subject","value":"测试邮件"}]}}"""))
            val gmail = platforms.gmail("is:unread", "fixture")
            assertEquals("测试邮件", gmail.cards.single().title)
            assertTrue(gmail.sensitive)
            val search = server.takeRequest()
            assertEquals("GET", search.method)
            assertEquals("is:unread", search.requestUrl?.queryParameter("q"))
            assertEquals("Bearer fixture", search.getHeader("Authorization"))
            assertEquals("metadata", server.takeRequest().requestUrl?.queryParameter("format"))

            val missing = platforms.douyin("fixture", "")
            assertNotNull(missing.error)
            assertFalse(missing.live)
            server.enqueue(MockResponse().setBody("""{"data":{"error_code":0,"list":[{"title":"测试","share_url":"https://www.douyin.com/video/1"},{"title":"不可信链接","share_url":"https://douyin.com.example.org/video/2"}]}}"""))
            val douyin = platforms.douyin("fixture", "token")
            assertEquals(listOf("测试", "在抖音搜索"), douyin.cards.map { it.title })
            val request = server.takeRequest()
            assertEquals("/video/search/", request.requestUrl?.encodedPath)
            assertEquals("token", request.getHeader("access-token"))
        }

}
