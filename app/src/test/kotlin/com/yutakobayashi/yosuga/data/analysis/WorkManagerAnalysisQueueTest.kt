package com.yutakobayashi.yosuga.data.analysis

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 列が WorkManager に入れる仕事を確かめる（ADR 0023）。
 *
 * テスト用の WorkManager は、通信の条件を満たしたと伝えるまで仕事を動かさない。ここでは仕事を動かさず、
 * 入れ方（条件・重ね方・取り消し）だけを見る。仕事の中身は [BackgroundAnalysisTest] で確かめる。
 */
@RunWith(RobolectricTestRunner::class)
class WorkManagerAnalysisQueueTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private lateinit var workManager: WorkManager
  private lateinit var queue: WorkManagerAnalysisQueue

  @Before
  fun setUp() {
    val configuration = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
    WorkManagerTestInitHelper.initializeTestWorkManager(context, configuration)
    workManager = WorkManager.getInstance(context)
    queue = WorkManagerAnalysisQueue(workManager, scope)
  }

  @After
  fun tearDown() {
    runBlocking { scope.coroutineContext.job.cancelAndJoin() }
    workManager.cancelAllWork().result.get()
  }

  private fun unfinished(): List<WorkInfo> =
    workManager.getWorkInfosByTag(WorkManagerAnalysisQueue.TAG).get().filterNot { it.state.isFinished }

  @Test
  fun enqueuedImageIsPendingAtOnceAndWaitsForTheNetwork() {
    queue.enqueue(A, AnalysisMode.New)

    // 画面は、入れた直後に「解析中」を出す。WorkManager の一覧が届くのを待たない。
    assertEquals(setOf(A), queue.pending.value)
    val work = unfinished().single()
    assertEquals(NetworkType.CONNECTED, work.constraints.requiredNetworkType)
    assertEquals(WorkInfo.State.ENQUEUED, work.state)
  }

  @Test
  fun sameImageWaitingIsNotAddedAgainUnlessAStrongerAnalysisIsAsked() {
    queue.enqueue(A, AnalysisMode.Retry)
    queue.enqueue(A, AnalysisMode.New)
    queue.enqueue(A, AnalysisMode.Retry)
    val first = unfinished().single()

    // 裏を足したとき（ADR 0016）。待っている仕事を、解析し直す仕事に入れ替える。
    queue.enqueue(A, AnalysisMode.Again)

    val replaced = unfinished().single()
    assertEquals(setOf(A), queue.pending.value)
    assertEquals(true, first.id != replaced.id)
  }

  @Test
  fun cancellingRemovesEveryWaitingImage() = runBlocking {
    queue.enqueue(A, AnalysisMode.Retry)
    queue.enqueue(B, AnalysisMode.Retry)

    queue.cancelWaiting()

    assertEquals(emptySet<String>(), queue.pending.value)
    withContext(Dispatchers.Default) {
      withTimeout(5_000) { workManager.getWorkInfosByTagFlow(WorkManagerAnalysisQueue.TAG).first { infos -> infos.all { it.state.isFinished } } }
    }
    assertEquals(emptyList<WorkInfo>(), unfinished())
  }

  @Test
  fun haltingRemovesTheWaitingImagesAndRemembersWhy() {
    queue.enqueue(A, AnalysisMode.Retry)
    queue.enqueue(B, AnalysisMode.Retry)
    val failure = QueuedAnalysisFailure.Analysis(AnalysisFailure.UsageLimitReached)
    queue.started(A)
    queue.finished(A, AnalysisStep.Outcome.Failed(failure))

    queue.halt(failure)

    assertEquals(failure, queue.halted.value)
    assertEquals(mapOf(A to failure), queue.failures.value)
    assertEquals(emptySet<String>(), queue.pending.value)

    // 次に入れると、止めた理由は消える。
    queue.enqueue(B, AnalysisMode.Retry)
    assertNull(queue.halted.value)
  }

  private companion object {
    const val A = "content://provider/tree/cards/document/a.png"
    const val B = "content://provider/tree/cards/document/b.png"
  }
}
