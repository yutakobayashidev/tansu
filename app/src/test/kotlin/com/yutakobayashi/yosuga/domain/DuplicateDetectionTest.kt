package com.yutakobayashi.yosuga.domain

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateDetectionTest {
  /** テスト用の電話番号のキー。数字だけにし、先頭の 0 を +81 にする。 */
  private val phoneKey: (String) -> String? = { raw ->
    val digits = raw.filter(Char::isDigit)
    when {
      digits.isEmpty() -> null
      raw.trim().startsWith("+") -> "+$digits"
      digits.startsWith("0") -> "+81${digits.drop(1)}"
      else -> digits
    }
  }
  private val detector = DuplicateDetector(phoneKey)
  private var next = 0

  private fun card(fn: String, details: CardDetails = CardDetails.EMPTY) =
    Card.of(Uid(UUID.fromString("00000000-0000-4000-8000-%012d".format(++next))), PropertyValue.of(fn)!!, details)

  @Test
  fun `氏名のキーは全角と半角・空白・大文字と小文字・ラテン文字の姓名の順をそろえる`() {
    assertEquals(DuplicateKeys.name("山田 太郎"), DuplicateKeys.name("山田　太郎"))
    assertEquals(DuplicateKeys.name("山田太郎"), DuplicateKeys.name("山田 太郎"))
    assertEquals(DuplicateKeys.name("Taro YAMADA"), DuplicateKeys.name("YAMADA Taro"))
    assertEquals(DuplicateKeys.name("Ｔａｒｏ　Ｙａｍａｄａ"), DuplicateKeys.name("taro yamada"))
    assertNull(DuplicateKeys.name("  ・ "))
  }

  @Test
  fun `旧字体を寄せたキーは髙橋と高橋、渡邊と渡辺、﨑と崎を同じにする`() {
    assertEquals(DuplicateKeys.foldedName("髙橋 一郎"), DuplicateKeys.foldedName("高橋 一郎"))
    assertEquals(DuplicateKeys.foldedName("渡邊 花子"), DuplicateKeys.foldedName("渡辺 花子"))
    assertEquals(DuplicateKeys.foldedName("山﨑 次郎"), DuplicateKeys.foldedName("山崎 次郎"))
    assertTrue(DuplicateKeys.name("髙橋 一郎") != DuplicateKeys.name("高橋 一郎"))
  }

  @Test
  fun `組織のキーは法人格を除く`() {
    assertEquals(DuplicateKeys.organization("株式会社サンプル商事"), DuplicateKeys.organization("サンプル商事株式会社"))
    assertEquals(DuplicateKeys.organization("(株)サンプル商事"), DuplicateKeys.organization("サンプル商事"))
    assertEquals(DuplicateKeys.organization("Example Widgets Inc."), DuplicateKeys.organization("example widgets"))
  }

  @Test
  fun `メールか携帯番号が一致すれば、氏名が違っても同じ人の可能性が高い`() {
    val saved = card("山田 太郎", CardDetails.fromRaw(email = listOf("taro@example.com")))
    val incoming = card("YAMADA Taro", CardDetails.fromRaw(email = listOf("TARO@example.com")))
    val byPhone = card("山田 太郎", CardDetails.fromRaw(telCell = listOf("+81 90-1234-5678")))
    val savedPhone = card("山田太郎", CardDetails.fromRaw(telCell = listOf("090-1234-5678")))

    assertEquals(
      listOf(DuplicateMatch(saved, DuplicateStrength.Likely, setOf(DuplicateReason.Email))),
      detector.find(incoming, listOf(saved)),
    )
    assertEquals(
      setOf(DuplicateReason.MobilePhone, DuplicateReason.Name),
      detector.find(byPhone, listOf(savedPhone)).single().reasons,
    )
  }

  @Test
  fun `氏名と組織が一致すれば可能性が高く、氏名だけなら「かもしれない」にする`() {
    val saved = card("山田 太郎", CardDetails.fromRaw(org = "株式会社サンプル商事"))

    val sameCompany = detector.find(card("山田太郎", CardDetails.fromRaw(org = "サンプル商事")), listOf(saved)).single()
    val moved = detector.find(card("山田 太郎", CardDetails.fromRaw(org = "別の会社")), listOf(saved)).single()
    val variant = detector.find(card("山田 太郞"), listOf(saved)).single()

    assertEquals(DuplicateStrength.Likely, sameCompany.strength)
    assertEquals(setOf(DuplicateReason.NameAndOrganization), sameCompany.reasons)
    assertEquals(DuplicateStrength.Possible, moved.strength)
    assertEquals(setOf(DuplicateReason.Name), moved.reasons)
    assertEquals(setOf(DuplicateReason.NameVariant), variant.reasons)
  }

  @Test
  fun `代表番号・URL・組織だけの一致では出さない`() {
    val saved =
      card("山田 太郎", CardDetails.fromRaw(org = "サンプル商事", tel = listOf("03-0000-0000"), url = listOf("https://example.com")))
    val colleague =
      card("佐藤 花子", CardDetails.fromRaw(org = "サンプル商事", tel = listOf("03-0000-0000"), url = listOf("https://example.com")))

    assertTrue(detector.find(colleague, listOf(saved)).isEmpty())
  }

  @Test
  fun `氏名の違う 3 人以上が持つメールは、共有の連絡先とみなして根拠にしない`() {
    val shared = CardDetails.fromRaw(email = listOf("info@example.com"))
    val saved = listOf(card("山田 太郎", shared), card("佐藤 花子", shared))

    assertTrue(detector.find(card("鈴木 次郎", shared), saved).isEmpty())
  }

  @Test
  fun `別人と答えた組は出さない`() {
    val saved = card("山田 太郎")
    val incoming = card("山田 太郎")

    assertTrue(detector.find(incoming, listOf(saved), keptSeparate = setOf(setOf(saved.uid, incoming.uid))).isEmpty())
  }

  @Test
  fun `保存済みの名刺どうしの組を、強い順に返す`() {
    val a = card("山田 太郎", CardDetails.fromRaw(org = "A 社"))
    val b = card("山田 太郎", CardDetails.fromRaw(org = "B 社"))
    val c = card("佐藤 花子", CardDetails.fromRaw(email = listOf("hanako@example.com")))
    val d = card("Hanako Sato", CardDetails.fromRaw(email = listOf("hanako@example.com")))

    val pairs = detector.pairs(listOf(a, b, c, d))

    assertEquals(listOf(DuplicateStrength.Likely, DuplicateStrength.Possible), pairs.map { it.strength })
    assertEquals(setOf(c.uid, d.uid), setOf(pairs[0].first.uid, pairs[0].second.uid))
  }

  @Test
  fun `まとめると、UID と氏名は保存済みを残し、所属は選んだ側、連絡先は両方を合わせる`() {
    val existing =
      card(
        "山田 太郎",
        CardDetails.fromRaw(
          org = "旧社",
          title = "主任",
          tel = listOf("03-0000-0000"),
          telCell = listOf("090-1234-5678"),
          email = listOf("taro@old.example"),
          adr = "旧社の住所",
          note = "古いメモ",
        ),
      )
    val incoming =
      card(
        "YAMADA Taro",
        CardDetails.fromRaw(
          fnAlt = "Taro Yamada",
          org = "新社",
          title = "部長",
          telCell = listOf("+81 90-1234-5678"),
          email = listOf("taro@new.example"),
          note = "新しいメモ",
        ),
      )

    val merged = CardMerge.merge(existing, incoming, AffiliationSource.Incoming, phoneKey)

    assertEquals(existing.uid, merged.uid)
    assertEquals("山田 太郎", merged.fn.value)
    assertEquals("Taro Yamada", merged.details.fnAlt?.value)
    assertEquals("新社", merged.details.org?.value)
    assertEquals("部長", merged.details.title?.value)
    // 所属はまとめて新しい側にする。旧社の代表番号と住所は残さない。
    assertTrue(merged.details.tel.isEmpty())
    assertNull(merged.details.adr)
    assertEquals(listOf("090-1234-5678"), merged.details.telCell.map { it.value })
    assertEquals(listOf("taro@old.example", "taro@new.example"), merged.details.email.map { it.value })
    assertEquals("古いメモ\n新しいメモ", merged.details.note?.value)

    val kept = CardMerge.merge(existing, incoming, AffiliationSource.Existing, phoneKey)
    assertEquals("旧社", kept.details.org?.value)
    assertEquals("旧社の住所", kept.details.adr?.value)
  }
}
