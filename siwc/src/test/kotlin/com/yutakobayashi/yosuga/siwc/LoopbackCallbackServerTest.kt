package com.yutakobayashi.yosuga.siwc

import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopbackCallbackServerTest {
  @Test
  fun `127_0_0_1 で待ち受け、コールバックのクエリを返す`() = runBlocking {
    val server = LoopbackCallbackServer.open()
    assertTrue(server.redirectUri.matches(Regex("""http://127\.0\.0\.1:\d+/auth/callback""")))

    val received = async(Dispatchers.IO) { server.receive() }
    val status = get("${server.redirectUri}?code=c%2B1&state=s")

    assertEquals(200, status)
    assertEquals(mapOf("code" to "c+1", "state" to "s"), withTimeout(5_000) { received.await() })
  }

  @Test
  fun `ほかのパスには 404 を返して待ち続ける`() = runBlocking {
    val server = LoopbackCallbackServer.open()
    val received = async(Dispatchers.IO) { server.receive() }

    assertEquals(404, get("http://127.0.0.1:${server.port}/favicon.ico"))
    assertEquals(200, get("${server.redirectUri}?state=s"))
    assertEquals(mapOf("state" to "s"), withTimeout(5_000) { received.await() })
  }

  @Test
  fun `state の違うリクエストと読めないクエリには 400 を返して待ち続ける`() = runBlocking {
    val server = LoopbackCallbackServer.open()
    val received = async(Dispatchers.IO) { server.receive(expectedState = "s") }

    assertEquals(400, get("${server.redirectUri}?code=x&state=forged"))
    assertEquals(400, get("${server.redirectUri}?x=%zz&state=s"))
    assertEquals(200, get("${server.redirectUri}?code=c&state=s"))
    assertEquals(mapOf("code" to "c", "state" to "s"), withTimeout(5_000) { received.await() })
  }

  @Test
  fun `1 回受けたら閉じる`() = runBlocking {
    val server = LoopbackCallbackServer.open()
    val received = async(Dispatchers.IO) { server.receive() }
    get("${server.redirectUri}?state=s")
    withTimeout(5_000) { received.await() }

    val refused = runCatching { Socket("127.0.0.1", server.port).close() }.exceptionOrNull()
    assertTrue(refused is ConnectException)
  }

  @Test
  fun `キャンセルしたらソケットを閉じる`() = runBlocking {
    val server = LoopbackCallbackServer.open()
    val received = async(Dispatchers.IO) { server.receive() }
    Thread.sleep(100)
    received.cancel()
    received.join()

    val refused = runCatching { Socket("127.0.0.1", server.port).close() }.exceptionOrNull()
    assertTrue(refused is ConnectException)
  }

  private fun get(url: String): Int {
    var status = -1
    thread {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
          status = connection.responseCode
        } finally {
          connection.disconnect()
        }
      }
      .join(5_000)
    return status
  }
}
