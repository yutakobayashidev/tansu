package com.yutakobayashi.yosuga.data.qr

import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.QrValue
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * QR コードの連絡先から取り出した項目（ADR 0013）。
 *
 * 値は QR に入っていたとおりに持ち、整形しない。構造化された値（`N`・`ORG`・`ADR`）だけは要素に分けて詰め直す。
 *
 * @property fn `FN` の値。MECARD のように `FN` が無ければ `null`。
 * @property nameFromN `N` の要素を QR に入っていた順に空白でつないだ氏名。`FN` が無いときの代わりに使う。
 * @property n `N` の要素を `;` でつないだ値。候補の `N` と同じ形。
 * @property orgUnit `ORG` の 2 つ目以降の要素（部署）を空白でつないだ値（ADR 0010）。
 */
data class QrContact(
  val fn: PropertyValue? = null,
  val nameFromN: PropertyValue? = null,
  val n: PropertyValue? = null,
  val org: PropertyValue? = null,
  val orgUnit: PropertyValue? = null,
  val title: PropertyValue? = null,
  val tel: List<PropertyValue> = emptyList(),
  val telCell: List<PropertyValue> = emptyList(),
  val fax: List<PropertyValue> = emptyList(),
  val email: List<PropertyValue> = emptyList(),
  val adr: PropertyValue? = null,
  val url: List<PropertyValue> = emptyList(),
) {
  /** 候補の氏名と照合するときの表記。`FN` と、`N` の要素を両方の順でつないだもの。 */
  val nameKeys: Set<String>
    get() = buildSet {
      fn?.let { add(nameKey(it.value)) }
      val parts = n?.value?.split(';').orEmpty().take(2).filter { it.isNotBlank() }
      if (parts.isNotEmpty()) {
        add(nameKey(parts.joinToString("")))
        add(nameKey(parts.reversed().joinToString("")))
      }
    }

  /** 使える項目が 1 つも無い。 */
  val isEmpty: Boolean get() = nameFromN == null && values().isEmpty()

  companion object {
    /** 空白の有無と大文字・小文字の違いを無視して氏名を比べるための表記。 */
    fun nameKey(name: String): String = name.filterNot(Char::isWhitespace).lowercase()
  }
}

/** QR にある値をすべて返す。`FN` が無ければ [QrContact.nameFromN] を氏名として含めない。 */
internal fun QrContact.values(): Set<QrValue> = buildSet {
  fun single(field: CardField, value: PropertyValue?) = value?.let { add(QrValue(field, it)) }
  fun many(field: CardField, values: List<PropertyValue>) = values.forEach { add(QrValue(field, it)) }
  single(CardField.Fn, fn)
  single(CardField.N, n)
  single(CardField.Org, org)
  single(CardField.OrgUnit, orgUnit)
  single(CardField.Title, title)
  many(CardField.Tel, tel)
  many(CardField.TelCell, telCell)
  many(CardField.Fax, fax)
  many(CardField.Email, email)
  single(CardField.Adr, adr)
  many(CardField.Url, url)
}

/**
 * QR コードの連絡先（vCard・MECARD）を解析する。
 *
 * vCard は RFC 6350（4.0）に加え、QR でよく使われる 2.1・3.0 の書き方（`TEL;CELL:`、`ENCODING=QUOTED-PRINTABLE`）も読む。
 * MECARD は NTT ドコモの形式（`MECARD:N:姓,名;TEL:...;;`）。
 */
object ContactQrParser {
  fun isContact(raw: String): Boolean {
    val head = raw.trimStart()
    return head.startsWith(VCARD_BEGIN, ignoreCase = true) || head.startsWith(MECARD_PREFIX, ignoreCase = true)
  }

  /** 連絡先として読めなければ `null` を返す。 */
  fun parse(raw: String): QrContact? {
    val head = raw.trimStart()
    return when {
      head.startsWith(VCARD_BEGIN, ignoreCase = true) -> parseVCard(head)
      head.startsWith(MECARD_PREFIX, ignoreCase = true) -> parseMeCard(head.substring(MECARD_PREFIX.length))
      else -> null
    }
  }

  // --- vCard ---

  private data class Property(val name: String, val params: Map<String, List<String>>, val bare: List<String>, val value: String) {
    fun param(key: String): List<String> = params[key].orEmpty()

