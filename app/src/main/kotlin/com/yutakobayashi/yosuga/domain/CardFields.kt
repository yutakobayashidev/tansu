package com.yutakobayashi.yosuga.domain

/**
 * 利用者が手で直した項目と、直す前に保存してあった名刺（ADR 0024）。
 *
 * 解析し直した結果を確認するときに、手で直した値を残すか、新しい読み取りに替えるかを選ぶのに使う。
 */
data class CardEdits(val previous: Card, val fields: Set<CardField>)

/** [field] の値を、比べたり画面に出したりするための文字列の並びにする。値が無ければ空。 */
fun Card.values(field: CardField): List<String> =
  when (field) {
    CardField.Fn -> listOf(fn.value)
    CardField.FnAlt -> listOfNotNull(details.fnAlt?.value)
    CardField.N -> listOfNotNull(details.n?.value)
    CardField.Org -> listOfNotNull(details.org?.value)
    CardField.OrgAlt -> listOfNotNull(details.orgAlt?.value)
    CardField.OrgUnit -> listOfNotNull(details.orgUnit?.value)
    CardField.Title -> listOfNotNull(details.title?.value)
    CardField.Tel -> details.tel.map { it.value }
    CardField.TelCell -> details.telCell.map { it.value }
    CardField.Fax -> details.fax.map { it.value }
    CardField.Email -> details.email.map { it.value }
    CardField.Adr -> listOfNotNull(details.adr?.value)
    CardField.Url -> details.url.map { it.value }
    CardField.Social -> details.social.map { listOfNotNull(it.service?.value, it.value.value).joinToString(" ") }
    CardField.Note -> listOfNotNull(details.note?.value)
  }

/** [other] と値が違う項目。 */
fun Card.fieldsDifferingFrom(other: Card): Set<CardField> =
  CardField.entries.filterTo(LinkedHashSet()) { values(it) != other.values(it) }

/** [fields] の値だけを [source] のものに替えた名刺。`UID` は変えない。 */
fun Card.withFieldsFrom(source: Card, fields: Set<CardField>): Card {
  if (fields.isEmpty()) return this
  fun <T> pick(field: CardField, mine: T, theirs: T): T = if (field in fields) theirs else mine
  val from = source.details
  return Card.of(
    uid = uid,
    fn = pick(CardField.Fn, fn, source.fn),
    details =
      details.copy(
        fnAlt = pick(CardField.FnAlt, details.fnAlt, from.fnAlt),
        n = pick(CardField.N, details.n, from.n),
        org = pick(CardField.Org, details.org, from.org),
        orgAlt = pick(CardField.OrgAlt, details.orgAlt, from.orgAlt),
        orgUnit = pick(CardField.OrgUnit, details.orgUnit, from.orgUnit),
        title = pick(CardField.Title, details.title, from.title),
        tel = pick(CardField.Tel, details.tel, from.tel),
        telCell = pick(CardField.TelCell, details.telCell, from.telCell),
        fax = pick(CardField.Fax, details.fax, from.fax),
        email = pick(CardField.Email, details.email, from.email),
        adr = pick(CardField.Adr, details.adr, from.adr),
        url = pick(CardField.Url, details.url, from.url),
        social = pick(CardField.Social, details.social, from.social),
        note = pick(CardField.Note, details.note, from.note),
      ),
  )
}
