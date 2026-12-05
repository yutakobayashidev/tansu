package com.yutakobayashi.yosuga.data.analysis

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.yutakobayashi.yosuga.data.auth.ByoAuthMethod
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.SharedImageFiles
import com.yutakobayashi.yosuga.data.card.SourceImageFiles
import com.yutakobayashi.yosuga.data.card.YosugaDatabase
import com.yutakobayashi.yosuga.data.folder.FakeDocument
import com.yutakobayashi.yosuga.data.folder.FakeFolderAccess
import com.yutakobayashi.yosuga.data.folder.FolderRepository
import com.yutakobayashi.yosuga.data.folder.InMemoryFolderStore
import com.yutakobayashi.yosuga.testing.AnalysisFixture
import com.yutakobayashi.yosuga.testing.MockAnalysisServer
import com.yutakobayashi.yosuga.testing.chatCompletionBody
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** 列が止まる条件と、待っている画像を外す操作を、実際の DB・解析クライアント・MockWebServer で確かめる。 */
@RunWith(RobolectricTestRunner::class)
// 画像を縮小して送るので、Robolectric の本物の描画が要る。
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SequentialAnalysisQueueTest {
  @get:Rule val api = MockAnalysisServer()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val imageDirectory = File(context.filesDir, "source-images")
  private val access = FakeFolderAccess()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private lateinit var database: YosugaDatabase
  private lateinit var queue: SequentialAnalysisQueue

  @Before
  fun setUp() {
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
    database = YosugaDatabase.build(context, DATABASE)
    val cards =
      CardRepository(
        database,
        SourceImageFiles(imageDirectory),
        SharedImageFiles(File(context.cacheDir, "exports/images")),
        Dispatchers.IO,
      )
    val folders = FolderRepository(InMemoryFolderStore(), access, database, cards, Dispatchers.IO)
    // 内容が同じ画像は 1 回しか送らないので、1 枚ずつ大きさを変える。
    DOCUMENTS.forEachIndexed { index, name -> access.documents += FakeDocument.of(TREE, name, 1, pngBytes(40 + index, 25)) }
    runBlocking { folders.select(TREE) }
    val runner =
      AnalysisRunner(cards, ByoAuthMethod({ api.credentials }, MutableStateFlow(true)), ioDispatcher = Dispatchers.IO)
    queue = SequentialAnalysisQueue(folders, runner, scope)
  }

  @After
  fun tearDown() {
    runBlocking { scope.coroutineContext.job.cancelAndJoin() }
    database.close()
    context.deleteDatabase(DATABASE)
    imageDirectory.deleteRecursively()
  }

  @Test
  fun failureThatTheNextImageWouldRepeatStopsTheQueueWithoutSendingTheRest() = runBlocking {
    // 認証の失敗は、画像を替えても直らない。残りを送って失敗させない。
    api.enqueueStatus(401)

    URIS.forEach { queue.enqueue(it, AnalysisMode.Retry) }
    awaitIdle()

    assertEquals(1, api.requestCount)
    assertEquals(QueuedAnalysisFailure.Analysis(AnalysisFailure.Authentication), queue.halted.value)
    assertEquals(setOf(URIS[0]), queue.failures.value.keys)
  }

  @Test
  fun failureOfOneImageDoesNotStopTheQueue() = runBlocking {
    // 応答の形が違う失敗は、その 1 枚の理由である。次の画像は解析する。
    api.enqueueCompletion("not json")
    api.enqueue(AnalysisFixture.JapaneseSingle)
    api.enqueue(AnalysisFixture.JapaneseSingle)

    URIS.forEach { queue.enqueue(it, AnalysisMode.Retry) }
    awaitIdle()

    assertEquals(3, api.requestCount)
    assertNull(queue.halted.value)
    assertEquals(setOf(URIS[0]), queue.failures.value.keys)
  }

  @Test
  fun enqueueingAgainClearsTheReasonTheQueueStopped() = runBlocking {
    api.enqueueStatus(401)
    URIS.forEach { queue.enqueue(it, AnalysisMode.Retry) }
    awaitIdle()
    api.enqueue(AnalysisFixture.JapaneseSingle)

    queue.enqueue(URIS[1], AnalysisMode.Retry)
    assertNull(queue.halted.value)
    awaitIdle()

    assertEquals(2, api.requestCount)
  }

  @Test
  fun cancellingRemovesTheImagesThatHaveNotStartedAndFinishesTheOneInFlight() = runBlocking {
    api.enqueue(
      MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(chatCompletionBody(AnalysisFixture.JapaneseSingle.content))
        .setBodyDelay(500, TimeUnit.MILLISECONDS)
    )
    URIS.forEach { queue.enqueue(it, AnalysisMode.Retry) }
    // 1 枚目の要求が届いてから外す。
    api.takeRequest()

    queue.cancelWaiting()

    assertEquals(setOf(URIS[0]), queue.pending.value)
    awaitIdle()
    assertEquals(1, api.requestCount)
    assertNull(queue.halted.value)
    assertEquals(emptySet<String>(), queue.failures.value.keys)
  }

  private suspend fun awaitIdle() =
    withContext(Dispatchers.Default) { withTimeout(10_000) { queue.pending.first { it.isEmpty() } } }

  private companion object {
    const val DATABASE = "sequential-analysis-queue-test.db"
    const val TREE = "content://provider/tree/cards"
    val DOCUMENTS = listOf("a.png", "b.png", "c.png")
    val URIS = DOCUMENTS.map { "$TREE/document/$it" }
  }
}
