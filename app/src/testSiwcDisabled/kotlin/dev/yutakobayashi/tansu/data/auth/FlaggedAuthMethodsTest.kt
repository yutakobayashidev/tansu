package dev.yutakobayashi.tansu.data.auth

import org.junit.Assert.assertEquals
import org.junit.Test

/** `tansu.siwc` が無効なビルドだけで走る。 */
class FlaggedAuthMethodsTest {
  @Test
  fun `BYO だけを登録する`() {
    assertEquals(listOf("byo"), buildAuthMethodRegistry(ByoAuthMethod({ null })).methods.map { it.id })
  }
}
