package com.yutakobayashi.yosuga.export

import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.SocialProfile
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * 名刺を vCard 4.0（RFC 6350）として書き出す。
 *
 * - 行末は CRLF、文字コードは UTF-8
 * - 75 オクテットを超える行は折り返す。UTF-8 の 1 文字の途中では切らない
 * - 値の無い項目はプロパティごと出さない
 * - 値は保持している文字列をそのまま使い、RFC 6350 のエスケープだけを施す
 * - 別の文字で併記された氏名があれば、主表記を先にして 2 つの `FN` を同じ `ALTID` で出す（ADR 0008）
 */
internal object VCardWriter {
  private const val CRLF = "\r\n"
  private const val MAX_LINE_OCTETS = 75

  fun write(cards: List<ExportCard>): ByteArray =
    ByteArrayOutputStream().use { output ->
      cards.forEach { card -> lines(card).forEach { output.write(fold(it)) } }
      output.toByteArray()
    }

  private fun lines(export: ExportCard): List<String> = buildList {
    val card = export.card
    val details = card.details
    add("BEGIN:VCARD")
    add("VERSION:4.0")
    add("UID:${export.uidValue()}")
    val fnAlt = details.fnAlt
    if (fnAlt == null) {
      add("FN:${text(card.fn)}")
    } else {
      // 言語の判定は推測になるため `LANGUAGE` は付けない。
      add("FN;ALTID=1:${text(card.fn)}")
      add("FN;ALTID=1:${text(fnAlt)}")
    }
    details.n?.let { add("N:${structured(it, N_COMPONENTS)}") }
    // 部署は `ORG` の 2 つ目の要素（組織の単位）にする（RFC 6350 6.6.4、ADR 0010）。
    if (details.org != null || details.orgUnit != null) {
      val org = "ORG" + (if (details.orgAlt != null) ";ALTID=1" else "") + ":" +
        listOfNotNull(details.org?.let(::text).orEmpty(), details.orgUnit?.let(::text)).joinToString(";")
      add(org)
      // 別表記の組織名は、氏名（ADR 0008）と同じく同じ `ALTID` の 2 つ目の `ORG` にする。部署の別表記は持たない。
      details.orgAlt?.let { add("ORG;ALTID=1:${text(it)}") }
    } else {
      details.orgAlt?.let { add("ORG:${text(it)}") }
    }
    details.title?.let { add("TITLE:${text(it)}") }
    // 名刺の番号は仕事用なので `work` を付ける。携帯と FAX は印字された表示から分けた（RFC 6350 6.4.1、ADR 0010）。
    details.tel.forEach { add("TEL;TYPE=work,voice:${text(it)}") }
    details.telCell.forEach { add("TEL;TYPE=cell:${text(it)}") }
    details.fax.forEach { add("TEL;TYPE=work,fax:${text(it)}") }
    details.email.forEach { add("EMAIL:${text(it)}") }
    // 住所は区切りの無い 1 つの文字列で持つため、番地（3 番目の要素）にまとめて入れる。
    details.adr?.let { add("ADR:;;${text(it)};;;;") }
    // `URL` の値は URI でなければならない（RFC 6350 6.7.8）。URI にできない印字は `NOTE` に残す（ADR 0012）。
    val unlinkedUrls = mutableListOf<PropertyValue>()
    details.url.forEach { printed -> WebLinks.website(printed.value)?.let { add("URL:$it") } ?: unlinkedUrls.add(printed) }
    details.note?.let { add("NOTE:${text(it)}") }
    unlinkedUrls.forEach { add("NOTE:${text(it)}") }
    details.social.forEach { addSocialProfile(it) }
    export.photo?.let { add("PHOTO:data:image/jpeg;base64,${Base64.getEncoder().encodeToString(it)}") }
    add("END:VCARD")
  }

