package com.yutakobayashi.yosuga.data.analysis

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.data.folder.FakeDocument
import com.yutakobayashi.yosuga.data.folder.FakeFolderAccess
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.data.folder.InMemoryFolderStore
import com.yutakobayashi.yosuga.domain.AnalysisStatus
import com.yutakobayashi.yosuga.testing.AnalysisFixture
import com.yutakobayashi.yosuga.testing.FakeAnalysisClient
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** WorkManager の仕事 1 つぶんの解析が、送り直してよいときだけ送り直すことを確かめる（ADR 0023）。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackgroundAnalysisTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private val access = FakeFolderAccess()
  private val progress = RecordingProgress()
  private val markers = StartedWorkMarkers(context.getSharedPreferences("background-analysis-test", Context.MODE_PRIVATE))

  private lateinit var database: YosugaDatabase
  private lateinit var cards: CardRepository
  private lateinit var folders: FolderRepository

  @Before
  fun setUp() {
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    context.getSharedPreferences("background-analysis-test", Context.MODE_PRIVATE).edit().clear().commit()
    database = YosugaDatabase.build(context, DATABASE)
    cards =
      CardRepository(
        database,
        SourceImageFiles(imageDirectory),
        SharedImageFiles(File(context.cacheDir, "exports/images")),
        Dispatchers.IO,
      )
    folders = FolderRepository(InMemoryFolderStore(), access, database, cards, Dispatchers.IO)
    access.documents += FakeDocument.of(TREE, NAME, 1, pngBytes(40, 25))
    runBlocking { folders.select(TREE) }
  }

  @After
  fun tearDown() {
    database.close()
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
  }

  private fun analysis(client: AnalysisClient) =
    BackgroundAnalysis(
      AnalysisStep(folders, AnalysisRunner(cards, { client }, ioDispatcher = Dispatchers.IO)),
      progress,
      markers,
    )

  private fun failing(failure: AnalysisFailure) = AnalysisClient { AnalysisClientResult.Failed(failure) }

  private suspend fun status() = cards.analysis(checkNotNull(folders.contentHash(DOCUMENT)))?.status

  @Test
  fun readingFinishesTheWorkAndClearsItsMarker() = runBlocking {
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.JapaneseSingle)

    val result = analysis(client).run(WORK, DOCUMENT, AnalysisMode.New, attempt = 0)

    assertEquals(BackgroundAnalysisResult.Done, result)
    assertEquals(listOf(DOCUMENT), progress.started)
    assertEquals(listOf(DOCUMENT to AnalysisStep.Outcome.Read), progress.finished)
    // 印が残っていなければ、同じ識別子でもう一度始められる。
    assertTrue(markers.begin(WORK))
  }

  @Test
  fun workThatWasInterruptedIsNotSentAgain() = runBlocking {
    // 前の実行が、解析を始めたあとにプロセスごと終わった。リクエストを送ったかもしれない。
    assertTrue(markers.begin(WORK))
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.JapaneseSingle)

    val result = analysis(client).run(WORK, DOCUMENT, AnalysisMode.Retry, attempt = 1)

    assertEquals(BackgroundAnalysisResult.Failed, result)
    assertEquals(0, client.callCount)
    assertEquals(
      listOf(DOCUMENT to AnalysisStep.Outcome.Failed(QueuedAnalysisFailure.Interrupted)),
      progress.finished,
    )
    assertTrue(progress.started.isEmpty())
    // 利用者がやり直せば、同じ仕事の印には邪魔されない。
    assertTrue(markers.begin(WORK))
  }

  @Test
  fun requestThatWasNotSentWaitsAndRunsAgain() = runBlocking {
    // 相手に何も届いていない。失敗として終えず、つながったらもう一度動かす。
    val result = analysis(failing(AnalysisFailure.NotSent)).run(WORK, DOCUMENT, AnalysisMode.New, attempt = 0)

    assertEquals(BackgroundAnalysisResult.RetryWhenConnected, result)
    assertTrue(progress.finished.isEmpty())
    assertEquals(listOf(DOCUMENT), progress.deferred)
    assertEquals(AnalysisStatus.NotAnalyzed, status())

    // 連続撮影の仕事（まだ解析していない画像だけを解析する）でも、次の実行で解析できる。
    val client = FakeAnalysisClient().enqueue(AnalysisFixture.JapaneseSingle)
    assertEquals(BackgroundAnalysisResult.Done, analysis(client).run(WORK, DOCUMENT, AnalysisMode.New, attempt = 1))
    assertEquals(1, client.callCount)
  }

  @Test
  fun requestThatCannotBeSentAfterSeveralAttemptsFails() = runBlocking {
    val last = BackgroundAnalysis.MAX_NOT_SENT_ATTEMPTS - 1

    val result = analysis(failing(AnalysisFailure.NotSent)).run(WORK, DOCUMENT, AnalysisMode.New, attempt = last)

    assertEquals(BackgroundAnalysisResult.Failed, result)
    assertEquals(
      listOf(DOCUMENT to AnalysisStep.Outcome.Failed(QueuedAnalysisFailure.Analysis(AnalysisFailure.NotSent))),
      progress.finished,
    )
    assertNull(progress.halted)
  }

  @Test
  fun responseThatWasLostIsNotSentAgain() = runBlocking {
    // リクエストは届いている。相手が処理したかは分からないので、自動では送り直さない。
    val result = analysis(failing(AnalysisFailure.Network)).run(WORK, DOCUMENT, AnalysisMode.New, attempt = 0)

    assertEquals(BackgroundAnalysisResult.Failed, result)
    assertEquals(AnalysisStatus.Failed, status())
    assertNull(progress.halted)
  }

  @Test
  fun failureThatTheNextImageWouldRepeatHaltsTheQueue() = runBlocking {
    val result = analysis(failing(AnalysisFailure.UsageLimitReached)).run(WORK, DOCUMENT, AnalysisMode.New, attempt = 0)

    assertEquals(BackgroundAnalysisResult.Failed, result)
    assertEquals(QueuedAnalysisFailure.Analysis(AnalysisFailure.UsageLimitReached), progress.halted)
    assertFalse(progress.finished.isEmpty())
  }

  private class RecordingProgress : AnalysisProgress {
    val started = mutableListOf<String>()
    val finished = mutableListOf<Pair<String, AnalysisStep.Outcome>>()
    val deferred = mutableListOf<String>()
    var halted: QueuedAnalysisFailure? = null

    override fun started(documentUri: String) {
      started += documentUri
    }

    override fun finished(documentUri: String, outcome: AnalysisStep.Outcome) {
      finished += documentUri to outcome
    }

    override fun deferred(documentUri: String) {
      deferred += documentUri
    }

    override fun halt(failure: QueuedAnalysisFailure) {
      halted = failure
    }
  }

  private companion object {
    const val DATABASE = "background-analysis-test.db"
    const val TREE = "content://provider/tree/cards"
    const val NAME = "a.png"
    const val DOCUMENT = "$TREE/document/$NAME"
    const val WORK = "work-1"
  }
}
