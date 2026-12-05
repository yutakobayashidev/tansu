package com.yutakobayashi.yosuga.data.contacts

import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.export.SocialProfileLinks
import com.yutakobayashi.yosuga.export.WebLinks
import java.security.MessageDigest

/** 連絡先のデータ行 1 つ。[kind] と値の組で、Contacts Provider の列には [ContactsAccess] の実装が写す。 */
data class ContactRow(val kind: Kind, val value: String, val detail: List<String> = emptyList()) {
  enum class Kind {
    /** 氏名。[value] は表示名（`FN`）、[detail] は `N` の姓・名・ミドルネーム・敬称・接尾辞。 */
    Name,

    /** 別の文字での氏名（`fn_alt`）。連絡先にはニックネームとして入れる（ADR 0018）。 */
    Nickname,

    /** 組織。[value] は組織名、[detail] は部署と役職。 */
    Organization,

    /** 勤務先の電話。 */
    PhoneWork,

    /** 携帯電話。 */
    PhoneMobile,

    /** 勤務先の FAX。 */
    FaxWork,
    Email,

    /** 住所。印字どおりの 1 行。 */
    Address,

    /** ウェブサイト。URI にできた値だけを入れる。 */
    Website,
    Note,
  }
}

/**
 * 名刺 1 件を連絡先に書く内容（ADR 0018）。写し方は vCard の書き出し（ADR 0004・0008・0010・0011・0012）に合わせる。
 *
 * @property uid 名刺の `UID`（UUID の文字列）。raw contact の `SYNC1` に入れ、DAVx⁵ が vCard の `UID` として上げる。
 */
data class ContactData(val uid: String, val rows: List<ContactRow>) {
  /**
   * 内容の要約。連絡先側で編集されたかを見分けるのに使う。
   *
   * 種類と値だけを比べ、並び順と空白の違いは無視する。同期アプリやサーバーがデータ行を入れ直しても、
   * 中身が同じなら同じ要約になるようにする。写真と、氏名の姓・名の内訳は含めない。
   */
  val fingerprint: String get() = fingerprintOf(rows)

  companion object {
    private fun String.normalized(): String = trim().replace(Regex("\\s+"), " ")

    /** [rows] の要約。[ContactData.fingerprint] と同じ比べ方で、一部の行だけを比べるのにも使う。 */
    fun fingerprintOf(rows: List<ContactRow>): String {
      val lines =
        rows.map { row ->
          // 氏名は表示名だけを比べる。連絡先は、姓と名を表示名から自動で分けたり、表示名を組み立て直したりするため、
          // 書いたとおりに読み戻せるとは限らない。
          val detail = if (row.kind == ContactRow.Kind.Name) emptyList() else row.detail
          (listOf(row.kind.name, row.value) + detail).joinToString("\u0001") { it.normalized() }
        }
      val text = lines.sorted().joinToString("\u0000")
      return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** [card] を連絡先の内容にする。 */
    fun of(card: Card): ContactData {
      val details = card.details
      val rows = buildList {
        add(ContactRow(ContactRow.Kind.Name, card.fn.value, nameParts(details.n?.value)))
        details.fnAlt?.let { add(ContactRow(ContactRow.Kind.Nickname, it.value)) }
        if (details.org != null || details.orgUnit != null || details.title != null) {
          add(
            ContactRow(
              ContactRow.Kind.Organization,
              details.org?.value.orEmpty(),
              listOf(details.orgUnit?.value.orEmpty(), details.title?.value.orEmpty()),
            )
          )
        }
        details.tel.forEach { add(ContactRow(ContactRow.Kind.PhoneWork, it.value)) }
        details.telCell.forEach { add(ContactRow(ContactRow.Kind.PhoneMobile, it.value)) }
        details.fax.forEach { add(ContactRow(ContactRow.Kind.FaxWork, it.value)) }
        details.email.forEach { add(ContactRow(ContactRow.Kind.Email, it.value)) }
        details.adr?.let { add(ContactRow(ContactRow.Kind.Address, it.value)) }
        // ウェブサイトと SNS は、URI にできたものだけを入れる。同期先が `SOCIALPROFILE` を運ばないため、
        // SNS もリンクとして残す。URI にできない印字は、vCard の書き出しと同じくメモに残す。
        val unlinked = mutableListOf<String>()
        val links = LinkedHashSet<String>()
        details.url.forEach { WebLinks.website(it.value)?.let(links::add) ?: unlinked.add(it.value) }
        details.social.forEach { profile ->
          val link = SocialProfileLinks.printedUrl(profile) ?: SocialProfileLinks.derivedUrl(profile)
          if (link != null) links.add(link) else unlinked.add(listOfNotNull(profile.service?.value, profile.value.value).joinToString(": "))
        }
        links.forEach { add(ContactRow(ContactRow.Kind.Website, it)) }
        val note = (listOfNotNull(details.note?.value) + unlinked).joinToString("\n")
        if (note.isNotEmpty()) add(ContactRow(ContactRow.Kind.Note, note))
      }
      return ContactData(card.uid.toString(), rows)
    }

    /** `N`（`姓;名;ミドルネーム;敬称;接尾辞`）を 5 要素にする。 */
    private fun nameParts(n: String?): List<String> {
      val parts = n?.split(';').orEmpty()
      return List(5) { parts.getOrNull(it).orEmpty() }
    }
  }
}