  /**
   * SNS のアカウントを `SOCIALPROFILE`（RFC 9554 3.5）で出す。Google の連絡先などは `URL` しかリンクとして
   * 取り込まないため、URL が分かるときは `URL` の行も足す（ADR 0011）。
   *
   * - 印字された値が URL: `SOCIALPROFILE` と `URL` にそのまま出す
   * - サービス名があるハンドル: `SOCIALPROFILE;VALUE=text` で印字どおりに出し、規則で組み立てた URL を `URL` に足す
   * - サービス名の無いハンドル: `SOCIALPROFILE` の TEXT 値にはサービス名が必須なので、`@user@host` の形なら
   *   組み立てた URL で出し、それ以外は `NOTE` に印字どおり残す
   */
  private fun MutableList<String>.addSocialProfile(profile: SocialProfile) {
    val service = profile.service?.let { ";SERVICE-TYPE=${param(it.value)}" }.orEmpty()
    val printed = SocialProfileLinks.printedUrl(profile)
    val derived = SocialProfileLinks.derivedUrl(profile)
    when {
      printed != null -> {
        add("SOCIALPROFILE$service:$printed")
        add("URL:$printed")
      }
      profile.service != null -> {
        add("SOCIALPROFILE$service;VALUE=text:${text(profile.value)}")
        derived?.let { add("URL:${uri(it)}") }
      }
      derived != null -> {
        add("SOCIALPROFILE:${uri(derived)}")
        add("URL:${uri(derived)}")
      }
      else -> add("NOTE:${text(profile.value)}")
    }
  }

  /**
   * パラメータ値。`;`・`:`・`,` を含むなら引用符で囲む（RFC 6350 5）。
   * 値に書けない `^`・`"`・改行は、`^^`・`^'`・`^n` に符号化する（RFC 6868 3）。
   */
  private fun param(value: String): String {
    val encoded = value.replace("^", "^^").replace("\"", "^'").replace(LINE_BREAK, "^n")
    return if (encoded.any { it == ';' || it == ':' || it == ',' }) "\"$encoded\"" else encoded
  }

  /** テキスト値。`\`・`,`・`;`・改行をエスケープする（RFC 6350 3.4）。 */
  private fun text(value: PropertyValue): String = escapeComponent(value.value).replace(";", "\\;")

  /**
   * 構造化された値（`N`）。解析は `山田;太郎;;;` のように `;` で要素を区切った形で返すため、
   * `;` は区切りとして残し、足りない要素は空で補う。要素数を超える分の `;` は最後の要素の文字として扱う。
   */
  private fun structured(value: PropertyValue, components: Int): String {
    val parts = value.value.split(';').map(::escapeComponent)
    val padded = parts + List(maxOf(0, components - parts.size)) { "" }
    val last = padded.drop(components - 1).joinToString("\\;")
    return (padded.take(components - 1) + last).joinToString(";")
  }

  /** URI 値。エスケープは要らないが、改行が残ると行の区切りと混ざるため `\n` にする。 */
  private fun uri(value: String): String = value.replace(LINE_BREAK, "\\\\n")

  private fun escapeComponent(value: String): String =
    value.replace("\\", "\\\\").replace(",", "\\,").replace(LINE_BREAK, "\\\\n")

  /** 1 行を 75 オクテットごとに折り返し、CRLF を付けたバイト列にする。続きの行は空白 1 つで始める。 */
  private fun fold(line: String): ByteArray {
    val bytes = line.toByteArray(Charsets.UTF_8)
    val output = ByteArrayOutputStream(bytes.size + bytes.size / MAX_LINE_OCTETS * 3 + 2)
    var start = 0
    var limit = MAX_LINE_OCTETS
    while (bytes.size - start > limit) {
      var end = start + limit
      // UTF-8 の継続バイト（10xxxxxx）の手前では切らない。
      while (bytes[end].toInt() and 0xC0 == 0x80) end--
      output.write(bytes, start, end - start)
      output.write(FOLD)
      start = end
      limit = MAX_LINE_OCTETS - 1
    }
    output.write(bytes, start, bytes.size - start)
    output.write(CRLF.toByteArray(Charsets.US_ASCII))
    return output.toByteArray()
  }

  private const val N_COMPONENTS = 5
  private val LINE_BREAK = Regex("\r\n|\r|\n")
  private val FOLD = "$CRLF ".toByteArray(Charsets.US_ASCII)
}
