package dev.yutakobayashi.tansu.siwc

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 端末内の `127.0.0.1` で、認可のコールバックを 1 回だけ受ける HTTP サーバー。
 *
 * `localhost` は認可サーバーが受け付けないため、ホストは `127.0.0.1` に固定し、ポートは OS に選ばせる。
 * 同じ端末のほかのアプリも接続できるので、受けた値は [SiwcSession] が `state` で照合する。
 */
class LoopbackCallbackServer private constructor(private val socket: ServerSocket) : Closeable {

  val port: Int
    get() = socket.localPort

  val redirectUri: String
    get() = "http://$HOST:$port$CALLBACK_PATH"

  /**
   * [CALLBACK_PATH] への最初の GET を待ち、そのクエリを返す。返した後はサーバーを閉じる。
   *
   * ほかのパス（ブラウザが送る `/favicon.ico` など）には 404 を返して待ち続ける。
   * 呼び出し元のコルーチンがキャンセルされたらソケットを閉じて抜ける。
   */
  suspend fun receive(ioDispatcher: CoroutineDispatcher = Dispatchers.IO): Map<String, String> =
    coroutineScope {
      val closer = launch {
        try {
          awaitCancellation()
        } finally {
          close()
        }
      }
      try {
        withContext(ioDispatcher) { acceptUntilCallback() }
      } catch (e: SocketException) {
        // キャンセルでソケットを閉じたときの例外は、キャンセルとして伝える。
        currentCoroutineContext().ensureActive()
        throw e
      } finally {
        closer.cancel()
        close()
      }
    }

  override fun close() {
    socket.close()
  }

  private fun acceptUntilCallback(): Map<String, String> {
    while (true) {
      socket.accept().use { client -> handle(client)?.let { return it } }
    }
  }

  private fun handle(client: Socket): Map<String, String>? {
    client.soTimeout = READ_TIMEOUT_MILLIS
    val target =
      try {
        readRequestTarget(client)
      } catch (_: SocketTimeoutException) {
        null
      } catch (_: IOException) {
        null
      }
    val path = target?.substringBefore('?')
    if (target == null || path != CALLBACK_PATH) {
      respond(client, 404, "Not Found", NOT_FOUND_HTML)
      return null
    }
    respond(client, 200, "OK", DONE_HTML)
    return parseQuery(target.substringAfter('?', ""))
  }

  /** リクエスト行が `GET <target> HTTP/1.x` なら target を返す。ヘッダーは読み捨てる。 */
  private fun readRequestTarget(client: Socket): String? {
    val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
    val requestLine = reader.readLine() ?: return null
    while (true) {
      val header = reader.readLine() ?: break
      if (header.isEmpty()) break
    }
    val parts = requestLine.split(' ')
    if (parts.size != 3 || parts[0] != "GET" || !parts[2].startsWith("HTTP/1.")) return null
    return parts[1]
  }

  private fun respond(client: Socket, status: Int, reason: String, html: String) {
    val body = html.toByteArray(Charsets.UTF_8)
    val head =
      "HTTP/1.1 $status $reason\r\n" +
        "Content-Type: text/html; charset=utf-8\r\n" +
        "Content-Length: ${body.size}\r\n" +
        "Cache-Control: no-store\r\n" +
        "Connection: close\r\n\r\n"
    try {
      client.getOutputStream().apply {
        write(head.toByteArray(Charsets.ISO_8859_1))
        write(body)
        flush()
      }
    } catch (_: IOException) {
      // ブラウザが先に切断しても、受け取ったクエリは使える。
    }
  }

  companion object {
    const val HOST = "127.0.0.1"
    const val CALLBACK_PATH = "/auth/callback"
    private const val READ_TIMEOUT_MILLIS = 5_000

    private const val DONE_HTML =
      "<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">" +
        "<title>tansu</title><p>サインインの処理を続けています。tansu に戻ってください。</p>"
    private const val NOT_FOUND_HTML = "<!doctype html><title>404</title>"

    /** 空いているポートで待ち受けを始める。認可 URL を開く前に呼ぶ。 */
    fun open(): LoopbackCallbackServer =
      LoopbackCallbackServer(ServerSocket(0, BACKLOG, InetAddress.getByName(HOST)))

    private const val BACKLOG = 4

    internal fun parseQuery(query: String): Map<String, String> =
      query
        .split('&')
        .filter { it.isNotEmpty() }
        .associate { pair ->
          val key = pair.substringBefore('=')
          val value = pair.substringAfter('=', "")
          URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
  }
}