    /** `TYPE` の値と、2.1 の名前の無い引数（`TEL;CELL:`）を小文字で返す。 */
    val types: Set<String> get() = (param("TYPE") + bare).mapTo(HashSet()) { it.lowercase() }

    val isQuotedPrintable: Boolean
      get() = (param("ENCODING") + bare).any { it.equals("QUOTED-PRINTABLE", ignoreCase = true) }
  }

  private fun parseVCard(raw: String): QrContact? {
    val properties = unfold(raw).mapNotNull(::property)
    if (properties.none { it.name == "BEGIN" }) return null
    fun all(name: String) = properties.filter { it.name == name }
    fun first(name: String) = all(name).firstOrNull()

    val nParts = first("N")?.let { splitStructured(decoded(it)) }
    val orgParts = first("ORG")?.let { splitStructured(decoded(it)) }
    val tels = all("TEL").mapNotNull { tel -> PropertyValue.of(stripTelScheme(unescape(decoded(tel))))?.let { tel.types to it } }
    return QrContact(
      fn = first("FN")?.let { PropertyValue.of(unescape(decoded(it))) },
      nameFromN = nParts?.let { nameFromN(it.take(2)) },
      n = nParts?.let(::structured),
      org = orgParts?.firstOrNull()?.let(PropertyValue::of),
      orgUnit = orgParts?.drop(1)?.let(::joinNonBlank),
      title = first("TITLE")?.let { PropertyValue.of(unescape(decoded(it))) },
      tel = tels.filter { (types, _) -> phoneKind(types) == PhoneKind.Tel }.map { it.second },
      telCell = tels.filter { (types, _) -> phoneKind(types) == PhoneKind.Cell }.map { it.second },
      fax = tels.filter { (types, _) -> phoneKind(types) == PhoneKind.Fax }.map { it.second },
      email = all("EMAIL").mapNotNull { PropertyValue.of(unescape(decoded(it))) },
      adr = first("ADR")?.let { joinNonBlank(splitStructured(decoded(it))) },
      url = all("URL").mapNotNull { PropertyValue.of(unescape(decoded(it))) },
    )
  }

  /** 折り返した行（RFC 6350 3.2）と、quoted-printable の行末の `=` による継続をつなぐ。 */
  private fun unfold(raw: String): List<String> {
    val lines = mutableListOf<StringBuilder>()
    for (line in raw.split(LINE_BREAK)) {
      val last = lines.lastOrNull()
      when {
        last != null && (line.startsWith(' ') || line.startsWith('\t')) -> last.append(line, 1, line.length)
        last != null && isSoftLineBreak(last) -> {
          last.setLength(last.length - 1)
          last.append(line)
        }
        else -> lines += StringBuilder(line)
      }
    }
    return lines.map { it.toString() }.filter { it.isNotBlank() }
  }

  private fun isSoftLineBreak(line: CharSequence): Boolean =
    line.endsWith("=") && line.substring(0, line.indexOf(':').coerceAtLeast(0)).contains("QUOTED-PRINTABLE", ignoreCase = true)

  private fun property(line: String): Property? {
    val colon = indexOutsideQuotes(line, ':') ?: return null
    val head = splitOutsideQuotes(line.substring(0, colon), ';')
    val name = head.first().substringAfter('.').trim().uppercase()
    if (name.isEmpty()) return null
    val params = mutableMapOf<String, MutableList<String>>()
    val bare = mutableListOf<String>()
    for (param in head.drop(1)) {
      val eq = param.indexOf('=')
      // 値全体を囲む引用符（`TYPE="work,fax"`）を外してから、`,` で複数の値に分ける。
      val values = (if (eq < 0) param else param.substring(eq + 1)).trim().removeSurrounding("\"").split(',').map(String::trim)
      if (eq < 0) bare += values else params.getOrPut(param.substring(0, eq).trim().uppercase()) { mutableListOf() } += values
    }
    return Property(name, params, bare, line.substring(colon + 1))
  }

  /** quoted-printable なら復号した値を返す。エスケープは残したまま。 */
  private fun decoded(property: Property): String {
    if (!property.isQuotedPrintable) return property.value
    val charset = property.param("CHARSET").firstOrNull()?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
    return decodeQuotedPrintable(property.value, charset)
  }

