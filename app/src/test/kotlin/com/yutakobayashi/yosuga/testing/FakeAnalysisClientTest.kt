package com.yutakobayashi.yosuga.testing

import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.data.analysis.AnalysisImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class FakeAnalysisClientTest {
  private val image = AnalysisImage(byteArrayOf(9), "image/jpeg")

  @Test
  fun returnsQueuedResultsInOrderAndRecordsCalls() = runTest {
    val client = FakeAnalysisClient().enqueue(AnalysisFailure.Authentication).enqueue(AnalysisFixture.ThreePeople)

    assertEquals(AnalysisClientResult.Failed(AnalysisFailure.Authentication), client.analyze(listOf(image)))
    assertEquals(AnalysisFixture.ThreePeople.result, client.analyze(listOf(image)))
    assertEquals(2, client.callCount)
    assertEquals(FakeAnalysisClient.Call(listOf(image)), client.calls.first())
  }

  @Test
  fun unexpectedCallFailsTheTestButIsCounted() = runTest {
    val client = FakeAnalysisClient()

    assertThrows(AssertionError::class.java) { kotlinx.coroutines.runBlocking { client.analyze(listOf(image)) } }
    assertEquals(1, client.callCount)
  }

  @Test
  fun pendingResponseWaitsUntilCompleted() = runTest {
    val result = CompletableDeferred<AnalysisClientResult>()
    val started = CompletableDeferred<Unit>()
    val client = FakeAnalysisClient().enqueuePending(result, started)

    val call = async { client.analyze(listOf(image)) }
    started.await()
    assertFalse(call.isCompleted)

    result.complete(AnalysisFixture.NoCard.result)
    assertEquals(AnalysisClientResult.Read(emptyList()), call.await())
  }
}
