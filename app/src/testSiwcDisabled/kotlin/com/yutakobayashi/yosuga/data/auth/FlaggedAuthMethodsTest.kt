package com.yutakobayashi.yosuga.data.auth

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** `yosuga.siwc` が無効なビルドだけで走る。 */
@RunWith(RobolectricTestRunner::class)
class FlaggedAuthMethodsTest {
  @Test
  fun `BYO だけを登録する`() {
    val registry = buildAuthMethodRegistry(ByoAuthMethod({ null }, MutableStateFlow(false)), ApplicationProvider.getApplicationContext())

    assertEquals(listOf("byo"), registry.methods.map { it.id })
  }
}
