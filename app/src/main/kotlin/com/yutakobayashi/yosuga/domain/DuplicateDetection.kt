package com.yutakobayashi.yosuga.domain

import java.text.Normalizer
import java.util.Locale

/**
 * 名刺の重複を探すための比較用のキー（ADR 0019）。比べるときにだけ作り、保存する値は変えない。
 *
 * 正規化は Android の連絡先の結合（AOSP ContactsProvider の `NameNormalizer`・`NameLookupBuilder`）に倣う。
 * 文字と数字だけを残し、大文字と小文字をそろえ、ラテン文字の氏名はトークンを並べ替えてから連結する。
 */
object DuplicateKeys {
  /** 氏名のキー。全角と半角・空白・記号・大文字と小文字の違いをそろえる。「Taro YAMADA」と「YAMADA Taro」は同じになる。 */
  fun name(value: String): String? {
    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    val tokens = normalized.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return null
    // ラテン文字だけの氏名は、姓と名の順が名刺ごとに違うので、並べ替えてから連結する。
    val latin = tokens.all { token -> token.all { it.code < 0x0250 } }
    return (if (latin) tokens.sorted() else tokens).joinToString("")
  }

  /** 旧字体・異体字を新字体に寄せた氏名のキー。髙橋と高橋、邊と辺を同じにする。 */
  fun foldedName(value: String): String? = name(value)?.let(KanjiVariants::fold)

  /** 組織のキー。法人格（株式会社・(株)・Inc. など）を除く。 */
  fun organization(value: String): String? {
    var normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    LEGAL_FORMS.forEach { normalized = normalized.replace(it, " ") }
    return name(normalized)
  }

  /** メールアドレスのキー。前後の空白を除き、全体を小文字にする。 */
  fun email(value: String): String? = value.trim().lowercase(Locale.ROOT).takeIf { it.contains('@') }

  private val LEGAL_FORMS =
    listOf(
      Regex("株式会社|有限会社|合同会社|合資会社|合名会社|一般社団法人|一般財団法人|公益社団法人|公益財団法人|特定非営利活動法人"),
      Regex("\\((株|有|同|社|財)\\)"),
      Regex("\\b(inc|incorporated|corp|corporation|co|ltd|limited|llc|gmbh|k\\.?k|plc)\\b\\.?"),
    )
}

/** 名刺どうしが同じ人だと考えた理由（ADR 0019）。 */
enum class DuplicateReason {
  /** メールアドレスが一致する。 */
  Email,

  /** 携帯番号が一致する。 */
  MobilePhone,

  /** 氏名と組織の両方が一致する。 */
  NameAndOrganization,

  /** 氏名だけが一致する。転職した人の名刺はこの形でしか見つからない。 */
  Name,

  /** 旧字体・異体字を寄せると、氏名が一致する。 */
  NameVariant,
}

/** 同じ人だと考える強さ（ADR 0019）。 */
enum class DuplicateStrength {
  /** 同じ人の可能性が高い。 */
  Likely,

  /** 同じ人かもしれない。 */
  Possible,
}

/** 保存済みの名刺のうち、同じ人かもしれない 1 件と、そう考えた理由。 */
/** 氏名が一致することを示す理由。メールや携帯番号だけの一致は、共有の連絡先を持つ別の人でも起きる。 */
val Set<DuplicateReason>.includeName: Boolean
  get() = any { it == DuplicateReason.NameAndOrganization || it == DuplicateReason.Name || it == DuplicateReason.NameVariant }

data class DuplicateMatch(val card: Card, val strength: DuplicateStrength, val reasons: Set<DuplicateReason>)

/** 保存済みの名刺どうしの、同じ人かもしれない組。 */
data class DuplicatePair(val first: Card, val second: Card, val strength: DuplicateStrength, val reasons: Set<DuplicateReason>)

/**
 * 名刺の重複を探す（ADR 0019）。自動ではまとめず、利用者に示す候補だけを返す。
 *
 * 同じ人の可能性が高いのは、メールか携帯番号が一致するとき、または氏名と組織の両方が一致するとき。
 * 氏名だけの一致は「かもしれない」とする。会社の代表番号・FAX・URL・組織だけの一致は根拠にしない。
 * 同じ会社の別の人も同じ値を持つためである（AOSP の `SECONDARY_HIT_LIMIT` と同じ考え方）。
 *
 * @param phoneKey 電話番号の比較用のキー。Android では E.164 の形にそろえる。
 */
class DuplicateDetector(private val phoneKey: (String) -> String?) {
  /** [card] と同じ人かもしれない、[saved] の名刺。強い順。[card] 自身と、別人と答えた組は除く。 */
  fun find(card: Card, saved: List<Card>, keptSeparate: Set<Set<Uid>> = emptySet()): List<DuplicateMatch> {
    val shared = sharedKeys(saved + card)
    val keys = keysOf(card)
    return saved
      .filter { it.uid != card.uid && setOf(it.uid, card.uid) !in keptSeparate }
      .mapNotNull { other -> match(keys, keysOf(other), shared)?.let { (strength, reasons) -> DuplicateMatch(other, strength, reasons) } }
      .sortedBy { it.strength }
  }

