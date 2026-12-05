package com.yutakobayashi.yosuga.testing

import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import com.yutakobayashi.yosuga.data.analysis.AnalysisImage
import com.yutakobayashi.yosuga.data.analysis.ChatCompletionsAnalysisClient
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.HASH_A
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AnalysisFixtureTest {
  @get:Rule val api = MockAnalysisServer()

  private val client = ChatCompletionsAnalysisClient(connectTimeoutMillis = 2_000, callTimeoutMillis = 2_000)
  private val image = AnalysisImage(byteArrayOf(1, 2, 3), "image/png")

  @Test
  fun everyFixtureIsReadByTheProductionClientThroughOneRequest() = runTest {
    for ((index, fixture) in AnalysisFixture.entries.withIndex()) {
      api.enqueue(fixture)

      val result = client.analyze(api.credentials, listOf(image))

      assertEquals(fixture.name, AnalysisClientResult.Read(fixture.cards), result)
      assertEquals(fixture.name, fixture.expectedCards, fixture.cards.size)
      assertEquals(fixture.name, index + 1, api.requestCount)
    }
  }

  @Test
  fun thereAreSevenDistinctFixtures() {
    assertEquals(7, AnalysisFixture.entries.size)
    assertEquals(7, AnalysisFixture.entries.map { it.content }.toSet().size)
  }

  @Test
  fun singleCardFixturesHaveAnFn() {
    for (fixture in listOf(AnalysisFixture.JapaneseSingle, AnalysisFixture.EnglishSingle, AnalysisFixture.AlternateScriptName)) {
      assertTrue(fixture.name, fixture.cards.single().fn!!.isNotBlank())
    }
  }

  @Test
  fun alternateScriptNameKeepsBothNamesAsPrinted() {
    val card = AnalysisFixture.AlternateScriptName.cards.single()

    assertEquals("検証 花子", card.fn)
    assertEquals("Hanako Kensho", card.fnAlt)
    assertEquals("Hanako Kensho", candidate(card).details.fnAlt?.value)
  }

  @Test
  fun otherFixturesHaveNoAlternateName() {
    val others = AnalysisFixture.entries - AnalysisFixture.AlternateScriptName
    assertTrue(others.flatMap { it.cards }.all { it.fnAlt == null })
  }

  @Test
  fun needsAttentionHasAnUnconfirmableCandidateAndAMalformedEmail() {
    val (missingFn, malformedEmail) = AnalysisFixture.NeedsAttention.cards.map(::candidate)

    assertFalse(missingFn.isConfirmable)
    assertEquals(null, missingFn.details.title)
    assertTrue(malformedEmail.isConfirmable)
    assertEquals(listOf("ichiro.suzuki@@example"), malformedEmail.details.email.map { it.value })
    assertEquals(null, malformedEmail.details.note)
  }

  @Test
  fun specialCharactersKeepCommasQuotesAndLineBreaks() {
    val card = AnalysisFixture.SpecialCharacters.cards.single()

    assertEquals("合同会社 \"テスト, 研究所\"\n第二開発部", card.org)
    assertEquals("主任研究員, \"R&D\"", card.title)
    assertEquals("1行目\r\n2行目", card.note)
  }

  private fun candidate(card: com.yutakobayashi.yosuga.data.analysis.ReadCard) =
    Candidate.fromRaw(
      HASH_A,
      card.fn,
      CardDetails.fromRaw(
        fnAlt = card.fnAlt,
        n = card.n,
        org = card.org,
        orgAlt = card.orgAlt,
        orgUnit = card.orgUnit,
        title = card.title,
        tel = card.tel,
        telCell = card.telCell,
        fax = card.fax,
        email = card.email,
        adr = card.adr,
        url = card.url,
        social = card.social.mapNotNull { com.yutakobayashi.yosuga.domain.SocialProfile.of(it.service, it.value) },
        note = card.note,
      ),
    )
}
