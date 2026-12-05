package com.yutakobayashi.yosuga.data.auth

import com.yutakobayashi.yosuga.data.analysis.AnalysisImage
import com.yutakobayashi.yosuga.data.analysis.ChatCompletionsAnalysisClient
import com.yutakobayashi.yosuga.data.settings.AnalysisCredentials
import com.yutakobayashi.yosuga.testing.AnalysisFixture
import com.yutakobayashi.yosuga.testing.MockAnalysisServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class ByoAuthMethodTest {
  @get:Rule val api = MockAnalysisServer()

  private var credentials: AnalysisCredentials? = null
  private val method = ByoAuthMethod({ credentials }, MutableStateFlow(true), ChatCompletionsAnalysisClient(connectTimeoutMillis = 2_000, callTimeoutMillis = 2_000))

  @Test
  fun `設定が未完了なら解析クライアントを返さない`() = runTest {
    assertNull(method.analysisClient())
  }

  @Test
  fun `保存済みの資格情報を束ねて Chat Completions を呼ぶ`() = runTest {
    credentials = api.credentials
    api.enqueue(AnalysisFixture.ThreePeople)

    val result = method.analysisClient()!!.analyze(listOf(AnalysisImage(byteArrayOf(1), "image/png")))

    assertEquals(AnalysisFixture.ThreePeople.result, result)
    val request = api.takeRequest()
    assertEquals("/v1/chat/completions", request.path)
    assertEquals("Bearer ${MockAnalysisServer.API_KEY}", request.getHeader("Authorization"))
  }
}