  /** [saved] の中の、同じ人かもしれない組。強い順。別人と答えた組は除く。 */
  fun pairs(saved: List<Card>, keptSeparate: Set<Set<Uid>> = emptySet()): List<DuplicatePair> {
    val shared = sharedKeys(saved)
    val keys = saved.map(::keysOf)
    return buildList {
        for (i in saved.indices) for (j in i + 1 until saved.size) {
          if (setOf(saved[i].uid, saved[j].uid) in keptSeparate) continue
          match(keys[i], keys[j], shared)?.let { (strength, reasons) -> add(DuplicatePair(saved[i], saved[j], strength, reasons)) }
        }
      }
      .sortedBy { it.strength }
  }

  private class Keys(
    val names: Set<String>,
    val foldedNames: Set<String>,
    val organizations: Set<String>,
    val emails: Set<String>,
    val mobiles: Set<String>,
  )

  private fun keysOf(card: Card): Keys {
    val details = card.details
    val names = listOfNotNull(card.fn.value, details.fnAlt?.value)
    return Keys(
      names = names.mapNotNullTo(HashSet(), DuplicateKeys::name),
      foldedNames = names.mapNotNullTo(HashSet(), DuplicateKeys::foldedName),
      organizations = listOfNotNull(details.org?.value, details.orgAlt?.value).mapNotNullTo(HashSet(), DuplicateKeys::organization),
      emails = details.email.mapNotNullTo(HashSet()) { DuplicateKeys.email(it.value) },
      mobiles = details.telCell.mapNotNullTo(HashSet()) { phoneKey(it.value) },
    )
  }

  /**
   * 氏名の違う 3 人以上が同じメールか携帯番号を持っていれば、それは共有の連絡先（info@ など）とみなし、根拠にしない。
   */
  private fun sharedKeys(cards: List<Card>): Set<String> {
    val namesByKey = HashMap<String, MutableSet<String>>()
    for (card in cards) {
      val keys = keysOf(card)
      val name = keys.names.minOrNull() ?: continue
      (keys.emails + keys.mobiles).forEach { namesByKey.getOrPut(it) { HashSet() } += name }
    }
    return namesByKey.filterValues { it.size >= SHARED_THRESHOLD }.keys
  }

  private fun match(a: Keys, b: Keys, shared: Set<String>): Pair<DuplicateStrength, Set<DuplicateReason>>? {
    val reasons = LinkedHashSet<DuplicateReason>()
    if ((a.emails intersect b.emails).any { it !in shared }) reasons += DuplicateReason.Email
    if ((a.mobiles intersect b.mobiles).any { it !in shared }) reasons += DuplicateReason.MobilePhone
    val sameName = (a.names intersect b.names).isNotEmpty()
    val sameFoldedName = (a.foldedNames intersect b.foldedNames).isNotEmpty()
    val sameOrganization = (a.organizations intersect b.organizations).isNotEmpty()
    when {
      sameName && sameOrganization -> reasons += DuplicateReason.NameAndOrganization
      sameName -> reasons += DuplicateReason.Name
      sameFoldedName -> reasons += DuplicateReason.NameVariant
    }
    if (reasons.isEmpty()) return null
    val likely = reasons.any { it == DuplicateReason.Email || it == DuplicateReason.MobilePhone || it == DuplicateReason.NameAndOrganization }
    return (if (likely) DuplicateStrength.Likely else DuplicateStrength.Possible) to reasons
  }

  private companion object {
    const val SHARED_THRESHOLD = 3
  }
}

/** まとめるとき、所属（会社・部署・役職・代表番号・FAX・住所）をどちらの名刺から取るか。 */
enum class AffiliationSource {
  /** 保存済みの名刺の所属を残す。 */
  Existing,

  /** 新しい名刺の所属にする。転職や異動に合わせる。 */
  Incoming,
}

/**
 * 同じ人の 2 枚の名刺を 1 件にまとめる（ADR 0019）。
 *
 * - `UID` と氏名（`FN`・`fn_alt`・`N`）は保存済みの名刺のものを残す。保存済みに無い項目だけ、新しい名刺から補う
 * - 所属は [affiliation] で選んだ側をまとめて使う。旧社の住所と新社の役職が混ざらないよう、項目ごとには選ばない
 * - 携帯・メール・URL・SNS は両方を合わせ、同じ値は 1 つにする
 * - メモは、違えば両方を改行でつなぐ
 */
object CardMerge {
  fun merge(existing: Card, incoming: Card, affiliation: AffiliationSource, phoneKey: (String) -> String?): Card {
    val old = existing.details
    val new = incoming.details
    val source = if (affiliation == AffiliationSource.Incoming) new else old
    val details =
      CardDetails(
        fnAlt = old.fnAlt ?: new.fnAlt,
        n = old.n ?: new.n,
        org = source.org,
        orgAlt = source.orgAlt,
        orgUnit = source.orgUnit,
        title = source.title,
        tel = source.tel,
        fax = source.fax,
        adr = source.adr,
        telCell = union(old.telCell, new.telCell) { phoneKey(it.value) ?: it.value },
        email = union(old.email, new.email) { DuplicateKeys.email(it.value) ?: it.value },
        url = union(old.url, new.url) { it.value },
        social = (old.social + new.social).distinctBy { it.service?.value to it.value.value },
        note =
          when {
            old.note == null -> new.note
            new.note == null || new.note == old.note -> old.note
            else -> PropertyValue.of("${old.note.value}\n${new.note.value}")
          },
      )
    return Card.of(existing.uid, existing.fn, details)
  }

  private fun union(first: List<PropertyValue>, second: List<PropertyValue>, key: (PropertyValue) -> String): List<PropertyValue> =
    (first + second).distinctBy(key)
}
