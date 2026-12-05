package com.yutakobayashi.yosuga.data.card

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.domain.AnalysisProvenance
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.withFieldsFrom
import com.yutakobayashi.yosuga.domain.Uid
import com.yutakobayashi.yosuga.domain.CardEdits
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.ImageProgress
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.QrValue
import com.yutakobayashi.yosuga.domain.TwoSidedCard
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CardRepositoryTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private val sharedDirectory = File(context.cacheDir, "exports/images")
  private val openDatabases = mutableListOf<YosugaDatabase>()

  private lateinit var repository: CardRepository

  /** リポジトリに渡す今の時刻。 */
  private var clock = 1_000L

  @Before
  fun setUp() {
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    sharedDirectory.deleteRecursively()
    repository = openRepository()
  }

  @After
  fun tearDown() {
    openDatabases.forEach { it.close() }
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    sharedDirectory.deleteRecursively()
  }

  @Test
  fun importCopiesImageUnmodifiedUnderContentHashName() = runTest {
    val analysis = repository.import(ByteArrayInputStream(IMAGE))

    assertEquals(sha256(IMAGE), analysis.sourceImage.value)
    assertEquals(AnalysisStatus.NotAnalyzed, analysis.status)
    val image = repository.sourceImage(analysis.sourceImage)!!
    val file = repository.file(image)
    assertEquals(analysis.sourceImage.value, file.name)
    assertEquals(imageDirectory, file.parentFile)
    assertArrayEquals(IMAGE, file.readBytes())
  }

  @Test
  fun importingCopyOfSameImageReusesAnalysis() = runTest {
    // AC5
    val first = repository.import(ByteArrayInputStream(IMAGE))
    repository.startAnalysis(first.sourceImage)

    val second = repository.import(ByteArrayInputStream(IMAGE.copyOf()))

    assertEquals(first.sourceImage, second.sourceImage)
    assertEquals(AnalysisStatus.Analyzing, second.status)
    assertEquals(listOf(first.sourceImage.value), imageDirectory.list()!!.toList())
  }

  @Test
  fun differentImagesGetSeparateAnalyses() = runTest {
    val first = repository.import(ByteArrayInputStream(IMAGE))
    val second = repository.import(ByteArrayInputStream(OTHER_IMAGE))

    assertFalse(first.sourceImage == second.sourceImage)
    assertEquals(2, imageDirectory.list()!!.size)
  }

  @Test
  fun analysisInterruptedByProcessDeathFailsAfterRestart() = runTest {
    // AC8
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    restartProcess()

    val restored = repository.analysis(hash)!!

    assertEquals(AnalysisStatus.Failed, restored.status)
    assertTrue(repository.cards(hash).isEmpty())
    assertTrue(repository.file(repository.sourceImage(hash)!!).exists())
  }

  @Test
  fun restartKeepsAnalysesThatWereNotRunning() = runTest {
    val awaiting = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(awaiting)
    repository.recordReadResult(awaiting, listOf(candidate(awaiting, "山田 太郎")))
    val notAnalyzed = repository.import(ByteArrayInputStream(OTHER_IMAGE)).sourceImage
    restartProcess()

    assertEquals(
      AnalysisStatus.AwaitingReview(listOf(candidate(awaiting, "山田 太郎"))),
      repository.analysis(awaiting)!!.status,
    )
    assertEquals(AnalysisStatus.NotAnalyzed, repository.analysis(notAnalyzed)!!.status)
  }

  @Test
  fun failedAnalysisCanBeRetried() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    restartProcess()

    repository.startAnalysis(hash)

    assertEquals(AnalysisStatus.Analyzing, repository.analysis(hash)!!.status)
  }

  @Test
  fun readResultKeepsCandidatesInOrderWithAllProperties() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    val candidates = listOf(
      Candidate.fromRaw(
        hash,
        fn = " Taro Yamada ",
        details = CardDetails.fromRaw(
          n = "Yamada;Taro",
          org = "Example, Inc.",
          tel = listOf("03-0000-0000", "", "090-0000-0000"),
          email = listOf("taro@example.com", "taro@example.com"),
          note = "line1\nline2",
        ),
      ),
      Candidate.fromRaw(hash, fn = null),
      candidate(hash, "佐藤 花子"),
    )
    repository.startAnalysis(hash)

    repository.recordReadResult(hash, candidates)

    assertEquals(AnalysisStatus.AwaitingReview(candidates), repository.analysis(hash)!!.status)
  }

  @Test
  fun readResultKeepsTheValuesReadFromTheQrCode() = runTest {
    // ADR 0013: 確認待ちの候補を読み直しても、QR から読んだ値の印が残る（連続撮影の列で解析した名刺も同じ）。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    val email = PropertyValue.of("taro@example.com")!!
    val fromQr = candidate(hash, "山田 太郎").copy(qrValues = setOf(QrValue(CardField.Email, email)))
    repository.startAnalysis(hash)

    repository.recordReadResult(hash, listOf(fromQr))
    restartProcess()

    val stored = (repository.analysis(hash)!!.status as AnalysisStatus.AwaitingReview).candidates.single()
    assertTrue(stored.isFromQr(CardField.Email, email))
    assertFalse(stored.isFromQr(CardField.Fn, PropertyValue.of("山田 太郎")!!))
  }

  /** [names] の候補を確定して保存する。 */
  private suspend fun saveCards(hash: ContentHash, vararg names: String): List<Card> {
    val cards = names.map { (candidate(hash, it).confirm() as ConfirmationResult.Confirmed).card }
    repository.completeReview(hash, cards)
    return cards
  }

  @Test
  fun analyzingAgainKeepsTheSavedCardsUntilTheNewReviewIsSaved() = runTest {
    // ADR 0016: 解析し直している間と、確認を終えるまでは、保存済みの名刺を残す。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    val saved = saveCards(hash, "山田 太郎")

    repository.startAnalysis(hash, again = true)
    assertEquals(AnalysisStatus.Analyzing, repository.analysis(hash)!!.status)
    assertEquals(saved, repository.cards(hash))
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎"), candidate(hash, "Jane Doe")))
    assertEquals(saved, repository.cards(hash))

    val replaced = saveCards(hash, "山田 太郎", "Jane Doe")

    val stored = repository.cards(hash)
    assertEquals(listOf("山田 太郎", "Jane Doe"), stored.map { it.fn.value })
    // 氏名が一致する名刺は UID を引き継ぎ、新しい名刺は新しい UID になる。
    assertEquals(saved.single().uid, stored[0].uid)
    assertEquals(replaced[1].uid, stored[1].uid)
    assertEquals(AnalysisStatus.Completed, repository.analysis(hash)!!.status)
  }

  @Test
  fun savedCardsKeepTheirOwnProvenanceUntilTheyAreReplaced() = runTest {
    // ADR 0017: 解析し直しても、確定して置き換えるまでは、保存済みの名刺の由来は変わらない。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    val old = AnalysisProvenance("model-old", "prompt-1", 1_000)
    val new = AnalysisProvenance("model-new", "prompt-2", 2_000)
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")), old)
    saveCards(hash, "山田 太郎")

    repository.startAnalysis(hash, again = true)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")), new)
    assertEquals(old, repository.savedCards().single().provenance)
    saveCards(hash, "山田 太郎")

    assertEquals(new, repository.savedCards().single().provenance)
  }

  @Test
  fun replacingKeepsTheUidWhenOnlyOneOldAndOneNewCardAreLeftUnmatched() = runTest {
    // ADR 0017: 新しいモデルが氏名を少し違って読んでも、対応が 1 通りに決まるなら同じ人として UID を引き継ぐ。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎"), candidate(hash, "髙橋 次郎")))
    val saved = saveCards(hash, "山田 太郎", "髙橋 次郎")
    repository.startAnalysis(hash, again = true)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎"), candidate(hash, "高橋 次郎")))

    saveCards(hash, "山田 太郎", "高橋 次郎")

    val stored = repository.cards(hash)
    assertEquals(listOf("山田 太郎", "高橋 次郎"), stored.map { it.fn.value })
    assertEquals(saved.map { it.uid }, stored.map { it.uid })
  }

  @Test
  fun replacingGivesNewUidsWhenTheMatchIsAmbiguous() = runTest {
    // 対応が決まらないときは引き継がない。別の人の連絡先を上書きしないためである。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎"), candidate(hash, "髙橋 次郎")))
    val saved = saveCards(hash, "山田 太郎", "髙橋 次郎")
    repository.startAnalysis(hash, again = true)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太朗"), candidate(hash, "高橋 次郎")))

    saveCards(hash, "山田 太朗", "高橋 次郎")

    assertTrue(repository.cards(hash).none { card -> saved.any { it.uid == card.uid } })
  }

  @Test
  fun closingTheNewReviewWithoutSavingAnyCardKeepsTheSavedCards() = runTest {
    // ADR 0016: 置き換えるのは「確認して保存した」ときだけ。該当なしや全部外して閉じたときは、保存済みの名刺を残す。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    val saved = saveCards(hash, "山田 太郎")
    repository.startAnalysis(hash, again = true)
    repository.recordReadResult(hash, emptyList())

    repository.completeReview(hash, emptyList())

    assertEquals(saved, repository.cards(hash))
    assertEquals(AnalysisStatus.Completed, repository.analysis(hash)!!.status)
    // 候補が 1 件だった名刺の `PHOTO` の条件（候補の件数）も、元のままにする。
    assertEquals(1, repository.savedCards().single().readCandidateCount)
  }

  @Test
  fun candidateCountOfTheSavedCardsChangesOnlyWhenTheNewReviewIsSaved() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    saveCards(hash, "山田 太郎")
    repository.startAnalysis(hash, again = true)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎"), candidate(hash, "Jane Doe")))

    assertEquals(1, repository.savedCards().single().readCandidateCount)
    saveCards(hash, "山田 太郎", "Jane Doe")

    assertEquals(listOf(2, 2), repository.savedCards().map { it.readCandidateCount })
  }

  @Test
  fun deletingTheLastSavedCardKeepsTheReviewThatIsWaiting() = runTest {
    // 解析し直した候補の確認が残っている間は、古い名刺をすべて消しても、名刺画像と候補を残す。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    val saved = saveCards(hash, "山田 太郎").single()
    repository.startAnalysis(hash, again = true)
    repository.recordReadResult(hash, listOf(candidate(hash, "佐藤 花子")))

    assertEquals(CardDeletionOutcome.NoCardsLeft, repository.deleteCard(hash, saved.uid))

    assertEquals(AnalysisStatus.AwaitingReview(listOf(candidate(hash, "佐藤 花子"))), repository.analysis(hash)!!.status)
    assertTrue(repository.file(repository.sourceImage(hash)!!).exists())
  }

  @Test
  fun editingACardRemembersWhichFieldsWereChangedByHand() = runTest {
    // ADR 0024
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    val saved = saveCards(hash, "山田 太郎").single()
    val revision = repository.revision.value
    val edited = Card.of(saved.uid, saved.fn, CardDetails.fromRaw(org = "株式会社サンプル商事"))

    assertTrue(repository.editCard(edited))

    assertEquals(edited, repository.card(saved.uid))
    // 連絡先との同期（ADR 0018）が、変わったことを知る。
    assertEquals(revision + 1, repository.revision.value)
    val again = (candidate(hash, "山田 太郎").confirm() as ConfirmationResult.Confirmed).card
    assertEquals(mapOf(again.uid to CardEdits(edited, setOf(CardField.Org))), repository.editsToCarryOver(hash, listOf(again)))

    // 値が変わらない編集は、何もしない。
    assertTrue(repository.editCard(edited))
    assertEquals(revision + 1, repository.revision.value)
    assertFalse(repository.editCard(Card.of(Uid.random(), saved.fn)))
  }

  @Test
  fun fieldsKeptFromAnEditStayMarkedAfterAnalyzingAgain() = runTest {
    // ADR 0024: 解析し直しても、手で直した値を残した項目は、手で直した項目として覚え続ける。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    val saved = saveCards(hash, "山田 太郎").single()
    repository.editCard(Card.of(saved.uid, saved.fn, CardDetails.fromRaw(org = "株式会社サンプル商事", title = "部長")))
    repository.startAnalysis(hash, again = true)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    val read = (candidate(hash, "山田 太郎").confirm() as ConfirmationResult.Confirmed).card
    val previous = repository.editsToCarryOver(hash, listOf(read)).getValue(read.uid).previous
    // 組織は手で直した値を残し、役職は新しい読み取り（空）に替える。
    val kept = read.withFieldsFrom(previous, setOf(CardField.Org))

    repository.completeReview(hash, listOf(kept), edited = mapOf(kept.uid to setOf(CardField.Org)))

    val stored = repository.cards(hash).single()
    assertEquals(saved.uid, stored.uid)
    assertEquals("株式会社サンプル商事", stored.details.org?.value)
    assertNull(stored.details.title)
    val next = (candidate(hash, "山田 太郎").confirm() as ConfirmationResult.Confirmed).card
    assertEquals(setOf(CardField.Org), repository.editsToCarryOver(hash, listOf(next)).getValue(next.uid).fields)
  }

  @Test
  fun analyzingAgainThatFailsKeepsTheSavedCards() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    val saved = saveCards(hash, "山田 太郎")

    repository.startAnalysis(hash, again = true)
    repository.recordFailure(hash)

    assertEquals(AnalysisStatus.Failed, repository.analysis(hash)!!.status)
    assertEquals(saved, repository.cards(hash))
    assertTrue(repository.file(repository.sourceImage(hash)!!).exists())
  }

  @Test
  fun analyzingAgainThatFailsShowsTheImageWithSavedCardsAsCompleted() = runTest {
    // 名刺は残っているので、フォルダの一覧では「未処理」に戻さない。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))
    saveCards(hash, "山田 太郎")

    repository.startAnalysis(hash, again = true)
    assertEquals(ImageProgress.Completed, repository.progress(listOf(hash))[hash])
    repository.recordFailure(hash)

    assertEquals(ImageProgress.Completed, repository.progress(listOf(hash))[hash])
    assertFalse(repository.hasPreviousResult(hash))
  }

  @Test
  fun analyzingAgainThatFailsKeepsTheCandidatesThatWereAwaitingReview() = runTest {
    // ADR 0016: 裏を足した解析が失敗しても、表だけで読んだ前の結果に戻れる。
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))

    repository.startAnalysis(hash, again = true)
    repository.recordFailure(hash)

    assertEquals(AnalysisStatus.Failed, repository.analysis(hash)!!.status)
    assertEquals(ImageProgress.Unprocessed, repository.progress(listOf(hash))[hash])
    assertTrue(repository.hasPreviousResult(hash))
    assertTrue(repository.restorePreviousResult(hash))
    assertEquals(
      AnalysisStatus.AwaitingReview(listOf(candidate(hash, "山田 太郎"))),
      repository.analysis(hash)!!.status,
    )
    assertFalse(repository.hasPreviousResult(hash))
  }

  @Test
  fun failedFirstAnalysisHasNoPreviousResultToRestore() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordFailure(hash)

    assertFalse(repository.hasPreviousResult(hash))
    assertFalse(repository.restorePreviousResult(hash))
    assertEquals(AnalysisStatus.Failed, repository.analysis(hash)!!.status)
  }

  @Test
  fun analyzingAgainDiscardsTheCandidatesThatWereAwaitingReview() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎")))

    repository.startAnalysis(hash, again = true)
    repository.recordReadResult(hash, listOf(candidate(hash, "佐藤 花子")))

    assertEquals(
      AnalysisStatus.AwaitingReview(listOf(candidate(hash, "佐藤 花子"))),
      repository.analysis(hash)!!.status,
    )
  }

  @Test
  fun readResultWithoutCandidatesIsNoCardsFound() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)

    repository.recordReadResult(hash, emptyList())

    val status = repository.analysis(hash)!!.status as AnalysisStatus.AwaitingReview
    assertTrue(status.isNoCardsFound)
  }

  @Test
  fun confirmingSomeCandidatesSavesCardsAndKeepsImage() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    val candidates = listOf(candidate(hash, "山田 太郎"), candidate(hash, "佐藤 花子"))
    repository.recordReadResult(hash, candidates)
    val card = (candidates[0].confirm() as ConfirmationResult.Confirmed).card

    val outcome = repository.completeReview(hash, listOf(card))

    assertEquals(ReviewOutcome.CardsSaved, outcome)
    assertEquals(listOf(card), repository.cards(hash))
    assertEquals(AnalysisStatus.Completed, repository.analysis(hash)!!.status)
    assertTrue(repository.file(repository.sourceImage(hash)!!).exists())
  }

  @Test
  fun rejectingAllCandidatesDeletesCopiedImage() = runTest {
    // AC17
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, listOf(candidate(hash, "山田 太郎"), candidate(hash, "佐藤 花子")))
    val file = repository.file(repository.sourceImage(hash)!!)

    val outcome = repository.completeReview(hash, emptyList())

    assertEquals(ReviewOutcome.SourceImageDiscarded, outcome)
    assertTrue(repository.cards(hash).isEmpty())
    assertNull(repository.sourceImage(hash))
    assertNull(repository.analysis(hash))
    assertFalse(file.exists())
    assertTrue(imageDirectory.list()!!.isEmpty())
  }

  @Test
  fun discardedImageCanBeImportedAgain() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.startAnalysis(hash)
    repository.recordReadResult(hash, emptyList())
    repository.completeReview(hash, emptyList())

    val reimported = repository.import(ByteArrayInputStream(IMAGE))

    assertEquals(AnalysisStatus.NotAnalyzed, reimported.status)
    assertArrayEquals(IMAGE, repository.file(repository.sourceImage(hash)!!).readBytes())
  }

  @Test
  fun transitionsOutOfOrderAreRejected() = runTest {
    val hash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage

    val readResult = runCatching { repository.recordReadResult(hash, emptyList()) }
    val review = runCatching { repository.completeReview(hash, emptyList()) }

    assertTrue(readResult.exceptionOrNull() is IllegalStateException)
    assertTrue(review.exceptionOrNull() is IllegalStateException)
    assertEquals(AnalysisStatus.NotAnalyzed, repository.analysis(hash)!!.status)
    assertTrue(repository.file(repository.sourceImage(hash)!!).exists())
  }

  @Test
  fun deletingOneOfSeveralCardsKeepsTheCopy() = runTest {
    val (hash, saved) = saveCards(IMAGE, "山田 太郎", "佐藤 花子")
    val file = repository.file(repository.sourceImage(hash)!!)

    val outcome = repository.deleteCard(hash, saved[0].uid)

    assertEquals(CardDeletionOutcome.CardsRemain, outcome)
    assertEquals(listOf(saved[1]), repository.cards(hash))
    assertEquals(AnalysisStatus.Completed, repository.analysis(hash)!!.status)
    assertArrayEquals(IMAGE, file.readBytes())
  }

  @Test
  fun deletingTheLastCardDeletesTheCopy() = runTest {
    // AC26: 名刺 0 件で複製も削除する。原本はフォルダ側にあり、このクラスは触れない。
    val (hash, saved) = saveCards(IMAGE, "山田 太郎")
    val file = repository.file(repository.sourceImage(hash)!!)

    val outcome = repository.deleteCard(hash, saved[0].uid)

    assertEquals(CardDeletionOutcome.SourceImageDiscarded, outcome)
    assertTrue(repository.cards(hash).isEmpty())
    assertNull(repository.sourceImage(hash))
    assertNull(repository.analysis(hash))
    assertFalse(file.exists())
    assertTrue(repository.savedCards().isEmpty())
  }

  @Test
  fun deletingTheLastCardDeletesSharedCopiesOfThatImageOnly() = runTest {
    // AC26・ADR 0005: 共有用の写しも複製と一緒に消し、ほかの画像の写しは残す。
    val (hash, saved) = saveCards(IMAGE, "山田 太郎")
    val (other, _) = saveCards(OTHER_IMAGE, "佐藤 花子")
    sharedDirectory.mkdirs()
    val shared = listOf("jpg", "png").map { File(sharedDirectory, "${hash.value}.$it").apply { writeBytes(IMAGE) } }
    val otherShared = File(sharedDirectory, "${other.value}.jpg").apply { writeBytes(OTHER_IMAGE) }

    repository.deleteCard(hash, saved[0].uid)

    assertTrue(shared.none { it.exists() })
    assertArrayEquals(OTHER_IMAGE, otherShared.readBytes())
  }

  @Test
  fun deletingOneOfSeveralCardsKeepsTheSharedCopy() = runTest {
    val (hash, saved) = saveCards(IMAGE, "山田 太郎", "佐藤 花子")
    sharedDirectory.mkdirs()
    val shared = File(sharedDirectory, "${hash.value}.jpg").apply { writeBytes(IMAGE) }

    repository.deleteCard(hash, saved[0].uid)

    assertArrayEquals(IMAGE, shared.readBytes())
  }

  @Test
  fun deletingACardOfAnotherImageIsRejected() = runTest {
    val (hash, _) = saveCards(IMAGE, "山田 太郎")
    val (_, other) = saveCards(OTHER_IMAGE, "佐藤 花子")

    val result = runCatching { repository.deleteCard(hash, other[0].uid) }

    assertTrue(result.exceptionOrNull() is IllegalStateException)
    assertEquals(1, repository.cards(hash).size)
    assertEquals(2, repository.savedCards().size)
  }

  @Test
  fun savedImagesListImagesWithCardsNewestFirst() = runTest {
    val (first, firstCards) = saveCards(IMAGE, "山田 太郎", "佐藤 花子")
    val (second, secondCards) = saveCards(OTHER_IMAGE, "Jane Doe")
    val pending = repository.import(ByteArrayInputStream(ByteArray(16) { it.toByte() })).sourceImage

    val images = repository.savedImages()

    assertEquals(listOf(second, first), images.map { it.image.contentHash })
    assertEquals(listOf(secondCards, firstCards), images.map { it.cards })
    assertFalse(images.any { it.image.contentHash == pending })
  }

  @Test
  fun twoSidedCardIsRecordedAndSurvivesARestart() = runTest {
    // ADR 0014: 組は表と裏の内容ハッシュで記録し、取り込む前から引ける。
    val front = ContentHash(sha256(IMAGE))
    val back = ContentHash(sha256(OTHER_IMAGE))

    repository.recordTwoSided(TwoSidedCard(front, back))
    restartProcess()

    assertEquals(back, repository.backOf(front))
    assertNull(repository.backOf(back))
    assertEquals(listOf(TwoSidedCard(front, back)), repository.twoSided(listOf(back)))
    assertEquals(listOf(TwoSidedCard(front, back)), repository.twoSided(listOf(front, back)))
    assertTrue(repository.twoSided(listOf(ContentHash(sha256(ByteArray(1))))).isEmpty())
  }

  @Test
  fun backIsCopiedUnmodifiedWithoutAnAnalysisOfItsOwn() = runTest {
    val front = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    val back = ContentHash(sha256(OTHER_IMAGE))
    repository.recordTwoSided(TwoSidedCard(front, back))
    assertNull(repository.backImage(front))

    val image = repository.importBack(front, ByteArrayInputStream(OTHER_IMAGE))

    assertEquals(back, image.contentHash)
    assertEquals(image, repository.backImage(front))
    assertArrayEquals(OTHER_IMAGE, repository.file(image).readBytes())
    assertNull(repository.analysis(back))
    assertEquals(mapOf(back to ImageProgress.Unprocessed), repository.progress(listOf(back)))
  }

  @Test
  fun backWithDifferentContentIsNotImported() = runTest {
    val front = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.recordTwoSided(TwoSidedCard(front, ContentHash(sha256(OTHER_IMAGE))))

    val result = runCatching { repository.importBack(front, ByteArrayInputStream(ByteArray(8) { 1 })) }

    assertTrue(result.exceptionOrNull() is java.io.IOException)
    assertNull(repository.backImage(front))
    assertEquals(listOf(front.value), imageDirectory.list()!!.toList())
  }

  @Test
  fun savedImageRefersToBothTheFrontAndTheBack() = runTest {
    val (front, cards) = saveTwoSidedCards("山田 太郎")

    val saved = repository.savedImages().single()

    assertEquals(front, saved.image.contentHash)
    assertEquals(ContentHash(sha256(OTHER_IMAGE)), saved.back?.contentHash)
    assertEquals(cards, saved.cards)
    assertArrayEquals(OTHER_IMAGE, repository.file(saved.back!!).readBytes())
  }

  @Test
  fun deletingTheLastCardOfATwoSidedCardDeletesBothCopiesButKeepsThePair() = runTest {
    val (front, cards) = saveTwoSidedCards("山田 太郎")
    val back = ContentHash(sha256(OTHER_IMAGE))
    val frontFile = repository.file(repository.sourceImage(front)!!)
    val backFile = repository.file(repository.sourceImage(back)!!)

    val outcome = repository.deleteCard(front, cards.single().uid)

    assertEquals(CardDeletionOutcome.SourceImageDiscarded, outcome)
    assertNull(repository.sourceImage(front))
    assertNull(repository.sourceImage(back))
    assertFalse(frontFile.exists())
    assertFalse(backFile.exists())
    // フォルダに表と裏が残っている限り、一覧で裏を隠し、もう一度 2 枚で解析できるようにする。
    assertEquals(back, repository.backOf(front))
  }

  @Test
  fun rejectingAllCandidatesOfATwoSidedCardDeletesBothCopies() = runTest {
    val front = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    val back = ContentHash(sha256(OTHER_IMAGE))
    repository.recordTwoSided(TwoSidedCard(front, back))
    repository.importBack(front, ByteArrayInputStream(OTHER_IMAGE))
    repository.startAnalysis(front)
    repository.recordReadResult(front, listOf(candidate(front, "山田 太郎")))

    assertEquals(ReviewOutcome.SourceImageDiscarded, repository.completeReview(front, emptyList()))

    assertNull(repository.sourceImage(back))
    assertTrue(imageDirectory.list()!!.isEmpty())
  }

  @Test
  fun backThatIsAlsoAnalyzedOnItsOwnIsKept() = runTest {
    val (front, cards) = saveTwoSidedCards("山田 太郎")
    val back = ContentHash(sha256(OTHER_IMAGE))
    // 同じ内容の画像を、別に片面として取り込んだ場合。
    repository.import(ByteArrayInputStream(OTHER_IMAGE))

    repository.deleteCard(front, cards.single().uid)

    assertArrayEquals(OTHER_IMAGE, repository.file(repository.sourceImage(back)!!).readBytes())
    assertEquals(AnalysisStatus.NotAnalyzed, repository.analysis(back)!!.status)
  }

  @Test
  fun mergingAReviewedCardIntoASavedCardKeepsItsUidAndBothImages() = runTest {
    // ADR 0019: 新しい名刺画像の候補を保存済みの名刺にまとめると、保存済みの UID が残り、画像は両方残る。
    val (old, saved) = saveCards(IMAGE, "山田 太郎")
    val new = repository.import(ByteArrayInputStream(OTHER_IMAGE)).sourceImage
    repository.startAnalysis(new)
    repository.recordReadResult(new, listOf(candidate(new, "山田 太郎")))
    val merged = Card.of(saved[0].uid, saved[0].fn, CardDetails.fromRaw(org = "株式会社新天地"))

    repository.completeReview(new, emptyList(), merges = listOf(merged))

    assertEquals(listOf(merged), repository.savedCards().map { it.card })
    assertEquals(listOf(merged), repository.cards(old))
    assertEquals(listOf(new), repository.mergedImages(saved[0].uid).map { it.contentHash })
    assertTrue(repository.file(repository.sourceImage(new)!!).exists())
  }

  @Test
  fun mergingTwoSavedCardsDeletesTheAbsorbedCardAndKeepsItsImage() = runTest {
    val (first, kept) = saveCards(IMAGE, "山田 太郎")
    val (second, absorbed) = saveCards(OTHER_IMAGE, "山田 太郎")
    val merged = Card.of(kept[0].uid, kept[0].fn, CardDetails.fromRaw(email = listOf("taro@example.com")))

    repository.mergeCards(merged, absorbed[0].uid)

    assertEquals(listOf(merged), repository.savedCards().map { it.card })
    assertTrue(repository.cards(second).isEmpty())
    assertEquals(listOf(second), repository.mergedImages(kept[0].uid).map { it.contentHash })
    assertTrue(repository.file(repository.sourceImage(second)!!).exists())
    assertTrue(repository.file(repository.sourceImage(first)!!).exists())
  }

  @Test
  fun deletingAMergedCardDeletesTheImagesMergedIntoIt() = runTest {
    val (first, kept) = saveCards(IMAGE, "山田 太郎")
    val (second, absorbed) = saveCards(OTHER_IMAGE, "山田 太郎")
    repository.mergeCards(kept[0], absorbed[0].uid)
    val files = listOf(first, second).map { repository.file(repository.sourceImage(it)!!) }

    repository.deleteCard(first, kept[0].uid)

    assertNull(repository.sourceImage(first))
    assertNull(repository.sourceImage(second))
    assertTrue(files.none { it.exists() })
  }

  @Test
  fun purgingAMergedImageUnlinksItAndKeepsTheCard() = runTest {
    val (_, kept) = saveCards(IMAGE, "山田 太郎")
    val (second, absorbed) = saveCards(OTHER_IMAGE, "山田 太郎")
    repository.mergeCards(kept[0], absorbed[0].uid)

    repository.purge(second)

    assertEquals(listOf(kept[0]), repository.savedCards().map { it.card })
    assertTrue(repository.mergedImages(kept[0].uid).isEmpty())
    assertNull(repository.sourceImage(second))
  }

  @Test
  fun purgingAnImageWhoseCardsShareAMergedImageDeletesItOnce() = runTest {
    // 同じ写真の 2 件の名刺が、同じ名刺画像をまとめていても、写真ごと消せる。
    val (first, saved) = saveCards(IMAGE, "山田 太郎", "佐藤 花子")
    val second = repository.import(ByteArrayInputStream(OTHER_IMAGE)).sourceImage
    repository.startAnalysis(second)
    repository.recordReadResult(second, listOf(candidate(second, "山田 太郎"), candidate(second, "佐藤 花子")))
    repository.completeReview(second, emptyList(), merges = saved)

    repository.purge(first)

    assertTrue(repository.savedCards().isEmpty())
    assertNull(repository.sourceImage(first))
    assertNull(repository.sourceImage(second))
  }

  @Test
  fun deletingOneCardReportsThatCardsRemainEvenWhenItsMergedImageIsDiscarded() = runTest {
    val (first, saved) = saveCards(IMAGE, "山田 太郎", "佐藤 花子")
    val (_, absorbed) = saveCards(OTHER_IMAGE, "山田 太郎")
    repository.mergeCards(saved[0], absorbed[0].uid)

    assertEquals(CardDeletionOutcome.CardsRemain, repository.deleteCard(first, saved[0].uid))
  }

  @Test
  fun keptSeparateOfAReanalyzedCardIsRememberedWithTheUidThatIsStored() = runTest {
    // 解析し直した名刺は前の UID を引き継ぐ。「別人」の組も、その UID で覚える。
    val (first, old) = saveCards(IMAGE, "山田 太郎")
    val (_, other) = saveCards(OTHER_IMAGE, "山田 太郎")
    repository.startAnalysis(first, again = true)
    val candidate = candidate(first, "山田 太郎")
    repository.recordReadResult(first, listOf(candidate))
    val card = (candidate.confirm() as ConfirmationResult.Confirmed).card

    repository.completeReview(first, listOf(card), keptSeparate = listOf(card.uid to other[0].uid))

    assertEquals(setOf(setOf(old[0].uid, other[0].uid)), repository.keptSeparate())
  }

  @Test
  fun reanalyzedCandidateIsNotMatchedAgainstACardKeptSeparateFromThePreviousCard() = runTest {
    val (first, old) = saveCards(IMAGE, "山田 太郎")
    val (_, other) = saveCards(OTHER_IMAGE, "山田 太郎")
    val finder = DuplicateFinder(repository)
    assertEquals(other[0].uid, finder.matches(first, listOf(candidate(first, "山田 太郎"))).getValue(0).card.uid)

    repository.keepSeparate(old[0].uid, other[0].uid)

    assertTrue(finder.matches(first, listOf(candidate(first, "山田 太郎"))).isEmpty())
  }

  @Test
  fun reanalysisThatMergesIntoOneCardKeepsTheImagesTheReplacedCardHadMerged() = runTest {
    // 解析し直した結果をほかの名刺にまとめても、置き換わる名刺がまとめていた写真は残す。
    val third = ByteArray(1024) { (it * 7 % 239).toByte() }
    val (first, replaced) = saveCards(IMAGE, "山田 太郎")
    val (second, absorbed) = saveCards(OTHER_IMAGE, "山田 太郎")
    repository.mergeCards(replaced[0], absorbed[0].uid)
    val (_, target) = saveCards(third, "山田 太郎")
    repository.startAnalysis(first, again = true)
    repository.recordReadResult(first, listOf(candidate(first, "山田 太郎")))

    repository.completeReview(first, emptyList(), merges = target)

    assertEquals(listOf(target[0].uid), repository.savedCards().map { it.card.uid })
    assertEquals(setOf(first, second), repository.mergedImages(target[0].uid).mapTo(HashSet()) { it.contentHash })
  }

  @Test
  fun cardKeepsTheTimeItWasFirstSavedThroughReanalysis() = runTest {
    val (hash, saved) = saveCards(IMAGE, "山田 太郎")
    clock = 2_000L
    repository.startAnalysis(hash, again = true)
    val candidate = candidate(hash, "山田 太郎")
    repository.recordReadResult(hash, listOf(candidate, candidate(hash, "佐藤 花子")))
    val again = listOf("山田 太郎", "佐藤 花子").map { (candidate(hash, it).confirm() as ConfirmationResult.Confirmed).card }

    repository.completeReview(hash, again)

    val registered = repository.savedCards().associate { it.card.fn.value to it.registeredAtMillis }
    assertEquals(mapOf("山田 太郎" to 1_000L, "佐藤 花子" to 2_000L), registered)
    assertEquals(1_000L, repository.registeredAt(hash).getValue(saved[0].uid))
  }

  @Test
  fun mergedCardKeepsTheEarlierTimeOfTheTwo() = runTest {
    val (_, absorbed) = saveCards(IMAGE, "山田 太郎")
    clock = 2_000L
    val (_, kept) = saveCards(OTHER_IMAGE, "山田 太郎")

    repository.mergeCards(kept[0], absorbed[0].uid)

    assertEquals(1_000L, repository.savedCards().single().registeredAtMillis)
  }

  @Test
  fun keptSeparatePairsSurviveARestart() = runTest {
    val (_, a) = saveCards(IMAGE, "山田 太郎")
    val (_, b) = saveCards(OTHER_IMAGE, "山田 太郎")

    repository.keepSeparate(b[0].uid, a[0].uid)
    repository.keepSeparate(a[0].uid, b[0].uid)
    restartProcess()

    assertEquals(setOf(setOf(a[0].uid, b[0].uid)), repository.keptSeparate())
  }

  /** [IMAGE] を表、[OTHER_IMAGE] を裏とする両面の名刺を取り込み、[names] の候補をすべて確定して保存する。 */
  private suspend fun saveTwoSidedCards(vararg names: String): Pair<ContentHash, List<Card>> {
    repository.recordTwoSided(TwoSidedCard(ContentHash(sha256(IMAGE)), ContentHash(sha256(OTHER_IMAGE))))
    val front = repository.import(ByteArrayInputStream(IMAGE)).sourceImage
    repository.importBack(front, ByteArrayInputStream(OTHER_IMAGE))
    repository.startAnalysis(front)
    val candidates = names.map { candidate(front, it) }
    repository.recordReadResult(front, candidates)
    val cards = candidates.map { (it.confirm() as ConfirmationResult.Confirmed).card }
    repository.completeReview(front, cards)
    return front to cards
  }

  /** [bytes] を取り込み、[names] の候補をすべて確定して保存する。 */
  private suspend fun saveCards(bytes: ByteArray, vararg names: String): Pair<ContentHash, List<Card>> {
    val hash = repository.import(ByteArrayInputStream(bytes)).sourceImage
    repository.startAnalysis(hash)
    val candidates = names.map { candidate(hash, it) }
    repository.recordReadResult(hash, candidates)
    val cards = candidates.map { (it.confirm() as ConfirmationResult.Confirmed).card }
    repository.completeReview(hash, cards)
    return hash to cards
  }

  /** データベースを閉じて開き直す。プロセスが落ちて再起動したときと同じ経路を通る。 */
  private fun restartProcess() {
    openDatabases.forEach { it.close() }
    openDatabases.clear()
    repository = openRepository()
  }

  private fun openRepository(): CardRepository {
    val database = YosugaDatabase.build(context, DATABASE)
    openDatabases += database
    return CardRepository(
      database,
      SourceImageFiles(imageDirectory),
      SharedImageFiles(sharedDirectory),
      Dispatchers.Unconfined,
      now = { clock },
    )
  }

  private fun candidate(hash: ContentHash, fn: String) = Candidate.fromRaw(hash, fn = fn)

  private companion object {
    const val DATABASE = "card-repository-test.db"
    val IMAGE = ByteArray(4096) { (it * 31 % 251).toByte() }
    val OTHER_IMAGE = ByteArray(2048) { (it * 17 % 241).toByte() }

    fun sha256(bytes: ByteArray): String =
      MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
  }
}
