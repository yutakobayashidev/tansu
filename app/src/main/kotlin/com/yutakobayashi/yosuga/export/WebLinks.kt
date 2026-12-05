package com.yutakobayashi.yosuga.export

import java.net.IDN
import java.net.URI

/**
 * 名刺に印字されたウェブの URL を、vCard の `URL`（RFC 6350 6.7.8、値は URI）に書ける形にする（ADR 0012）。
 *
 * 入口はヒューリスティックで、出口は RFC 3986 の URI に合わせる。
 * - `https://` などのスキームがあれば、そのまま URI として扱う
 * - スキームの無い書き方（RFC 3986 4.5 の Suffix Reference。`www.example.co.jp` や
 *   `linkedin.com/in/…`）は、ホスト名が DNS 名として正しく、トップレベルドメインが文字だけのときに限り、
 *   `https://` を補う。RFC 3986 は、この補い方に標準の規則が無いとしている
 * - 日本語のドメインは IDNA で ASCII（Punycode）にし、パスなどの ASCII 以外の文字は UTF-8 で
 *   パーセントエンコードする（RFC 3986 3.2.2・2.1、RFC 3987 3.1）
 *
 * 保存するのは印字どおりの値だけで、この変換は書き出すたびに行う。
 */
internal object WebLinks {
  private val WITH_SCHEME = Regex("""^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#\s]+)([^\s]*)$""")
  private val SUFFIX = Regex("""^([^/?#\s:@]+)(:\d{1,5})?([/?#][^\s]*)?$""")
  private val LABEL = Regex("""^[\p{L}\p{N}](?:[\p{L}\p{N}-]{0,61}[\p{L}\p{N}])?$""")
  private val TLD = Regex("""^\p{L}{2,63}$""")
  // `[` と `]` は IP リテラル専用で、パス・クエリ・フラグメントには書けない（RFC 3986 3.2.2・3.3・3.4）。
  private const val ALLOWED = "-._~!$&'()*+,;=:@/?#%"

  /**
   * ウェブサイトの欄の値を URI にする。URL と言えなければ `null`。
   * ドメイン名だけ（`example.com`）でも URL とみなす。
   */
  fun website(printed: String): String? = toUri(printed.trim(), requirePath = false)

  /**
   * SNS の欄の値が URL なら URI にする。`@` で始まるものや、パスの無いドメイン名（Bluesky のハンドルなど）は
   * ハンドルとみなし `null` を返す。
   */
  fun socialProfile(printed: String): String? {
    val value = printed.trim()
    if (value.startsWith("@")) return null
    return toUri(value, requirePath = true)
  }

  private fun toUri(value: String, requirePath: Boolean): String? {
    WITH_SCHEME.matchEntire(value)?.let { match ->
      val (scheme, authority, rest) = match.destructured
      return build(scheme.lowercase(), authority, rest)
    }
    val suffix = SUFFIX.matchEntire(value) ?: return null
    val (host, port, rest) = suffix.destructured
    if (requirePath && !rest.startsWith("/")) return null
    return build("https", host + port, rest)
  }

  private fun build(scheme: String, authority: String, rest: String): String? {
    if (scheme != "https" && scheme != "http") return null
    // ユーザー情報（`user@host`）を含むものはリンクとして扱わない。
    if ('@' in authority) return null
    val host = authority.substringBefore(':')
    val port = authority.substringAfter(':', "").let { if (it.isEmpty()) "" else ":$it" }
    if (port.isNotEmpty() && port.drop(1).let { it.isEmpty() || !it.all(Char::isDigit) || (it.toIntOrNull() ?: Int.MAX_VALUE) > 65535 }) {
      return null
    }
    val labels = host.trimEnd('.').split('.')
    if (labels.size < 2 || !labels.all(LABEL::matches) || !TLD.matches(labels.last())) return null
    val asciiHost = runCatching { IDN.toASCII(host.trimEnd('.'), IDN.USE_STD3_ASCII_RULES) }.getOrNull() ?: return null
    val candidate = "$scheme://${asciiHost.lowercase()}$port${encode(rest)}"
    return runCatching { URI(candidate) }.getOrNull()?.takeIf { it.isAbsolute && it.host != null }?.toASCIIString()
  }

  /** URI に使えない文字（ASCII 以外・空白・`"` など）を UTF-8 でパーセントエンコードする。 */
  private fun encode(value: String): String = buildString {
    value.codePoints().forEach { codePoint ->
      if (codePoint < 0x80 && (Character.isLetterOrDigit(codePoint) || codePoint.toChar() in ALLOWED)) {
        appendCodePoint(codePoint)
      } else {
        String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8).forEach { append("%%%02X".format(it.toInt() and 0xFF)) }
      }
    }
  }
}