  private fun decodeQuotedPrintable(value: String, charset: Charset): String {
    val bytes = ByteArrayOutputStream()
    var i = 0
    while (i < value.length) {
      val c = value[i]
      val hex = if (c == '=' && i + 2 < value.length) value.substring(i + 1, i + 3).toIntOrNull(16) else null
      if (hex != null) {
        bytes.write(hex)
        i += 3
      } else {
        bytes.write(c.toString().toByteArray(charset))
        i++
      }
    }
    return bytes.toString(charset.name())
  }

  private enum class PhoneKind { Tel, Cell, Fax }

  /** 電話の種類を ADR 0010 の 3 つに振り分ける。FAX と携帯の表示が無ければ電話。 */
  private fun phoneKind(types: Set<String>): PhoneKind =
    when {
      "fax" in types -> PhoneKind.Fax
      "cell" in types || "mobile" in types -> PhoneKind.Cell
      else -> PhoneKind.Tel
    }

  /** vCard 4.0 の `TEL;VALUE=uri:tel:+81-...` の `tel:` を外す。 */
  private fun stripTelScheme(value: String): String =
    if (value.startsWith("tel:", ignoreCase = true)) value.substring(4) else value

  /** 構造化された値を `;` で要素に分け、各要素のエスケープを戻す。 */
  private fun splitStructured(value: String): List<String> = splitUnescaped(value, ';').map(::unescape)

  private fun structured(parts: List<String>): PropertyValue? =
    PropertyValue.of(parts.dropLastWhile { it.isBlank() }.joinToString(";").takeIf { parts.any(String::isNotBlank) })

  private fun nameFromN(parts: List<String>): PropertyValue? = joinNonBlank(parts)

  private fun joinNonBlank(parts: List<String>): PropertyValue? = PropertyValue.of(parts.filter { it.isNotBlank() }.joinToString(" "))

  /** vCard のテキストのエスケープ（`\n`・`\,`・`\;`・`\\`）を戻す。 */
  private fun unescape(value: String): String = buildString {
    var i = 0
    while (i < value.length) {
      val c = value[i]
      if (c == '\\' && i + 1 < value.length) {
        val next = value[i + 1]
        append(if (next == 'n' || next == 'N') '\n' else next)
        i += 2
      } else {
        append(c)
        i++
      }
    }
  }

  // --- MECARD ---

  private fun parseMeCard(body: String): QrContact {
    val fields = splitUnescaped(body, ';').mapNotNull { entry ->
      val colon = entry.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
      entry.substring(0, colon).trim().uppercase() to entry.substring(colon + 1)
    }
    fun all(key: String) = fields.filter { it.first == key }.mapNotNull { PropertyValue.of(unescape(it.second)) }
    fun first(key: String) = all(key).firstOrNull()
    val nParts = fields.firstOrNull { it.first == "N" }?.second?.let { splitUnescaped(it, ',').map(::unescape) }
    return QrContact(
      nameFromN = nParts?.let(::nameFromN),
      n = nParts?.let(::structured),
      org = first("ORG"),
      title = first("TITLE"),
      tel = all("TEL"),
      email = all("EMAIL"),
      adr = first("ADR"),
      url = all("URL"),
    )
  }

  // --- 共通 ---

  /** `\` でエスケープされていない [separator] で分ける。エスケープは残す。 */
  private fun splitUnescaped(value: String, separator: Char): List<String> {
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    var i = 0
    while (i < value.length) {
      val c = value[i]
      when {
        c == '\\' && i + 1 < value.length -> {
          current.append(c).append(value[i + 1])
          i += 2
          continue
        }
        c == separator -> {
          parts += current.toString()
          current.setLength(0)
        }
        else -> current.append(c)
      }
      i++
    }
    parts += current.toString()
    return parts
  }

  private fun indexOutsideQuotes(value: String, target: Char): Int? {
    var quoted = false
    value.forEachIndexed { i, c ->
      if (c == '"') quoted = !quoted else if (c == target && !quoted) return i
    }
    return null
  }

  private fun splitOutsideQuotes(value: String, separator: Char): List<String> {
    val parts = mutableListOf<String>()
    var quoted = false
    var start = 0
    value.forEachIndexed { i, c ->
      if (c == '"') quoted = !quoted
      else if (c == separator && !quoted) {
        parts += value.substring(start, i)
        start = i + 1
      }
    }
    parts += value.substring(start)
    return parts
  }

  private const val VCARD_BEGIN = "BEGIN:VCARD"
  private const val MECARD_PREFIX = "MECARD:"
  private val LINE_BREAK = Regex("\r\n|\r|\n")
}
