package dev.yutakobayashi.tansu.data.analysis

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.yutakobayashi.tansu.data.auth.ByoAuthMethod
import dev.yutakobayashi.tansu.data.card.CardRepository
import dev.yutakobayashi.tansu.data.card.SharedImageFiles
import dev.yutakobayashi.tansu.data.card.SourceImageFiles
import dev.yutakobayashi.tansu.data.card.TansuDatabase
import dev.yutakobayashi.tansu.data.qr.QrCode
import dev.yutakobayashi.tansu.data.qr.QrCodeScanner
import dev.yutakobayashi.tansu.data.settings.AnalysisCredentials
import dev.yutakobayashi.tansu.domain.AnalysisStatus
import dev.yutakobayashi.tansu.domain.Candidate
import dev.yutakobayashi.tansu.domain.CardField
import dev.yutakobayashi.tansu.domain.ContentHash
import dev.yutakobayashi.tansu.testing.AnalysisFixture
import dev.yutakobayashi.tansu.testing.FakeAnalysisClient
import dev.yutakobayashi.tansu.testing.chatCompletionBody
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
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

  private lateinit var database: TansuDatabase
  private lateinit var repository: CardRepository
  private var credentials: AnalysisCredentials? = null

  @Before
  fun setUp() {
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    server.start()
    database = TansuDatabase.build(context, DATABASE)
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

  private fun runner(client: AnalysisClient, qrCodeScanner: QrCodeScanner = QrCodeScanner.NONE) =
    AnalysisRunner(repository, { credentials?.let { client } }, qrCodeScanner = qrCodeScanner, ioDispatcher = Dispatchers.IO)

  private suspend fun importImage(): ContentHash = repository.import(ByteArrayInputStream(IMAGE)).sourceImage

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
    val recording = AnalysisClient { image ->
      sent = image
      ChatCompletionsAnalysisClient().analyze(credentials!!, image)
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
    // 保存するのは重ねた後の値。QR の印はレビューの間だけ使い、保存しない。
    val stored = (repository.analysis(hash)!!.status as AnalysisStatus.AwaitingReview).candidates.single()
    assertEquals(candidate.details, stored.details)
    assertEquals(emptySet<Any>(), stored.qrValues)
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

  private companion object {
    const val DATABASE = "analysis-runner-test.db"
    val IMAGE = pngBytes(40, 25)

    const val CARD_JSON =
      """{"cards":[{"fn":"山田 太郎","fn_alt":null,"n":null,"org":null,"org_alt":null,"org_unit":null,"title":null,"tel":[],""" +
        """"tel_cell":[],"fax":[],"email":[],""" +
        """"adr":null,"url":[],"social":[],"note":" "}]}"""
  }
}
