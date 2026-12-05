package com.yutakobayashi.yosuga.siwc

import java.io.IOException
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.mockwebserver.MockResponse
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

  @Test
  fun `名前を解決できなければ待って送り直し、それでも駄目なら通信エラーにする`() {
    // 承認中は裏にあり、Android 15 以降は通信を止められる。前面に戻った直後は、まだ名前を解決できない。
    val waits = mutableListOf<Long>()
    val failures = mutableListOf<IOException>()
    val client =
      SiwcTokenClient(
        SiwcEndpoints(authorizeUrl = "https://example.invalid/authorize", tokenUrl = "https://unresolvable.invalid/token"),
        diagnostics = { _, error -> failures += error },
        unresolvedRetryMillis = listOf(10, 20),
        sleep = { waits += it },
      )

    assertEquals(TokenResult.NetworkError, client.exchangeCode("client", "code", "verifier", "http://127.0.0.1/cb"))

    assertEquals(listOf(10L, 20L), waits)
    assertEquals(3, failures.size)
  }

  @Test
  fun `応答を受け取れなかった失敗は送り直さない`() {
    // コードは相手に届いているかもしれない。認可コードは 1 回しか使えない。
    val server = MockWebServer().apply { start() }
    server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
    val waits = mutableListOf<Long>()
    val client =
      SiwcTokenClient(
        SiwcEndpoints(authorizeUrl = "https://example.invalid/authorize", tokenUrl = server.url("/oauth/token").toString()),
        diagnostics = { _, _ -> },
        sleep = { waits += it },
      )

    assertEquals(TokenResult.NetworkError, client.exchangeCode("client", "code", "verifier", "http://127.0.0.1/cb"))

    assertEquals(1, server.requestCount)
    assertEquals(emptyList<Long>(), waits)
    server.shutdown()
  }

  @Test
  fun `更新は、名前を解決できなくても送り直さない`() {
    val waits = mutableListOf<Long>()
    val client =
      SiwcTokenClient(
        SiwcEndpoints(authorizeUrl = "https://example.invalid/authorize", tokenUrl = "https://unresolvable.invalid/token"),
        diagnostics = { _, _ -> },
        sleep = { waits += it },
      )

    assertEquals(TokenResult.NetworkError, client.refresh("client", "refresh"))

    assertEquals(emptyList<Long>(), waits)
  }
}
