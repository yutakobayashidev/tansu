package dev.yutakobayashi.tansu.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AuthMethodRegistryTest {
  @Test
  fun `BYO を最初に登録する`() {
    assertEquals(ByoAuthMethod, buildAuthMethodRegistry().methods.first())
  }

  @Test
  fun `同じ識別子は二重に登録できない`() {
    val registry = AuthMethodRegistry().apply { register(ByoAuthMethod) }

    assertThrows(IllegalArgumentException::class.java) { registry.register(ByoAuthMethod) }
  }
}
