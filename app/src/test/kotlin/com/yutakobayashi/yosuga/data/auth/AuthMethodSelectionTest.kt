package com.yutakobayashi.yosuga.data.auth

import com.yutakobayashi.yosuga.data.analysis.AnalysisClient
import com.yutakobayashi.yosuga.data.analysis.AnalysisClientResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthMethodSelectionTest {
  private class InMemoryStore(var stored: String? = null) : AuthMethodSelectionStore {
    override fun read(): String? = stored

    override fun write(id: String) {
      stored = id
    }
  }

  /** [ready] のときだけ、識別子ごとに区別できる解析クライアントを返す。 */
  private class FakeMethod(override val id: String, ready: Boolean) : AuthMethod {
    val ready = MutableStateFlow(ready)
    override val isReady: StateFlow<Boolean> = this.ready
    val client = AnalysisClient { AnalysisClientResult.Read(emptyList()) }

    override suspend fun analysisClient(): AnalysisClient? = client.takeIf { ready.value }
  }

  private val byo = FakeMethod("byo", ready = true)
  private val siwc = FakeMethod("siwc", ready = false)
  private val registry = AuthMethodRegistry().apply {
    register(byo)
    register(siwc)
  }

  private fun TestScope.selection(store: AuthMethodSelectionStore) =
    AuthMethodSelection(registry, store, backgroundScope)

  private fun test(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { block() }

  @Test
  fun `選んでいなければ最初に登録した方式を使う`() = test {
    val selection = selection(InMemoryStore())

    assertEquals("byo", selection.selectedId.value)
    assertTrue(selection.isReady.value)
  }

  @Test
  fun `このビルドに無い方式が保存されていれば最初に登録した方式を使う`() = test {
    assertEquals("byo", selection(InMemoryStore("removed")).selectedId.value)
  }

  @Test
  fun `選んだ方式を保存し、その方式の状態だけを見る`() = test {
    val store = InMemoryStore()
    val selection = selection(store)

    selection.select("siwc")

    assertEquals("siwc", store.stored)
    assertEquals("siwc", selection(store).selectedId.value)
    // BYO は設定済みでも、選んだ SIWC が使えないので解析できない。
    assertFalse(selection.isReady.value)
    assertNull(selection.analysisClient())

    siwc.ready.value = true
    assertTrue(selection.isReady.value)
    assertSame(siwc.client, selection.analysisClient())
  }

  @Test
  fun `BYO に戻せば SIWC が使えても BYO を使う`() = test {
    siwc.ready.value = true
    val selection = selection(InMemoryStore("siwc"))

    selection.select("byo")

    assertSame(byo.client, selection.analysisClient())
    byo.ready.value = false
    assertFalse(selection.isReady.value)
  }

  @Test
  fun `このビルドに無い方式は選べない`() = test {
    val selection = selection(InMemoryStore())

    assertThrows(IllegalArgumentException::class.java) { selection.select("removed") }
  }
}
