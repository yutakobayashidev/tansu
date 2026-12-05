package com.yutakobayashi.yosuga.export

import com.yutakobayashi.yosuga.domain.PropertyValue

/**
 * 名刺を CSV（RFC 4180）として書き出す。1 行 1 名刺で、先頭に固定のヘッダ行を置く。
 *
 * - 文字コードは UTF-8（BOM なし）、行末は CRLF
 * - `,`・`"`・CR・LF を含む値は `"` で囲み、`"` は `""` にする
 * - 複数の値を持てる列（`tel`・`tel_cell`・`fax`・`email`・`url`・`social`）は、値を `;` で区切って 1 セルにまとめる。
 *   値の中の `\` は `\\`、`;` は `\;` と書き、区切りと見分けられるようにする（ADR 0004）
 * - 値の無い項目は空のセルにする
 * - 値は印字どおりに出す。先頭が `=`・`+`・`-`・`@` の値にも、表計算ソフト向けの `'` は足さない（ADR 0004）
 */
internal object CsvWriter {
  /** 列名と並び順は公開契約として固定する（ADR 0004・ADR 0008・ADR 0010・ADR 0011・ADR 0012）。 */
  val HEADER =
    listOf(
      "uid", "fn", "fn_alt", "n", "org", "org_alt", "org_unit", "title", "tel", "tel_cell", "fax", "email", "adr", "url", "social",
      "note", "photo_sha256",
    )

  private const val CRLF = "\r\n"
  private const val MULTI_VALUE_SEPARATOR = ";"

  fun write(cards: List<ExportCard>): ByteArray =
    buildString {
        appendRecord(HEADER)
        cards.forEach { appendRecord(fields(it)) }
      }
      .toByteArray(Charsets.UTF_8)

  private fun fields(export: ExportCard): List<String> {
    val card = export.card
    val details = card.details
    return listOf(
      export.uidValue(),
      card.fn.value,
      details.fnAlt.orEmpty(),
      details.n.orEmpty(),
      details.org.orEmpty(),
      details.orgAlt.orEmpty(),
      details.orgUnit.orEmpty(),
      details.title.orEmpty(),
      multi(details.tel),
      multi(details.telCell),
      multi(details.fax),
      multi(details.email),
      details.adr.orEmpty(),
      multi(details.url),
      // サービス名があれば `サービス名=値` にする。サービス名の `=` は `\=` と書くので、エスケープされていない
      // 最初の `=` で分けられる。サービス名の無い値は、値の中の `=` をすべて `\=` と書き、サービス名付きと区別する。
      details.social.joinToString(MULTI_VALUE_SEPARATOR) { profile ->
        val value = escape(profile.value.value)
        profile.service?.let { "${escape(it.value).replace("=", "\\=")}=$value" } ?: value.replace("=", "\\=")
      },
      details.note.orEmpty(),
      export.sourceImage.value,
    )
  }

  private fun StringBuilder.appendRecord(fields: List<String>) {
    fields.joinTo(this, ",", transform = ::quote)
    append(CRLF)
  }

  private fun quote(field: String): String =
    if (field.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
      "\"" + field.replace("\"", "\"\"") + "\""
    } else {
      field
    }

  /** 複数の値を 1 セルにまとめる。 */
  private fun multi(values: List<PropertyValue>): String = values.joinToString(MULTI_VALUE_SEPARATOR) { escape(it.value) }

  /** 複数の値を持てるセルの中の 1 つの値。`\` と区切りの `;` をエスケープする。 */
  private fun escape(value: String): String = value.replace("\\", "\\\\").replace(";", "\\;")

  private fun PropertyValue?.orEmpty(): String = this?.value.orEmpty()
}
