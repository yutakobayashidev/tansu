package dev.yutakobayashi.tansu.siwc

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

class InMemorySiwcCredentialStore(var stored: SiwcCredentials? = null) : SiwcCredentialStore {
  override fun read(): SiwcCredentials? = stored

  override fun write(credentials: SiwcCredentials) {
    stored = credentials
  }

  override fun clear() {
    stored = null
  }
}

/** 認可 URL のクエリを読む。 */
fun queryOf(url: String): Map<String, String> = LoopbackCallbackServer.parseQuery(URI(url).rawQuery)

/**
 * 利用者が承認した後のブラウザの代わりに、認可 URL の `redirect_uri` へコールバックを送る。
 *
 * [params] を返す関数は、認可 URL のクエリ（`state` など）を受け取る。
 */
fun browserRedirectingWith(params: (authorizeQuery: Map<String, String>) -> Map<String, String>):
  suspend (String) -> Boolean = { url ->
  val query = queryOf(url)
  val redirect = query.getValue("redirect_uri")
  val callbackQuery = params(query).entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
  // サーバーは openAuthorization が戻ってから accept するので、別スレッドで送る。
  thread {
    val connection = URL("$redirect?$callbackQuery").openConnection() as HttpURLConnection
    try {
      connection.responseCode
    } finally {
      connection.disconnect()
    }
  }
  true
}
