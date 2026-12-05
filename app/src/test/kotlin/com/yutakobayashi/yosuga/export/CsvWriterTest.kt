package com.yutakobayashi.yosuga.export

import com.yutakobayashi.yosuga.export.ExportFixtures.card
import com.yutakobayashi.yosuga.export.ExportFixtures.fnOnly
import com.yutakobayashi.yosuga.export.ExportFixtures.hash
import com.yutakobayashi.yosuga.testing.AnalysisFixture
import com.yutakobayashi.yosuga.testing.Golden
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CsvWriterTest {
  private val cards =
    listOf(
      ExportCard(card(1, AnalysisFixture.JapaneseSingle.cards.single()), hash('a')),
      ExportCard(card(2, AnalysisFixture.EnglishSingle.cards.single()), hash('b')),
      ExportCard(card(3, AnalysisFixture.SpecialCharacters.cards.single()), hash('c'), photo = byteArrayOf(1)),
      ExportCard(card(4, AnalysisFixture.AlternateScriptName.cards.single()), hash('d')),
    )

  /** AC10・AC23: カンマ・引用符・改行を含む値、`uid` と `photo_sha256` 列をゴールデンで固定する。 */
  @Test
  fun matchesGolden() {
    Golden.assertMatches("export/cards.csv", ExportFormat.Csv.write(cards))
  }

  @Test
  fun quotesFieldsWithCommaQuoteOrLineBreak() {
    val text = String(ExportFormat.Csv.write(cards), Charsets.UTF_8)

    assertEquals(
      "urn:uuid:00000000-0000-4000-8000-000000000003,高橋 次郎,,高橋;次郎;;;," +
        "\"合同会社 \"\"テスト, 研究所\"\"\n第二開発部\",,,\"主任研究員, \"\"R&D\"\"\"," +
        "045-000-0000,,,jiro.takahashi@example.org,,,,\"1行目\r\n2行目\"," + "c".repeat(64) + "\r\n",
      text.substring(
        text.indexOf("urn:uuid:00000000-0000-4000-8000-000000000003"),
        text.indexOf("urn:uuid:00000000-0000-4000-8000-000000000004"),
      ),
    )
  }

  /** ADR 0010: 部署は `org_unit`、携帯と FAX はそれぞれの列に入る。 */
  @Test
  fun writesOrgUnitAndPhoneKindsInTheirOwnColumns() {
    val text = String(ExportFormat.Csv.write(cards.take(1)), Charsets.UTF_8)

    assertEquals(
      HEADER +
        "urn:uuid:00000000-0000-4000-8000-000000000001,山田 太郎,,山田;太郎;;;,株式会社サンプル商事,\"Sample Trading Co., Ltd.\",営業部,部長," +
        "03-0000-0000,090-0000-0000,03-0000-0001,taro.yamada@example.co.jp," +
        "〒100-0000 東京都千代田区架空町1-2-3 サンプルビル5F,https://www.example.co.jp/;www.example.jp/recruit,X=@taro_sample;@taro@social.example,," + "a".repeat(64) + "\r\n",
      text,
    )
  }

  @Test
  fun joinsMultipleValuesWithSemicolon() {
    val card =
      com.yutakobayashi.yosuga.domain.Card.of(
        uid = ExportFixtures.uid(1),
        fn = com.yutakobayashi.yosuga.domain.PropertyValue.of("見本 花子")!!,
        details =
          com.yutakobayashi.yosuga.domain.CardDetails.fromRaw(
            tel = listOf("03-0000-0000", "03-0000-0002"),
            telCell = listOf("090-0000-0000", "080-0000-0000"),
          ),
      )
    val text = String(ExportFormat.Csv.write(listOf(ExportCard(card, hash('a')))), Charsets.UTF_8)

    assertEquals(
      HEADER +
        "urn:uuid:00000000-0000-4000-8000-000000000001,見本 花子,,,,,,," +
        "03-0000-0000;03-0000-0002,090-0000-0000;080-0000-0000,,,,,,," + "a".repeat(64) + "\r\n",
      text,
    )
  }

  /** ADR 0004: 複数の値を持てる列では、値の中の `\` と `;` をエスケープし、区切りの `;` と見分けられるようにする。 */
  @Test
  fun escapesSeparatorsInsideMultiValueCells() {
    val card =
      com.yutakobayashi.yosuga.domain.Card.of(
        uid = ExportFixtures.uid(1),
        fn = com.yutakobayashi.yosuga.domain.PropertyValue.of("見本 花子")!!,
        details =
          com.yutakobayashi.yosuga.domain.CardDetails.fromRaw(
            tel = listOf("03-0000-0000;ext=12", "03-0000-0002"),
            url = listOf("https://example.com/a;b", """C:\path"""),
            note = "a;b",
          ).copy(
            social =
              listOfNotNull(
                com.yutakobayashi.yosuga.domain.SocialProfile.of("A=B", "x;y=z"),
                com.yutakobayashi.yosuga.domain.SocialProfile.of(null, "https://example.com/?q=1"),
              )
          ),
      )
    val text = String(ExportFormat.Csv.write(listOf(ExportCard(card, hash('a')))), Charsets.UTF_8)

    assertEquals(
      HEADER +
        "urn:uuid:00000000-0000-4000-8000-000000000001,見本 花子,,,,,,," +
        """03-0000-0000\;ext=12;03-0000-0002,,,,,""" +
        """https://example.com/a\;b;C:\\path,""" +
        """A\=B=x\;y=z;https://example.com/?q\=1,""" +
        // 値を 1 つしか持てない列はエスケープしない。
        "a;b," +
        "a".repeat(64) +
        "\r\n",
      text,
    )
  }

  /** ADR 0008: 併記された氏名は `fn` の直後の `fn_alt` 列に入る。 */
  @Test
  fun writesAlternateNameRightAfterFn() {
    val text = String(ExportFormat.Csv.write(cards.drop(3)), Charsets.UTF_8)

    assertEquals(
      HEADER +
        "urn:uuid:00000000-0000-4000-8000-000000000004,検証 花子,Hanako Kensho,検証;花子;;;,株式会社見本システムズ,,," +
        "開発部 主任,06-0000-0000,,,hanako.kensho@example.jp,,,,," + "d".repeat(64) + "\r\n",
      text,
    )
  }

  /** AC11: 値の無い項目は空のセルになり、他の値で埋めない。ヘッダは常に同じ。 */
  @Test
  fun leavesEmptyPropertiesBlank() {
    val text = String(ExportFormat.Csv.write(listOf(ExportCard(fnOnly(1), hash('a')))), Charsets.UTF_8)

    assertEquals(
      HEADER +
        "urn:uuid:00000000-0000-4000-8000-000000000001,見本 花子,,,,,,,,,,,,,,," + "a".repeat(64) + "\r\n",
      text,
    )
  }

  @Test
  fun writesOnlyHeaderForNoCards() {
    assertEquals(
      HEADER,
      String(ExportFormat.Csv.write(emptyList()), Charsets.UTF_8),
    )
  }

  private companion object {
    const val HEADER = "uid,fn,fn_alt,n,org,org_alt,org_unit,title,tel,tel_cell,fax,email,adr,url,social,note,photo_sha256\r\n"
  }

  /** AC12: 同じ名刺を書き出し直すと同じバイト列になる。 */
  @Test
  fun rewritingProducesIdenticalBytes() {
    assertArrayEquals(ExportFormat.Csv.write(cards), ExportFormat.Csv.write(cards))
  }
}
