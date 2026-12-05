package com.yutakobayashi.yosuga.siwc

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundNetworkTest {
  @Test
  fun returnsAtOnceWhenTheNetworkIsAvailable() = runTest {
    assertTrue(awaitNetwork(isAvailable = { true }))
    assertEquals(0, currentTime)
  }

  @Test
  fun waitsUntilTheNetworkComesBack() = runTest {
    // アプリを前面に戻した直後は、まだ通信を止められている。
    var checks = 0

    assertTrue(awaitNetwork(isAvailable = { ++checks > 5 }, pollMillis = 100))

    assertEquals(500, currentTime)
  }

  @Test
  fun givesUpAfterTheTimeoutSoTheSignInCanReportTheFailure() = runTest {
    assertFalse(awaitNetwork(isAvailable = { false }, timeoutMillis = 1_000, pollMillis = 100))

    assertEquals(1_000, currentTime)
  }
}
