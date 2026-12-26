package com.twtrubiks.treesay

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.rules.ExternalResource
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** 照排好的順序回話的假 Claude（[DailyLifeTest]、[EveryButtonTest]、[OvernightTest]）；沒排的請求回 404。測試結束時順便把 key 清掉。 */
class ScriptedClaude(private val container: AppContainer) : ExternalResource() {
    private val mapper = ObjectMapper()
    private val server = MockWebServer()
    private val replies = ArrayDeque<MockResponse>()

    /** 收到的種樹與週報請求。 */
    val requests = CopyOnWriteArrayList<JsonNode>()

    override fun before() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // 存 key 之前會拿它列一次模型
                if (request.method == "GET") return json("""{"data":[],"has_more":false,"first_id":null,"last_id":null}""")
                requests.add(mapper.readTree(request.body.readUtf8()))
                return synchronized(replies) { replies.removeFirstOrNull() } ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
        container.claudeBaseUrlForTests = server.url("/").toString()
    }

    override fun after() {
        container.claudeBaseUrlForTests = null
        container.keyStore.clear()
        server.shutdown()
    }

    fun fail(code: Int, type: String, message: String, delaySeconds: Long = 0) = reply(
        json("""{"type":"error","error":{"type":"$type","message":"$message"}}""")
            .setResponseCode(code)
            .setBodyDelay(delaySeconds, TimeUnit.SECONDS),
    )

    fun reply(text: String, stopReason: String = "end_turn", delaySeconds: Long = 1) = reply(
        json(
            mapper.createObjectNode().apply {
                put("id", "msg_scripted")
                put("type", "message")
                put("role", "assistant")
                put("model", "claude-opus-5-6")
                putArray("content").apply {
                    addObject().put("type", "thinking").put("thinking", "").put("signature", "EqQBCkYIBxgC")
                    addObject().put("type", "text").put("text", text)
                }
                put("stop_reason", stopReason)
                putNull("stop_sequence")
                putObject("usage").put("input_tokens", 2400).put("output_tokens", 900)
            }.toString(),
        ).setBodyDelay(delaySeconds, TimeUnit.SECONDS),
    )

    private fun reply(response: MockResponse) = synchronized(replies) { replies.addLast(response) }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
