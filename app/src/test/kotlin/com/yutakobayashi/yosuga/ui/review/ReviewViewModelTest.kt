package com.yutakobayashi.yosuga.ui.review

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.AnalysisMode
import com.yutakobayashi.yosuga.data.analysis.AnalysisQueue
import com.yutakobayashi.yosuga.data.analysis.AnalysisRunner
import com.yutakobayashi.yosuga.data.analysis.QueuedAnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.SequentialAnalysisQueue
import com.yutakobayashi.yosuga.data.analysis.pngBytes
import com.yutakobayashi.yosuga.data.auth.ByoAuthMethod
import com.yutakobayashi.yosuga.data.capture.fakePage
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.data.folder.FakeDocument
import com.yutakobayashi.yosuga.data.folder.FakeFolderAccess
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.data.folder.ImageDeletion
import com.yutakobayashi.yosuga.data.folder.InMemoryFolderStore
import com.yutakobayashi.yosuga.data.settings.AnalysisCredentials
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import com.yutakobayashi.yosuga.domain.Attention
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.testing.AnalysisFixture
import com.yutakobayashi.yosuga.testing.MockAnalysisServer
import com.yutakobayashi.yosuga.ui.common.BackAdditionFailure
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * レビュー画面の流れを、実際の DB・解析クライアント・MockWebServer で確かめる。
 *
 * HTTP リクエスト数は [MockAnalysisServer.requestCount] で数える。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReviewViewModelTest {
  @get:Rule val api = MockAnalysisServer()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private val access = FakeFolderAccess()
  /** 選んだ認証方式が解析に使える状態か。 */
  private val isAnalysisReady = MutableStateFlow(true)
  private var credentials: AnalysisCredentials? = null

  private lateinit var database: YosugaDatabase
  private lateinit var cards: CardRepository
  private lateinit var folders: FolderRepository

  @Before
  fun setUp() {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    database = YosugaDatabase.build(context, DATABASE)
    cards = CardRepository(
      database,
      SourceImageFiles(imageDirectory),
      SharedImageFiles(File(context.cacheDir, "exports/images")),
      Dispatchers.IO,
    )
    folders = FolderRepository(InMemoryFolderStore(), access, database, cards, Dispatchers.IO)
    access.documents += FakeDocument.of(TREE, NAME, 1, IMAGE)
    credentials = api.credentials
  }

  private val viewModels = mutableListOf<ReviewViewModel>()

  @After
  fun tearDown() {
    // 動いている処理を止めてから DB を閉じる。閉じた DB に触れた例外が、ほかのテストに漏れないようにする。
    runBlocking {
      queueScope.coroutineContext.job.cancelAndJoin()
      viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
    }
    database.close()
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    Dispatchers.resetMain()
  }

  /** 解析の列を動かすスコープ。アプリではプロセスと同じ寿命で、画面を離れても解析が続く。 */
  private val queueScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private fun runner() =
    AnalysisRunner(cards, ByoAuthMethod({ credentials }, MutableStateFlow(true)), ioDispatcher = Dispatchers.IO)

  private fun queue() = SequentialAnalysisQueue(folders, runner(), queueScope)

  private fun viewModel(queue: AnalysisQueue = queue()): ReviewViewModel =
    ReviewViewModel(DOCUMENT, isAnalysisReady, folders, cards, queue).also { viewModels += it }

  @Test
  fun addingABackAnalyzesTheFrontAndTheBackInOneRequest() = runBlocking {
    // ADR 0016: 片面の画像に裏を足すと、表と裏を 1 回の要求で解析する。
    folders.select(TREE)
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.JapaneseSingle)

    viewModel.addBack(fakePage(OTHER_IMAGE))

    assertTrue(viewModel.await { it is ReviewUiState.Reviewing || it is ReviewUiState.NotAnalyzed } is ReviewUiState.Reviewing)
    assertEquals(1, api.requestCount)
    assertNotNull(cards.backImage(HASH))
    assertNotNull(viewModel.backImage.value)
    assertEquals(2, Regex("image_url").findAll(api.takeRequest().body.readUtf8()).count() / 2)
  }

  @Test
  fun addingABackToAReviewedImageReplacesTheSavedCardsOnSave() = runBlocking {
    // ADR 0016: 保存済みの名刺は、解析し直した結果を保存した時点で置き換える。氏名が同じなら UID を引き継ぐ。
    folders.select(TREE)
    val queue = queue()
    api.enqueue(AnalysisFixture.JapaneseSingle)
    viewModel(queue).also { it.await { state -> state is ReviewUiState.NotAnalyzed } }.run {
      analyzeAndReview()
      saveAndAwait()
    }
    val saved = cards.cards(HASH).single()
    folders.addBack(DOCUMENT, fakePage(OTHER_IMAGE), LocalDateTime.of(2026, 12, 4, 10, 0, 0))
    api.enqueue(AnalysisFixture.JapaneseSingle)
    queue.enqueue(DOCUMENT, AnalysisMode.Again)

    val reopened = viewModel(queue)
    val reviewing = reopened.await { it is ReviewUiState.Reviewing } as ReviewUiState.Reviewing
    assertEquals(1, reviewing.replaces)
    assertEquals(listOf(saved), cards.cards(HASH))
    reopened.saveAndAwait()

    val replaced = cards.cards(HASH).single()
    assertEquals(saved.uid, replaced.uid)
    assertEquals(2, api.requestCount)
  }

  @Test
  fun addingABackThatFailsToAnalyzeKeepsThePreviousResultWithinReach() = runBlocking {
    // ADR 0016: 裏を足した解析が失敗しても、表だけで読んだ前の結果を失わない。
    folders.select(TREE)
    api.enqueue(AnalysisFixture.JapaneseSingle)
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    val before = viewModel.analyzeAndReview()
    api.enqueueStatus(500)

    viewModel.addBack(fakePage(OTHER_IMAGE))

    val failed = viewModel.await { it is ReviewUiState.NotAnalyzed } as ReviewUiState.NotAnalyzed
    assertNotNull(failed.failure)
    assertTrue(failed.hasPreviousResult)

    viewModel.restorePreviousResult()

    val restored = viewModel.await { it is ReviewUiState.Reviewing } as ReviewUiState.Reviewing
    assertEquals(before.review.candidates, restored.review.candidates)
    assertEquals(2, api.requestCount)
  }

  @Test
  fun savedImageWhoseReanalysisFailedOpensTheImageDetailWhenTheReasonIsForgotten() = runBlocking {
    // 名刺は残っている。理由を覚えていない（アプリを開き直した）ときは、画像詳細でやり直せるようにする。
    folders.select(TREE)
    api.enqueue(AnalysisFixture.JapaneseSingle)
    viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }.run {
      analyzeAndReview()
      saveAndAwait()
    }
    cards.startAnalysis(HASH, again = true)
    cards.recordFailure(HASH)

    val reopened = viewModel()

    assertEquals(ReviewUiState.AlreadyCompleted(HASH), reopened.await { it !is ReviewUiState.Loading })
  }

  @Test
  fun valueEditedByHandIsKeptWhenTheImageIsAnalyzedAgain() = runBlocking {
    // ADR 0024: 手で直した値は、解析し直しても既定で残る。新しい読み取りと違う項目だけ、選び直せる。
    folders.select(TREE)
    val queue = queue()
    api.enqueue(AnalysisFixture.JapaneseSingle)
    viewModel(queue).also { it.await { state -> state is ReviewUiState.NotAnalyzed } }.run {
      analyzeAndReview()
      saveAndAwait()
    }
    val saved = cards.cards(HASH).single()
    val edited = Card.of(saved.uid, saved.fn, saved.details.copy(org = PropertyValue.of("手で直した会社"), title = PropertyValue.of("手で直した役職")))
    cards.editCard(edited)
    api.enqueue(AnalysisFixture.JapaneseSingle)
    queue.enqueue(DOCUMENT, AnalysisMode.Again)

    val reopened = viewModel(queue)
    val reviewing = reopened.await { it is ReviewUiState.Reviewing } as ReviewUiState.Reviewing
    assertEquals(
      listOf(
        EditConflict(CardField.Org, listOf("手で直した会社"), listOfNotNull(saved.details.org?.value)),
        EditConflict(CardField.Title, listOf("手で直した役職"), listOfNotNull(saved.details.title?.value)),
      ),
      reviewing.editConflicts.getValue(0),
    )
    // 役職だけ、新しい読み取りに替える。
    reopened.chooseEdit(0, CardField.Title, useNewReading = true)
    reopened.saveAndAwait()

    val stored = cards.cards(HASH).single()
    assertEquals(saved.uid, stored.uid)
    assertEquals("手で直した会社", stored.details.org?.value)
    assertEquals(saved.details.title, stored.details.title)
    // 残した項目だけが、手で直した項目として残る。
    val next = (Candidate.fromRaw(HASH, fn = stored.fn.value).confirm() as ConfirmationResult.Confirmed).card
    assertEquals(setOf(CardField.Org), cards.editsToCarryOver(HASH, listOf(next)).getValue(next.uid).fields)
  }

  @Test
  fun addingABackWithoutWritePermissionKeepsTheStateAndReportsWhy() = runBlocking {
    folders.select(TREE)
    access.writable.clear()
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }

    viewModel.addBack(fakePage(OTHER_IMAGE))

    val failure = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.backFailure.first { it != null } } }
    assertEquals(BackAdditionFailure.NotWritable, failure)
    assertEquals(ReviewUiState.NotAnalyzed(), viewModel.await { it !is ReviewUiState.Analyzing })
    assertEquals(0, api.requestCount)
  }

  @Test
  fun savingOffersTheNextImageAwaitingReview() = runBlocking {
    // 連続撮影でたまった確認待ちを、1 枚ずつ続けて確認できる。
    access.documents += FakeDocument.of(TREE, OTHER_NAME, 2, OTHER_IMAGE)
    folders.select(TREE)
    val queue = queue()
    api.enqueue(AnalysisFixture.JapaneseSingle)
    api.enqueue(AnalysisFixture.EnglishSingle)
    queue.enqueue(DOCUMENT)
    queue.enqueue(OTHER_DOCUMENT)
    withContext(Dispatchers.Default) { withTimeout(5_000) { queue.pending.first { it.isEmpty() } } }

    val first = viewModel(queue).also { it.await { state -> state is ReviewUiState.Reviewing } }
    first.saveAndAwait()

    assertEquals(OTHER_DOCUMENT, first.nextToReview.value?.uri)
  }

  @Test
  fun savingTheLastImageAwaitingReviewOffersNothing() = runBlocking {
    folders.select(TREE)
    api.enqueue(AnalysisFixture.JapaneseSingle)
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    viewModel.analyzeAndReview()

    viewModel.saveAndAwait()

    assertNull(viewModel.nextToReview.value)
  }

  @Test
  fun queueAnalyzesACompletedImageAgainOnlyWhenAsked() = runBlocking {
    // ADR 0016: 裏を足したときだけ、保存済みの画像を解析し直す。保存済みの名刺は残す。
    val queue = queue()
    api.enqueue(AnalysisFixture.JapaneseSingle)
    val viewModel = viewModel(queue).also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    viewModel.analyzeAndReview()
    viewModel.saveAndAwait()
    val saved = cards.cards(HASH)

    queue.enqueue(DOCUMENT, AnalysisMode.Retry)
    withContext(Dispatchers.Default) { withTimeout(5_000) { queue.pending.first { it.isEmpty() } } }
    assertEquals(1, api.requestCount)

    api.enqueue(AnalysisFixture.JapaneseSingle)
    queue.enqueue(DOCUMENT, AnalysisMode.Again)
    withContext(Dispatchers.Default) { withTimeout(5_000) { queue.pending.first { it.isEmpty() } } }

    assertEquals(2, api.requestCount)
    assertTrue(cards.analysis(HASH)!!.status is AnalysisStatus.AwaitingReview)
    assertEquals(saved, cards.cards(HASH))
  }

  @Test
  fun deletingTheImageRemovesItFromTheFolderAndClosesTheScreen() = runBlocking {
    // ADR 0016: 未処理の画像も、解析画面から写真ごと消せる。
    folders.select(TREE)
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }

    viewModel.deleteImage()

    assertEquals(ReviewUiState.Done, viewModel.await { it == ReviewUiState.Done })
    assertTrue(access.documents.isEmpty())
    assertEquals(0, api.requestCount)
  }

  @Test
  fun deletingTheImageWithoutWritePermissionKeepsItAndReportsWhy() = runBlocking {
    folders.select(TREE)
    access.writable.clear()
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }

    viewModel.deleteImage()

    val failure = withContext(Dispatchers.Default) { withTimeout(5_000) { viewModel.deletionFailure.first { it != null } } }
    assertEquals(ImageDeletion.NotWritable, failure)
    assertEquals(ReviewUiState.NotAnalyzed(), viewModel.await { it !is ReviewUiState.Loading })
    assertEquals(1, access.documents.size)
  }

  @Test
  fun imageBeingAnalyzedCannotBeDeleted() = runBlocking {
    folders.select(TREE)
    val queue =
      object : AnalysisQueue {
        override val pending = MutableStateFlow(setOf(DOCUMENT))
        override val failures = MutableStateFlow(emptyMap<String, QueuedAnalysisFailure>())

        override fun enqueue(documentUri: String, mode: AnalysisMode) = Unit
      }
    val viewModel = viewModel(queue).also { it.await { state -> state is ReviewUiState.Analyzing } }

    viewModel.deleteImage()

    assertEquals(ReviewUiState.Analyzing, viewModel.state.value)
    assertEquals(1, access.documents.size)
  }

  @Test
  fun queueKeepsTheFailureReasonAndMovesOnToTheNextImage() = runBlocking {
    // ADR 0015: 列で失敗した名刺を開くと、失敗の理由が出る。その 1 枚だけの理由なら、列は止まらない。
    // 次の画像でも同じ理由で失敗する場合に止まることは、SequentialAnalysisQueueTest で確かめる。
    access.documents += FakeDocument.of(TREE, OTHER_NAME, 2, OTHER_IMAGE)
    val queue = queue()
    api.enqueueCompletion("not json")
    api.enqueue(AnalysisFixture.JapaneseSingle)

    queue.enqueue(DOCUMENT)
    queue.enqueue(OTHER_DOCUMENT)
    withContext(Dispatchers.Default) { withTimeout(5_000) { queue.pending.first { it.isEmpty() } } }

    assertEquals(2, api.requestCount)
    assertEquals(setOf(DOCUMENT), queue.failures.value.keys)
    val opened = viewModel(queue).await { it !is ReviewUiState.Loading && it !is ReviewUiState.Analyzing }
    assertTrue(opened.toString(), opened is ReviewUiState.NotAnalyzed && opened.failure is Failure.Analysis)
    // 連続撮影の列は、失敗した解析を黙って送り直さない。
    queue.enqueue(DOCUMENT)
    withContext(Dispatchers.Default) { withTimeout(5_000) { queue.pending.first { it.isEmpty() } } }
    assertEquals(2, api.requestCount)
    // 解析し直していないので、理由は覚えたままにする。
    assertEquals(setOf(DOCUMENT), queue.failures.value.keys)
  }

  /** [failure] を覚えていて、何も解析しない列。 */
  private fun queueRemembering(failure: QueuedAnalysisFailure) =
    object : AnalysisQueue {
      override val pending = MutableStateFlow(emptySet<String>())
      override val failures = MutableStateFlow(mapOf(DOCUMENT to failure))

      override fun enqueue(documentUri: String, mode: AnalysisMode) = Unit
    }

  @Test
  fun reopeningAfterTheImageCouldNotBeReadOffersAnalysisAgain() = runBlocking {
    // 一時的に読めなかっただけの画像を、プロセスを終えるまで解析できなくしない。
    val opened = viewModel(queueRemembering(QueuedAnalysisFailure.Unavailable)).await { it !is ReviewUiState.Loading }

    assertEquals(ReviewUiState.NotAnalyzed(Failure.Unknown), opened)
  }

  @Test
  fun rememberedFailureIsIgnoredOnceTheSameContentHasBeenAnalyzed() = runBlocking {
    // 同じ内容の別の画像で解析が進んでいれば、古い理由ではなくその結果を出す。
    api.enqueue(AnalysisFixture.JapaneseSingle)
    val real = queue()
    real.enqueue(DOCUMENT)
    withContext(Dispatchers.Default) { withTimeout(5_000) { real.pending.first { it.isEmpty() } } }

    val opened = viewModel(queueRemembering(QueuedAnalysisFailure.NotConfigured)).await { it !is ReviewUiState.Loading }

    assertTrue(opened.toString(), opened is ReviewUiState.Reviewing)
  }

  @Test
  fun leavingTheScreenDoesNotCancelTheAnalysis() = runBlocking {
    // 解析は列が実行するので、画面を離れても要求は取り消されず、結果は確認待ちに残る。
    val queue = queue()
    val viewModel = viewModel(queue).also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.JapaneseSingle)

    viewModel.analyze()
    viewModel.viewModelScope.cancel()
    withContext(Dispatchers.Default) { withTimeout(5_000) { queue.pending.first { it.isEmpty() } } }

    assertEquals(1, api.requestCount)
    assertTrue(cards.analysis(HASH)!!.status is AnalysisStatus.AwaitingReview)
  }

  @Test
  fun queueAnalyzesOnceAndLeavesTheResultForReview() = runBlocking {
    // ADR 0015: 連続撮影の列は、同じ画像を 2 回入れても 1 回だけ送り、結果を確認待ちに残す。
    val queue = queue()
    api.enqueue(AnalysisFixture.JapaneseSingle)

    queue.enqueue(DOCUMENT)
    queue.enqueue(DOCUMENT)
    withContext(Dispatchers.Default) { withTimeout(5_000) { queue.pending.first { it.isEmpty() } } }

    assertEquals(1, api.requestCount)
    assertTrue(cards.analysis(HASH)!!.status is AnalysisStatus.AwaitingReview)
    assertTrue(cards.cards(HASH).isEmpty())
  }

  @Test
  fun imageInTheQueueWaitsForItInsteadOfSendingAgain() = runBlocking {
    val queue =
      object : AnalysisQueue {
        override val pending = MutableStateFlow(setOf(DOCUMENT))
        override val failures = MutableStateFlow(emptyMap<String, QueuedAnalysisFailure>())

        override fun enqueue(documentUri: String, mode: AnalysisMode) = Unit
      }
    val viewModel = viewModel(queue)
    assertEquals(ReviewUiState.Analyzing, viewModel.await { it !is ReviewUiState.Loading })

    viewModel.analyze()
    queue.pending.value = emptySet()

    assertEquals(ReviewUiState.NotAnalyzed(), viewModel.await { it !is ReviewUiState.Analyzing })
    assertEquals(0, api.requestCount)
  }

  @Test
  fun openingSendsNothingAndAnalyzeSendsExactlyOneRequest() = runBlocking {
    // AC2
    val viewModel = viewModel()
    assertEquals(ReviewUiState.NotAnalyzed(), viewModel.await { it !is ReviewUiState.Loading })
    assertEquals(0, api.requestCount)
    // 開いただけでは取り込まない。
    assertNull(cards.analysis(HASH))

    api.enqueue(AnalysisFixture.JapaneseSingle)
    viewModel.analyze()
    viewModel.await { it is ReviewUiState.Reviewing }

    assertEquals(1, api.requestCount)
  }

  @Test
  fun japaneseAndEnglishCardsHaveFnAndSaveOneCardEach() = runBlocking {
    // AC3
    for (fixture in listOf(AnalysisFixture.JapaneseSingle, AnalysisFixture.EnglishSingle)) {
      reset()
      val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
      api.enqueue(fixture)

      val reviewing = viewModel.analyzeAndReview()

      assertTrue(fixture.name, reviewing.review.candidates.single().candidate.fn!!.value.isNotBlank())
      viewModel.saveAndAwait()
      assertEquals(fixture.name, 1, cards.cards(HASH).size)
    }
  }

  @Test
  fun threePeopleNeedOneRequestAndAreAllSavedByDefault() = runBlocking {
    // AC15・AC19: 編集せずに「解析 → 保存」だけで 3 件保存される。
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.ThreePeople)

    val reviewing = viewModel.analyzeAndReview()
    assertEquals(3, reviewing.review.candidates.size)
    assertEquals(setOf(0, 1, 2), reviewing.review.selected)
    viewModel.saveAndAwait()

    assertEquals(1, api.requestCount)
    assertEquals(listOf("山田 太郎", "Jane Doe", "佐藤 花子"), cards.cards(HASH).map { it.fn.value })
    assertEquals(AnalysisStatus.Completed, cards.analysis(HASH)!!.status)
  }

  @Test
  fun deselectingSecondCandidateSavesTwoAndKeepsTheImage() = runBlocking {
    // AC16
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.ThreePeople)
    viewModel.analyzeAndReview()

    viewModel.select(1, include = false)
    viewModel.saveAndAwait()

    assertEquals(listOf("山田 太郎", "佐藤 花子"), cards.cards(HASH).map { it.fn.value })
    val image = cards.sourceImage(HASH)!!
    assertTrue(cards.file(image).exists())
  }

  @Test
  fun deselectingEveryCandidateSavesNothingAndDeletesTheCopy() = runBlocking {
    // AC17
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.ThreePeople)
    viewModel.analyzeAndReview()
    val copied = cards.file(cards.sourceImage(HASH)!!)

    (0..2).forEach { viewModel.select(it, include = false) }
    viewModel.saveAndAwait()

    assertTrue(cards.cards(HASH).isEmpty())
    assertNull(cards.sourceImage(HASH))
    assertFalse(copied.exists())
  }

  @Test
  fun noCardsFoundIsNotAFailureAndSavesNothing() = runBlocking {
    // AC18
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.NoCard)

    val reviewing = viewModel.analyzeAndReview()
    assertTrue(reviewing.review.isNoCardsFound)
    assertEquals(AnalysisStatus.AwaitingReview(emptyList()), cards.analysis(HASH)!!.status)
    viewModel.saveAndAwait()

    assertTrue(cards.cards(HASH).isEmpty())
  }

  @Test
  fun yellowCandidateIsSavedAndRedIsLeftOut() = runBlocking {
    // AC4・AC20
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.NeedsAttention)

    val reviewing = viewModel.analyzeAndReview()
    assertEquals(listOf(Attention.Blocking, Attention.Warning), reviewing.review.candidates.map { it.attention })
    viewModel.saveAndAwait()

    assertEquals(listOf("鈴木 一郎"), cards.cards(HASH).map { it.fn.value })
  }

  @Test
  fun incompleteSettingsBlockAnalysis() = runBlocking {
    // AC13
    isAnalysisReady.value = false
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }

    viewModel.analyze()

    assertEquals(ReviewUiState.NotAnalyzed(), viewModel.state.value)
    assertEquals(0, api.requestCount)
    assertNull(cards.analysis(HASH))
  }

  @Test
  fun failureShowsReasonAndRetrySendsOneMoreRequest() = runBlocking {
    // AC7
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueueStatus(401)
    viewModel.analyze()

    assertEquals(
      ReviewUiState.NotAnalyzed(Failure.Analysis(AnalysisFailure.Authentication)),
      viewModel.await { it is ReviewUiState.NotAnalyzed },
    )
    assertEquals(1, api.requestCount)

    api.enqueue(AnalysisFixture.JapaneseSingle)
    viewModel.analyzeAndReview()
    assertEquals(2, api.requestCount)
  }

  @Test
  fun reopeningShowsTheStoredReadResultWithoutSendingAgain() = runBlocking {
    val first = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.ThreePeople)
    first.analyzeAndReview()

    val reopened = viewModel().await { it !is ReviewUiState.Loading }

    assertEquals(3, (reopened as ReviewUiState.Reviewing).review.candidates.size)
    assertEquals(1, api.requestCount)
  }

  @Test
  fun reopeningACompletedImageLeadsToItsImageDetail() = runBlocking {
    val first = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.ThreePeople)
    first.analyzeAndReview()
    first.saveAndAwait()

    val reopened = viewModel().await { it !is ReviewUiState.Loading }

    assertEquals(ReviewUiState.AlreadyCompleted(HASH), reopened)
    assertEquals(1, api.requestCount)
  }

  /** ほかの名刺画像から、[JapaneseSingle] と同じメールアドレスを持つ、前の会社の名刺を保存しておく。 */
  private suspend fun saveEarlierCard(): Card {
    val other = cards.import(ByteArrayInputStream(OTHER_IMAGE)).sourceImage
    cards.startAnalysis(other)
    val candidate =
      Candidate.fromRaw(
        other,
        fn = "山田 太郎",
        details = CardDetails.fromRaw(org = "株式会社まえの会社", email = listOf("taro.yamada@example.co.jp")),
      )
    cards.recordReadResult(other, listOf(candidate))
    val card = (candidate.confirm() as ConfirmationResult.Confirmed).card
    cards.completeReview(other, listOf(card))
    return card
  }

  @Test
  fun candidateOfASavedPersonIsMergedIntoTheSavedCardByDefault() = runBlocking {
    // ADR 0019: メールアドレスが同じ名刺は、既定で保存済みの名刺にまとめ、会社は新しい名刺のものにする。
    val earlier = saveEarlierCard()
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.JapaneseSingle)

    val reviewing = viewModel.analyzeAndReview()

    assertEquals(earlier.uid, reviewing.duplicates.getValue(0).card.uid)
    assertEquals(DuplicateChoice.MergeWithNewAffiliation, reviewing.duplicateChoice(0))
    viewModel.saveAndAwait()
    val saved = cards.savedCards().single().card
    assertEquals(earlier.uid, saved.uid)
    assertEquals("株式会社サンプル商事", saved.details.org?.value)
    assertEquals(listOf(HASH), cards.mergedImages(earlier.uid).map { it.contentHash })
    assertNotNull(cards.sourceImage(HASH))
  }

  @Test
  fun sharedEmailWithADifferentNameIsNotMergedByDefault() = runBlocking {
    // メールが同じでも氏名が違えば、共有の連絡先を持つ別の人かもしれない。既定ではまとめない。
    val other = cards.import(ByteArrayInputStream(OTHER_IMAGE)).sourceImage
    cards.startAnalysis(other)
    val colleague =
      Candidate.fromRaw(other, fn = "佐藤 花子", details = CardDetails.fromRaw(email = listOf("taro.yamada@example.co.jp")))
    cards.recordReadResult(other, listOf(colleague))
    cards.completeReview(other, listOf((colleague.confirm() as ConfirmationResult.Confirmed).card))
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.JapaneseSingle)

    val reviewing = viewModel.analyzeAndReview()

    assertEquals(DuplicateChoice.Separate, reviewing.duplicateChoice(0))
    viewModel.saveAndAwait()
    assertEquals(2, cards.savedCards().size)
    assertTrue(cards.keptSeparate().isEmpty())
  }

  @Test
  fun openingAnImageMergedIntoAnotherCardLeadsToThatCardsImageDetail() = runBlocking {
    val earlier = saveEarlierCard()
    val first = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.JapaneseSingle)
    first.analyzeAndReview()
    first.saveAndAwait()

    val reopened = viewModel().await { it !is ReviewUiState.Loading }

    assertEquals(ReviewUiState.AlreadyCompleted(cards.savedCards().single { it.card.uid == earlier.uid }.sourceImage), reopened)
  }

  @Test
  fun choosingSeparateSavesBothCardsAndRemembersTheAnswer() = runBlocking {
    val earlier = saveEarlierCard()
    val viewModel = viewModel().also { it.await { state -> state is ReviewUiState.NotAnalyzed } }
    api.enqueue(AnalysisFixture.JapaneseSingle)
    viewModel.analyzeAndReview()

    viewModel.chooseDuplicate(0, DuplicateChoice.Separate)
    viewModel.saveAndAwait()

    assertEquals(2, cards.savedCards().size)
    val new = cards.cards(HASH).single()
    assertEquals(setOf(setOf(earlier.uid, new.uid)), cards.keptSeparate())
    assertTrue(cards.mergedImages(earlier.uid).isEmpty())
  }

  private suspend fun ReviewViewModel.analyzeAndReview(): ReviewUiState.Reviewing {
    analyze()
    return await { it is ReviewUiState.Reviewing || it is ReviewUiState.NotAnalyzed } as ReviewUiState.Reviewing
  }

  private suspend fun ReviewViewModel.saveAndAwait() {
    save()
    await { it == ReviewUiState.Done }
  }

  /** 実スレッドで進む DB と HTTP を、実時間で待つ。 */
  private suspend fun ReviewViewModel.await(predicate: (ReviewUiState) -> Boolean): ReviewUiState =
    withContext(Dispatchers.Default) { withTimeout(5_000) { state.first(predicate) } }

  private suspend fun reset() {
    withContext(Dispatchers.IO) { database.clearAllTables() }
    imageDirectory.deleteRecursively()
  }

  private companion object {
    const val DATABASE = "review-view-model-test.db"
    const val TREE = "content://provider/tree/cards"
    const val NAME = "card.png"
    const val DOCUMENT = "$TREE/document/$NAME"
    const val OTHER_NAME = "other.png"
    const val OTHER_DOCUMENT = "$TREE/document/$OTHER_NAME"
    val IMAGE = pngBytes(40, 25)
    val OTHER_IMAGE = pngBytes(41, 25)
    val HASH =
      ContentHash(MessageDigest.getInstance("SHA-256").digest(IMAGE).joinToString("") { "%02x".format(it) })
  }
}
