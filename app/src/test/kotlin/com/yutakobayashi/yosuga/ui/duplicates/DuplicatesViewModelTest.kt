package com.yutakobayashi.yosuga.ui.duplicates

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.domain.AffiliationSource
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.DuplicateStrength
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ADR 0019: 保存済みの名刺どうしの重複を、まとめる、または「別の人」と答える。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DuplicatesViewModelTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private lateinit var database: YosugaDatabase
  private lateinit var cards: CardRepository
  private lateinit var viewModel: DuplicatesViewModel

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    database = YosugaDatabase.build(context, DATABASE)
    cards =
      CardRepository(database, SourceImageFiles(imageDirectory), SharedImageFiles(File(context.cacheDir, "exports/images")), Dispatchers.IO)
    viewModel = DuplicatesViewModel(cards)
  }

  @After
  fun tearDown() {
    runBlocking { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
    database.close()
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    Dispatchers.resetMain()
  }

  @Test
  fun pairsListCardsOfTheSamePersonWithTheirImages() = runBlocking {
    val first = save(byteArrayOf(1), "山田 太郎", "株式会社まえの会社")
    val second = save(byteArrayOf(2), "山田 太郎", "株式会社いまの会社")
    save(byteArrayOf(3), "佐藤 花子", "株式会社いまの会社")

    viewModel.refresh()
    val item = awaitPairs { it.isNotEmpty() }.single()

    assertEquals(first.uid to second.uid, item.pair.first.uid to item.pair.second.uid)
    assertEquals(DuplicateStrength.Likely, item.pair.strength)
    assertTrue(item.firstFile!!.exists() && item.secondFile!!.exists())
  }

  @Test
  fun mergingKeepsTheFirstCardWithTheChosenAffiliation() = runBlocking {
    val first = save(byteArrayOf(1), "山田 太郎", "株式会社まえの会社")
    save(byteArrayOf(2), "山田 太郎", "株式会社いまの会社")
    viewModel.refresh()
    val pair = awaitPairs { it.isNotEmpty() }.single().pair

    viewModel.merge(pair, AffiliationSource.Incoming)
    awaitPairs { it.isEmpty() }

    val saved = cards.savedCards().single().card
    assertEquals(first.uid, saved.uid)
    assertEquals("株式会社いまの会社", saved.details.org?.value)
    assertEquals(1, cards.mergedImages(first.uid).size)
  }

  @Test
  fun keepingSeparateRemovesThePairAndKeepsBothCards() = runBlocking {
    save(byteArrayOf(1), "山田 太郎", "株式会社まえの会社")
    save(byteArrayOf(2), "山田 太郎", "株式会社いまの会社")
    viewModel.refresh()
    val pair = awaitPairs { it.isNotEmpty() }.single().pair

    viewModel.keepSeparate(pair)
    awaitPairs { it.isEmpty() }

    assertEquals(2, cards.savedCards().size)
  }

  private suspend fun awaitPairs(predicate: (List<DuplicateItem>) -> Boolean): List<DuplicateItem> =
    withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.pairs.first { it != null && predicate(it) }!! } }

  /** [bytes] の名刺画像から、メールアドレスが同じ [fn] の名刺を保存する。 */
  private suspend fun save(bytes: ByteArray, fn: String, org: String): Card {
    val hash = cards.import(ByteArrayInputStream(bytes)).sourceImage
    cards.startAnalysis(hash)
    val email = if (fn == "山田 太郎") listOf("taro@example.com") else emptyList()
    val candidate = Candidate.fromRaw(hash, fn = fn, details = CardDetails.fromRaw(org = org, email = email))
    cards.recordReadResult(hash, listOf(candidate))
    val card = (candidate.confirm() as ConfirmationResult.Confirmed).card
    cards.completeReview(hash, listOf(card))
    return card
  }

  private companion object {
    const val DATABASE = "duplicates-view-model-test.db"
  }
}
