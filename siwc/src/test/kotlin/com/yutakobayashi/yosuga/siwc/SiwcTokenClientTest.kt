package com.yutakobayashi.yosuga.siwc

import java.io.IOException
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SiwcTokenClientTest {
  @Test
  fun `OAuth のエラーコードを読む`() {
    assertEquals("invalid_grant", SiwcTokenClient.parseError("""{"error":"invalid_grant"}"""))
    assertEquals("invalid_grant", SiwcTokenClient.parseError("""{"error":{"code":"invalid_grant","message":"x"}}"""))
    assertNull(SiwcTokenClient.parseError("<html>"))
    assertNull(SiwcTokenClient.parseError(null))
  }

  @Test
  fun `access_token の無い成功応答は読めないものとして扱う`() {
    assertNull(SiwcTokenClient.parseSuccess("""{"token_type":"Bearer"}"""))
    assertNull(SiwcTokenClient.parseSuccess("not json"))
  }

  @Test
  fun `Bearer 以外の種類のトークンは使わない（RFC 6749 7_1）`() {
    assertEquals("a", SiwcTokenClient.parseSuccess("""{"access_token":"a","token_type":"bearer"}""")?.accessToken)
    assertNull(SiwcTokenClient.parseSuccess("""{"access_token":"a","token_type":"mac"}"""))
    assertNull(SiwcTokenClient.parseSuccess("""{"access_token":"a"}"""))
  }

  @Test
  fun `接続できなければ通信エラーにし、例外を知らせる`() {
    val server = MockWebServer().apply { start() }
    val tokenUrl = server.url("/oauth/token").toString()
    server.shutdown()
    val failures = mutableListOf<IOException>()
    val client =
      SiwcTokenClient(
        SiwcEndpoints(authorizeUrl = "https://example.invalid/authorize", tokenUrl = tokenUrl),
        diagnostics = { _, error -> failures += error },
      )

    assertEquals(TokenResult.NetworkError, client.exchangeCode("client", "code", "verifier", "http://127.0.0.1/cb"))
    assertEquals(1, failures.size)
  }
}
