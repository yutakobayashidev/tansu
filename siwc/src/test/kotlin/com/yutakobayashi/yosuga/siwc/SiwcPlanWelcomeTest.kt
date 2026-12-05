package com.yutakobayashi.yosuga.siwc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiwcPlanWelcomeTest {
  private class InMemoryStore(var dismissed: Boolean = false) : SiwcPlanWelcomeStore {
    var writes = 0

    override fun isDismissed(): Boolean = dismissed

    override fun markDismissed() {
      writes += 1
      dismissed = true
    }
  }

  @Test
  fun `閉じるまでは未表示として扱い、閉じたら保存する`() {
    val store = InMemoryStore()
    val welcome = SiwcPlanWelcome(store)

    assertFalse(welcome.isDismissed.value)
    welcome.dismiss()

    assertTrue(welcome.isDismissed.value)
    assertTrue(store.dismissed)
  }

  @Test
  fun `保存済みなら最初から閉じた扱いにし、閉じ直しても書き込まない`() {
    val store = InMemoryStore(dismissed = true)
    val welcome = SiwcPlanWelcome(store)

    assertTrue(welcome.isDismissed.value)
    welcome.dismiss()

    assertEquals(0, store.writes)
  }
}
