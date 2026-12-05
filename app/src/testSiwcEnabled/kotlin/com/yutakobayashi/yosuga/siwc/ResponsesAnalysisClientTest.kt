package com.yutakobayashi.yosuga.siwc

import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.AnalysisImage
import com.yutakobayashi.yosuga.data.analysis.CardReading
import com.yutakobayashi.yosuga.testing.AnalysisFixture
import com.yutakobayashi.yosuga.testing.Golden
import com.yutakobayashi.yosuga.testing.Sse
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/** `yosuga.siwc=true` のビルドだけで走る。 */
class ResponsesAnalysisClientTest {
  private val server = MockWebServer()

  @Before
  fun setUp() {
    server.start()
  }

  @After
  fun tearDown() {
    server.shutdown()
  }

  /** `subscription_sharing_unsupported_capability` で受け取った `error.param`。 */
  private val unsupportedParams = mutableListOf<String?>()

  private fun client() =
    ResponsesAnalysisClient(
      endpoint = server.url("/v1/responses"),
      connectTimeoutMillis = 2_000,
      callTimeoutMillis = 2_000,
      diagnostics = { unsupportedParams += it },
    )

  private suspend fun analyze() = client().analyze(TOKEN, MODEL, listOf(AnalysisImage(IMAGE, "image/png")))

  private fun enqueueStream(events: List<Sse.Event>) = server.enqueue(Sse.response(events))

  private fun event(json: String) = Sse.Event(json, Json.parseToJsonElement(json).jsonObject["type"]!!.jsonPrimitive.content)

