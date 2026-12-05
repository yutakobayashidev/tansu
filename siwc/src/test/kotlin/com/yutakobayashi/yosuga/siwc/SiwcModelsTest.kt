package com.yutakobayashi.yosuga.siwc

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class SiwcModelsTest {
  private val server = MockWebServer()

  @Before
  fun setUp() {
    server.start()
  }

  @After
  fun tearDown() {
    server.shutdown()
  }

  private fun client() = SiwcModelsClient(url = server.url("/v1/models").toString(), timeoutMillis = 2_000)

  @Test
  fun `一覧に出す、画像を入力できるモデルだけを応答の順で返す`() {
    val body =
      """
      {"models": [
        {"slug": "vision-b", "visibility": "list", "input_modalities": ["text", "image"]},
        {"slug": "text-only", "visibility": "list", "input_modalities": ["text"]},
        {"slug": "hidden", "visibility": "hide", "input_modalities": ["text", "image"]},
        {"slug": "vision-a", "visibility": "list", "input_modalities": ["image"]},
        {"slug": "no-modalities", "visibility": "list"},
        {"visibility": "list", "input_modalities": ["image"]},
        "not-an-object"
      ]}
      """

    assertEquals(listOf("vision-b", "vision-a"), SiwcModelsClient.parse(body))
  }

  @Test
  fun `公開 API の data 形式や JSON でない本文は読めない`() {
    assertNull(SiwcModelsClient.parse("""{"data": [{"id": "gpt"}]}"""))
    assertNull(SiwcModelsClient.parse("not json"))
  }

  @Test
  fun `アクセストークンを付けて GET し、リダイレクトに従わない`() = runBlocking {
    server.enqueue(
      MockResponse().setBody("""{"models": [{"slug": "m", "visibility": "list", "input_modalities": ["image"]}]}""")
    )

    assertEquals(SiwcModelsResult.Success(listOf("m")), client().listModels("access-1"))
    val request = server.takeRequest()
    assertEquals("GET", request.method)
    assertEquals("/v1/models", request.path)
    assertEquals("Bearer access-1", request.getHeader("Authorization"))

    server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/elsewhere")))
    assertEquals(SiwcModelsResult.Failed(302), client().listModels("access-1"))
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `401 と 403 は認証の失敗、それ以外はエラーとして返す`() = runBlocking {
    server.enqueue(MockResponse().setResponseCode(403))
    server.enqueue(MockResponse().setResponseCode(500))
    server.enqueue(MockResponse().setBody("""{"data": []}"""))

    assertEquals(SiwcModelsResult.Unauthorized(403), client().listModels("t"))
    assertEquals(SiwcModelsResult.Failed(500), client().listModels("t"))
    assertEquals(SiwcModelsResult.Failed(200), client().listModels("t"))
  }

  @Test
  fun `モデルを選んでいなければ既定のモデルを使い、選んだら保存する`() {
    val store =
      object : SiwcModelStore {
        var stored: String? = null

        override fun read(): String? = stored

        override fun write(model: String) {
          stored = model
        }
      }
    val preference = SiwcModelPreference(store)
    assertEquals("gpt-6.2-sol", preference.model.value)

    preference.select("vision-a")

    assertEquals("vision-a", preference.model.value)
    assertEquals("vision-a", store.stored)
    assertEquals("vision-a", SiwcModelPreference(store).model.value)
    assertThrows(IllegalArgumentException::class.java) { preference.select(" ") }
  }
}
