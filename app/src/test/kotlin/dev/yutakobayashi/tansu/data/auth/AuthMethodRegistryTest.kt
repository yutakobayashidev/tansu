package dev.yutakobayashi.tansu.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AuthMethodRegistryTest {
  private val byo = ByoAuthMethod({ null })

  @Test
  fun `BYO を最初に登録する`() {
    assertEquals(byo, buildAuthMethodRegistry(byo).methods.first())
  }

  @Test
  fun `同じ識別子は二重に登録できない`() {
    val registry = AuthMethodRegistry().apply { register(byo) }

    assertThrows(IllegalArgumentException::class.java) { registry.register(ByoAuthMethod({ null })) }
  }
}