  @Test
  fun `要求本文は store false で、temperature・max_output_tokens・system ロールを含まない`() = runTest {
    // AC24
    enqueueStream(Sse.responsesEvents(AnalysisFixture.JapaneseSingle.content))

    analyze()

    assertEquals(1, server.requestCount)
    val request = server.takeRequest()
    assertEquals("POST", request.method)
    assertEquals("/v1/responses", request.path)
    assertEquals("Bearer $TOKEN", request.getHeader("Authorization"))
    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
    assertEquals(JsonPrimitive(false), body["store"])
    assertEquals(JsonPrimitive(true), body["stream"])
    assertFalse("temperature" in body)
    assertFalse("max_output_tokens" in body)
    val roles = body["input"]!!.jsonArray.map { it.jsonObject["role"]!!.jsonPrimitive.content }
    assertEquals(listOf("user"), roles)
    assertEquals(CardReading.INSTRUCTIONS, body["instructions"]!!.jsonPrimitive.content)
    assertEquals(MODEL, body["model"]!!.jsonPrimitive.content)
    val format = body["text"]!!.jsonObject["format"]!!.jsonObject
    assertEquals("json_schema", format["type"]!!.jsonPrimitive.content)
    assertEquals(JsonPrimitive(true), format["strict"])
    assertEquals(CardReading.SCHEMA_NAME, format["name"]!!.jsonPrimitive.content)
    assertEquals(CardReading.schema, format["schema"])
    val image = body["input"]!!.jsonArray.single().jsonObject["content"]!!.jsonArray.single().jsonObject
    assertEquals("input_image", image["type"]!!.jsonPrimitive.content)
    assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(IMAGE), image["image_url"]!!.jsonPrimitive.content)
  }

  @Test
  fun `要求本文がゴールデンと一致する`() = runTest {
    // 指示文・スキーマ・画像の埋め込み方を変えたら、ゴールデンの差分で確認する。
    enqueueStream(Sse.responsesEvents("""{"cards":[]}"""))

    analyze()

    val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8())
    Golden.assertMatches("analysis/responses-request.json", prettyJson.encodeToString(body) + "\n")
  }

  private suspend fun analyzeTwoSided() =
    client().analyze(TOKEN, MODEL, listOf(AnalysisImage(IMAGE, "image/png"), AnalysisImage(BACK, "image/jpeg")))

  @Test
  fun `表と裏の 2 枚を 1 回の要求で表・裏の順に送る`() = runTest {
    // ADR 0014
    enqueueStream(Sse.responsesEvents(AnalysisFixture.JapaneseSingle.content))

    assertEquals(AnalysisFixture.JapaneseSingle.result, analyzeTwoSided())

    assertEquals(1, server.requestCount)
    val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    assertEquals(CardReading.instructions(2), body["instructions"]!!.jsonPrimitive.content)
    val images = body["input"]!!.jsonArray.single().jsonObject["content"]!!.jsonArray.map { it.jsonObject }
    assertEquals(listOf("input_image", "input_image"), images.map { it["type"]!!.jsonPrimitive.content })
    assertEquals(
      listOf(
        "data:image/png;base64," + Base64.getEncoder().encodeToString(IMAGE),
        "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(BACK),
      ),
      images.map { it["image_url"]!!.jsonPrimitive.content },
    )
  }

  @Test
  fun `両面の要求本文がゴールデンと一致する`() = runTest {
    enqueueStream(Sse.responsesEvents("""{"cards":[]}"""))

    analyzeTwoSided()

    val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8())
    Golden.assertMatches("analysis/responses-request-two-sided.json", prettyJson.encodeToString(body) + "\n")
  }

  @Test
  fun `SSE の断片を読み、output_text_done の本文を名刺の一覧にする`() = runTest {
    for (fixture in AnalysisFixture.entries) {
      enqueueStream(Sse.responsesEvents(fixture.content, chunkSize = 7))

      assertEquals(fixture.name, fixture.result, analyze())
    }
    assertEquals(AnalysisFixture.entries.size, server.requestCount)
  }

  @Test
  fun `output_text_done が無ければ response_completed の output から読む`() = runTest {
    val text = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(AnalysisFixture.ThreePeople.content))
    enqueueStream(
      listOf(
        event("""{"type":"response.created","response":{"status":"in_progress"}}"""),
        event(
          """{"type":"response.completed","response":{"status":"completed","output":[""" +
            """{"type":"reasoning","summary":[]},""" +
            """{"type":"message","role":"assistant","content":[{"type":"output_text","text":$text}]}]}}"""
        ),
      )
    )

    assertEquals(AnalysisFixture.ThreePeople.result, analyze())
  }

  @Test
  fun `response_completed の前に応答が終わったら途中切断として扱う`() = runTest {
    val events = Sse.responsesEvents(AnalysisFixture.ThreePeople.content)
    enqueueStream(events.dropLast(2))

    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.Network), analyze())
  }

  @Test
  fun `本文の途中で接続が切れたら途中切断として扱う`() = runTest {
    server.enqueue(
      Sse.response(Sse.responsesEvents(AnalysisFixture.ThreePeople.content))
        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
    )

    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.Network), analyze())
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `スキーマに合わない本文は応答不正にする`() = runTest {
    val mismatches =
      listOf(
        // 必須の項目が欠けている。
        """{"cards":[{"fn":"山田 太郎"}]}""",
        // スキーマに無い項目がある。
        withExtraProperty(AnalysisFixture.JapaneseSingle.content),
        // JSON でない。
        "not json",
      )
    for (text in mismatches) {
      enqueueStream(Sse.responsesEvents(text))

      assertEquals(text, AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse), analyze())
    }
  }

  @Test
  fun `拒否・打ち切り・失敗のイベントは応答不正にする`() = runTest {
    val streams =
      listOf(
        listOf(
          event("""{"type":"response.refusal.done","refusal":"I can't help with that."}"""),
          event("""{"type":"response.completed","response":{"status":"completed"}}"""),
        ),
        listOf(event("""{"type":"response.incomplete","response":{"status":"incomplete"}}""")),
        listOf(event("""{"type":"response.failed","response":{"status":"failed","error":{"code":"server_error"}}}""")),
        listOf(event("""{"type":"error","code":"invalid_json_schema","message":"x"}""")),
        listOf(Sse.Event("not json")),
      )
    for (events in streams) {
      enqueueStream(events)

      assertEquals(events.toString(), AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse), analyze())
    }
  }

  @Test
  fun `HTTP の失敗と SIWC のエラーコードを共通の分類に写し、送り直さない`() = runTest {
    val cases =
      listOf(
        MockResponse().setResponseCode(401) to AnalysisFailure.ReauthenticationRequired,
        MockResponse().setResponseCode(403) to AnalysisFailure.Restricted,
        MockResponse().setResponseCode(429) to AnalysisFailure.RateLimited,
        MockResponse().setResponseCode(503) to AnalysisFailure.TemporarilyUnavailable,
        MockResponse().setResponseCode(400) to AnalysisFailure.InvalidResponse,
        MockResponse().setResponseCode(302).setHeader("Location", "https://example.invalid/") to AnalysisFailure.InvalidResponse,
        MockResponse()
          .setResponseCode(429)
          .setBody("""{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}""") to AnalysisFailure.UsageLimitReached,
        MockResponse()
          .setResponseCode(503)
          .setBody("""{"error":{"code":"subscription_sharing_usage_unavailable"}}""") to AnalysisFailure.TemporarilyUnavailable,
        MockResponse()
          .setResponseCode(503)
          .setBody("""{"detail":{"code":"subscription_sharing_user_unavailable"}}""") to AnalysisFailure.TemporarilyUnavailable,
        // 知らないコードは HTTP 状態で決める。
        MockResponse()
          .setResponseCode(403)
          .setBody("""{"error":{"code":"some_future_code"}}""") to AnalysisFailure.Restricted,
        // `detail` の文字列は診断用の文で、分類には使わない。
        MockResponse()
          .setResponseCode(401)
          .setBody("""{"detail":"subscription_sharing_user_not_eligible"}""") to AnalysisFailure.ReauthenticationRequired,
      )
    for ((response, failure) in cases) {
      server.enqueue(response)

      assertEquals(AnalysisClientResult.Failed(failure), analyze())
    }
    assertEquals(cases.size, server.requestCount)
  }

  @Test
  fun `ストリーム中の利用上限のエラーも共通の分類に写す`() = runTest {
    enqueueStream(listOf(event("""{"type":"error","code":"subscription_sharing_usage_limit_exceeded","message":"x"}""")))

    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.UsageLimitReached), analyze())
  }

  @Test
  fun `ストリーム途中の response_failed も同じ表で分類する`() = runTest {
    val cases =
      listOf(
        "subscription_sharing_usage_limit_exceeded" to AnalysisFailure.UsageLimitReached,
        "subscription_sharing_usage_unavailable" to AnalysisFailure.TemporarilyUnavailable,
        "subscription_sharing_user_unavailable" to AnalysisFailure.TemporarilyUnavailable,
        "subscription_sharing_user_not_eligible" to AnalysisFailure.AccountNotEligible,
        "subscription_sharing_invalid_user" to AnalysisFailure.ReauthenticationRequired,
        "chatpass_v2_invalid_authorization_context" to AnalysisFailure.Restricted,
        "subscription_sharing_unsupported_capability" to AnalysisFailure.InvalidResponse,
        // HTTP 状態が無いので、知らないコードは応答不正にする。
        "some_future_code" to AnalysisFailure.InvalidResponse,
      )
    for ((code, failure) in cases) {
      enqueueStream(
        listOf(
          event("""{"type":"response.created","response":{"status":"in_progress"}}"""),
          event("""{"type":"response.output_text.delta","delta":"{\"cards\""}"""),
          event("""{"type":"response.failed","response":{"status":"failed","error":{"code":"$code","message":"x"}}}"""),
        )
      )

      assertEquals(code, AnalysisClientResult.Failed(failure), analyze())
    }
    assertEquals(cases.size, server.requestCount)
  }

  @Test
  fun `unsupported_capability は応答不正にし、error_param を開発者向けに残す`() = runTest {
    server.enqueue(
      MockResponse()
        .setResponseCode(400)
        .setBody("""{"error":{"code":"subscription_sharing_unsupported_capability","param":"service_tier","message":"x"}}""")
    )
    enqueueStream(
      listOf(
        event(
          """{"type":"response.failed","response":{"status":"failed","error":{"code":"subscription_sharing_unsupported_capability","param":"input[0].content[0]"}}}"""
        )
      )
    )

    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse), analyze())
    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.InvalidResponse), analyze())
    assertEquals(listOf<String?>("service_tier", "input[0].content[0]"), unsupportedParams)
  }

  @Test
  fun `503 に Retry-After 0 が付いても送り直さない`() = runTest {
    server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
    enqueueStream(Sse.responsesEvents(AnalysisFixture.NoCard.content))

    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.TemporarilyUnavailable), analyze())
    assertEquals(1, server.requestCount)
  }

  /** 最初の名刺に、スキーマに無い項目を足す。 */
  private fun withExtraProperty(content: String): String {
    val root = Json.parseToJsonElement(content).jsonObject
    val cards = root["cards"]!!.jsonArray
    val first = JsonObject(cards.first().jsonObject + ("extra" to JsonPrimitive("x")))
    return JsonObject(root + ("cards" to JsonArray(listOf(first) + cards.drop(1)))).toString()
  }

  private companion object {
    const val TOKEN = "siwc-access-token-fixture"
    const val MODEL = "model-fixture"
    val IMAGE = byteArrayOf(1, 2, 3, 4)
    val BACK = byteArrayOf(5, 6, 7, 8)
    val prettyJson = Json { prettyPrint = true }
  }
}
