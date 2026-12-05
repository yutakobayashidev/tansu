package com.yutakobayashi.yosuga.data.auth

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** `yosuga.siwc=true` のビルドだけで走る。 */
@RunWith(RobolectricTestRunner::class)
class FlaggedAuthMethodsTest {
  private val registry =
    buildAuthMethodRegistry(ByoAuthMethod({ null }, MutableStateFlow(false)), ApplicationProvider.getApplicationContext())

  @Test
  fun `BYO に続けて SIWC を登録する`() {
    assertEquals(listOf("byo", "siwc"), registry.methods.map { it.id })
  }

  @Test
  fun `サインインしていなければ SIWC は解析に使えない`() = runTest {
    val siwc = registry["siwc"]!!

    assertFalse(siwc.isReady.value)
    assertNull(siwc.analysisClient())
  }
}
