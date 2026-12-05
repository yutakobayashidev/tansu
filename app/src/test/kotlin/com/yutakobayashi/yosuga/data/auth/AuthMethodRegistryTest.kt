package com.yutakobayashi.yosuga.data.auth

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AuthMethodRegistryTest {
  private val byo = ByoAuthMethod({ null }, MutableStateFlow(false))

  @Test
  fun `BYO を最初に登録する`() {
    assertEquals(byo, buildAuthMethodRegistry(byo, ApplicationProvider.getApplicationContext()).methods.first())
  }

  @Test
  fun `同じ識別子は二重に登録できない`() {
    val registry = AuthMethodRegistry().apply { register(byo) }

    assertThrows(IllegalArgumentException::class.java) { registry.register(ByoAuthMethod({ null }, MutableStateFlow(false))) }
  }
}
