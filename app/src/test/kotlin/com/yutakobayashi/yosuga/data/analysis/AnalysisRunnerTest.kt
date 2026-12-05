package com.yutakobayashi.yosuga.data.analysis

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.auth.ByoAuthMethod
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.data.qr.QrCode
import com.yutakobayashi.yosuga.data.qr.QrCodeScanner
import com.yutakobayashi.yosuga.data.settings.AnalysisCredentials
import com.yutakobayashi.yosuga.domain.AnalysisProvenance
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.TwoSidedCard
import com.yutakobayashi.yosuga.testing.AnalysisFixture
import com.yutakobayashi.yosuga.testing.FakeAnalysisClient
import com.yutakobayashi.yosuga.testing.chatCompletionBody
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalysisRunnerTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private val server = MockWebServer()

  private lateinit var database: YosugaDatabase
  private lateinit var repository: CardRepository
  private var credentials: AnalysisCredentials? = null

  @Before
  fun setUp() {
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    server.start()
    database = YosugaDatabase.build(context, DATABASE)
    repository = CardRepository(
      database,
      SourceImageFiles(imageDirectory),
      SharedImageFiles(File(context.cacheDir, "exports/images")),
      Dispatchers.IO,
    )
    credentials = AnalysisCredentials(server.url("/v1").toString().trimEnd('/'), "model-a", "sk-secret")
  }

  @After
  fun tearDown() {
    server.shutdown()
    database.close()
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
  }

  private fun runner() = AnalysisRunner(repository, ByoAuthMethod({ credentials }, MutableStateFlow(true)), ioDispatcher = Dispatchers.IO)

  @Test
  fun readResultRecordsWhichModelAndPromptReadIt() = runTest {
    // ADR 0017: どのモデルと指示で、いつ読んだかを残し、確定した名刺に写す。
    val hash = importImage()
    val fake = FakeAnalysisClient().enqueue(AnalysisFixture.JapaneseSingle)
    val client = AnalysisClient.of("model-x") { images -> fake.analyze(images) }
    val runner = AnalysisRunner(repository, { client }, ioDispatcher = Dispatchers.IO, clock = { 1_800_000_000_000L })

    val result = runner.run(hash) as AnalysisRunResult.Read
    repository.completeReview(
      hash,
      result.candidates.map { (it.confirm() as ConfirmationResult.Confirmed).card },
    )

    assertEquals(
      AnalysisProvenance("model-x", CardReading.VERSION, 1_800_000_000_000L),
      repository.savedCards().single().provenance,
    )
  }

  @Test
  fun promptVersionIsStableAndShort() {
    assertEquals(12, CardReading.VERSION.length)
    assertEquals(CardReading.VERSION, CardReading.VERSION)
  }

  private fun runner(client: AnalysisClient, qrCodeScanner: QrCodeScanner = QrCodeScanner.NONE) =
    AnalysisRunner(repository, { credentials?.let { client } }, qrCodeScanner = qrCodeScanner, ioDispatcher = Dispatchers.IO)

  private suspend fun importImage(): ContentHash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage

  /** 両面の名刺として表と裏の組を記録し、表と裏を取り込んで、表の内容ハッシュを返す。 */
  private suspend fun importTwoSided(): ContentHash {
    val front = importImage()
    val back = ContentHash(sha256(BACK))
    repository.recordTwoSided(TwoSidedCard(front, back))
    repository.importBack(front, ByteArrayInputStream(BACK))
    return front
  }

  @Test
  fun unauthorizedFailsWithNoCardsAndRetrySendsExactlyOneMoreRequest() = runTest {
    // AC7
    val hash = importImage()
    val runner = runner()
    server.enqueue(MockResponse().setResponseCode(401))

    val failed = runner.run(hash)

    assertEquals(AnalysisRunResult.Failed(AnalysisFailure.Authentication), failed)
    assertEquals(AnalysisStatus.Failed, repository.analysis(hash)!!.status)
    assertTrue(repository.cards(hash).isEmpty())
    assertEquals(1, server.requestCount)

    server.enqueue(MockResponse().setResponseCode(401))
    val retried = runner.run(hash)

    assertEquals(AnalysisRunResult.Failed(AnalysisFailure.Authentication), retried)
    assertEquals(AnalysisStatus.Failed, repository.analysis(hash)!!.status)
    assertTrue(repository.cards(hash).isEmpty())
    assertEquals(2, server.requestCount)
  }

  @Test
  fun retryAfterFailureRecordsTheReadResult() = runTest {
    val hash = importImage()
    val runner = runner()
    server.enqueue(MockResponse().setResponseCode(429))
    server.enqueue(MockResponse().setBody(chatCompletionBody(CARD_JSON)))

    assertEquals(AnalysisRunResult.Failed(AnalysisFailure.RateLimited), runner.run(hash))
    assertEquals(1, server.requestCount)

    val result = runner.run(hash)

    val expected = listOf(Candidate.fromRaw(hash, "山田 太郎"))
    assertEquals(AnalysisRunResult.Read(expected), result)
    assertEquals(AnalysisStatus.AwaitingReview(expected), repository.analysis(hash)!!.status)
    assertEquals(2, server.requestCount)
  }

  @Test
  fun sendsTheStoredImageBytesUnmodified() = runTest {
    val hash = importImage()
    server.enqueue(MockResponse().setBody(chatCompletionBody("""{"cards":[]}""")))
    var sent: AnalysisImage? = null
    val recording = AnalysisClient { images ->
      sent = images.single()
      ChatCompletionsAnalysisClient().analyze(credentials!!, images)
    }

    val result = runner(recording).run(hash)

    assertEquals(AnalysisRunResult.Read(emptyList()), result)
    assertArrayEquals(IMAGE, sent!!.bytes)
    assertEquals("image/png", sent?.mimeType)
  }

  @Test
  fun threePeopleBecomeThreeCandidatesFromOneCall() = runTest {
    val hash = importImage()
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.ThreePeople)

    val result = runner(client).run(hash) as AnalysisRunResult.Read

    assertEquals(1, client.callCount)
    assertEquals(3, result.candidates.size)
    assertEquals(AnalysisStatus.AwaitingReview(result.candidates), repository.analysis(hash)!!.status)
  }

  @Test
  fun notConfiguredSendsNothingAndKeepsTheStatus() = runTest {
    val hash = importImage()
    credentials = null

    assertEquals(AnalysisRunResult.NotConfigured, runner().run(hash))
    assertEquals(AnalysisStatus.NotAnalyzed, repository.analysis(hash)!!.status)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun requestThatWasNotSentLeavesTheAnalysisNotAnalyzed() = runTest {
    // ADR 0023: 相手に何も届いていないので、失敗した解析として残さない。列があとで送り直せる。
    val hash = importImage()
    val client = AnalysisClient { AnalysisClientResult.Failed(AnalysisFailure.NotSent) }

    assertEquals(AnalysisRunResult.Failed(AnalysisFailure.NotSent), runner(client).run(hash))

    assertEquals(AnalysisStatus.NotAnalyzed, repository.analysis(hash)!!.status)
  }

  @Test
  fun requestThatWasNotSentWhileAnalyzingAgainFailsLikeAnyOtherFailure() = runTest {
    // 前の読み取り結果がある。`未解析` には戻さず、利用者がやり直すか前の結果に戻る（ADR 0016）。
    val hash = importImage()
    runner(FakeAnalysisClient().enqueue(AnalysisFixture.JapaneseSingle)).run(hash)
    val client = AnalysisClient { AnalysisClientResult.Failed(AnalysisFailure.NotSent) }

    runner(client).run(hash, again = true)

    assertEquals(AnalysisStatus.Failed, repository.analysis(hash)!!.status)
    assertTrue(repository.hasPreviousResult(hash))
  }

  @Test
  fun nameThatIsNotSplitIntoComponentsIsNotKeptAsTheStructuredName() = runTest {
    // `N` は `姓;名;…` の形で受け取る。氏名をそのまま返されたら使わない。連絡先の「姓」に氏名の全体が入るため。
    val hash = importImage()
    val unsplit = AnalysisFixture.JapaneseSingle.content.replace("\"山田;太郎;;;\"", "\"山田 太郎\"")
    check(unsplit != AnalysisFixture.JapaneseSingle.content)
    val client = AnalysisClient { AnalysisClientResult.Read(CardReading.parseCards(unsplit)!!) }

    val result = runner(client).run(hash) as AnalysisRunResult.Read

    assertEquals(null, result.candidates.single().details.n)
    assertEquals("山田 太郎", result.candidates.single().fn?.value)
  }

  @Test
  fun unreadableImageFailsWithoutSendingARequest() = runTest {
    val hash = repository.import(ByteArrayInputStream("not an image".toByteArray())).sourceImage

    assertEquals(AnalysisRunResult.Failed(AnalysisFailure.UnreadableImage), runner().run(hash))
    assertEquals(AnalysisStatus.Failed, repository.analysis(hash)!!.status)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun cancellationLeavesTheAnalysisFailedInsteadOfAnalyzing() = runTest {
    val hash = importImage()
    val started = CompletableDeferred<Unit>()
    val hanging = AnalysisClient { _ ->
      started.complete(Unit)
      awaitCancellation()
    }

    val job = launch(Dispatchers.Default) { runner(hanging).run(hash) }
    started.await()
    job.cancelAndJoin()

    assertEquals(AnalysisStatus.Failed, repository.analysis(hash)!!.status)
  }

  @Test
  fun qrCodeIsReadOnDeviceBeforeSendingAndOverlaysTheCandidate() = runTest {
    val hash = importImage()
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.AlternateScriptName)
    var scannedBeforeSending: Boolean? = null
    val scanner = QrCodeScanner { image ->
      scannedBeforeSending = client.callCount == 0
      assertArrayEquals(IMAGE, image)
      listOf(QrCode.Contact("MECARD:N:検証,花子;TEL:090-0000-0000;EMAIL:hanako@example.com;;"))
    }

    val result = runner(client, scanner).run(hash) as AnalysisRunResult.Read

    assertEquals(true, scannedBeforeSending)
    assertEquals(1, client.callCount)
    val candidate = result.candidates.single()
    assertEquals(listOf("090-0000-0000"), candidate.details.tel.map { it.value })
    assertEquals(listOf("hanako@example.com"), candidate.details.email.map { it.value })
    assertTrue(candidate.isFromQr(CardField.Email, candidate.details.email.single()))
    // 重ねた後の値と一緒に、QR の印も保存する。確認待ちの候補を開き直しても印が出る（ADR 0013）。
    val stored = (repository.analysis(hash)!!.status as AnalysisStatus.AwaitingReview).candidates.single()
    assertEquals(candidate, stored)
  }

  @Test
  fun qrScanFailureContinuesTheAnalysisWithoutQr() = runTest {
    val hash = importImage()
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.AlternateScriptName)
    val unavailable = QrCodeScanner { throw IllegalStateException("Google Play services unavailable") }

    val result = runner(client, unavailable).run(hash) as AnalysisRunResult.Read

    assertEquals(1, client.callCount)
    assertEquals(listOf("hanako.kensho@example.jp"), result.candidates.single().details.email.map { it.value })
    assertEquals(emptySet<Any>(), result.candidates.single().qrValues)
    assertTrue(repository.analysis(hash)!!.status is AnalysisStatus.AwaitingReview)
  }

  @Test
  fun onePageSendsOneImageAsBefore() = runTest {
    val hash = importImage()
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.JapaneseSingle)

    runner(client).run(hash)

    assertEquals(1, client.callCount)
    assertArrayEquals(IMAGE, client.calls.single().images.single().bytes)
  }

  @Test
  fun twoSidedCardSendsTheFrontAndBackInOneCall() = runTest {
    // ADR 0014: 表と裏を 1 回の要求で送り、解析と候補は表に結び付ける。
    val front = importTwoSided()
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.JapaneseSingle)

    val result = runner(client).run(front) as AnalysisRunResult.Read

    assertEquals(1, client.callCount)
    val sent = client.calls.single().images
    assertEquals(2, sent.size)
    assertArrayEquals(IMAGE, sent[0].bytes)
    assertArrayEquals(BACK, sent[1].bytes)
    assertEquals(front, result.candidates.single().sourceImage)
    assertTrue(repository.analysis(front)!!.status is AnalysisStatus.AwaitingReview)
    assertEquals(null, repository.analysis(ContentHash(sha256(BACK))))
  }

  @Test
  fun twoSidedCardPutsBothImagesInOneChatCompletionsRequest() = runTest {
    val front = importTwoSided()
    server.enqueue(MockResponse().setBody(chatCompletionBody(CARD_JSON)))

    runner().run(front)

    assertEquals(1, server.requestCount)
    val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    val messages = body["messages"]!!.jsonArray
    assertEquals(CardReading.instructions(2), messages.first().jsonObject["content"]!!.jsonPrimitive.content)
    val urls =
      messages.last().jsonObject["content"]!!.jsonArray.map { it.jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content }
    assertEquals(listOf(IMAGE, BACK).map { "data:image/png;base64," + Base64.getEncoder().encodeToString(it) }, urls)
  }

  @Test
  fun qrCodesAreReadFromBothTheFrontAndTheBack() = runTest {
    val front = importTwoSided()
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.AlternateScriptName)
    val scanned = mutableListOf<ByteArray>()
    val scanner = QrCodeScanner { image ->
      scanned += image
      if (image.contentEquals(BACK)) listOf(QrCode.Url("https://example.com/back")) else emptyList()
    }

    val result = runner(client, scanner).run(front) as AnalysisRunResult.Read

    assertEquals(2, scanned.size)
    assertArrayEquals(IMAGE, scanned[0])
    assertArrayEquals(BACK, scanned[1])
    assertTrue("https://example.com/back" in result.candidates.single().details.url.map { it.value })
  }

  private companion object {
    const val DATABASE = "analysis-runner-test.db"
    val IMAGE = pngBytes(40, 25)
    val BACK = pngBytes(41, 25)

    fun sha256(bytes: ByteArray): String =
      java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    const val CARD_JSON =
      """{"cards":[{"fn":"山田 太郎","fn_alt":null,"n":null,"org":null,"org_alt":null,"org_unit":null,"title":null,"tel":[],""" +
        """"tel_cell":[],"fax":[],"email":[],""" +
        """"adr":null,"url":[],"social":[],"note":" "}]}"""
  }
}
