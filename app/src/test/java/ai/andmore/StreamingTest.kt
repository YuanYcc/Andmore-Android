package ai.andmore

import ai.andmore.agent.*
import ai.andmore.auth.CHATGPT_NAME
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class StreamingTest {
    private fun fixture(block: suspend (MockWebServer, Http) -> Unit) = runBlocking {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val server = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val client = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { web ->
            web.useHttps(server.sslSocketFactory(), false)
            web.start()
            val http = Http(OkHttpClient.Builder().followRedirects(false)
                .sslSocketFactory(client.sslSocketFactory(), client.trustManager).build())
            block(web, http)
        }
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

}
