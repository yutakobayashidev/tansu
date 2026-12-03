package dev.yutakobayashi.tansu.data.auth

import org.junit.Assert.assertEquals
import org.junit.Test

/** `tansu.siwc=true` のビルドだけで走る。 */
class FlaggedAuthMethodsTest {
  @Test
  fun `BYO に続けて SIWC を登録する`() {
    assertEquals(listOf("byo", "siwc"), buildAuthMethodRegistry(ByoAuthMethod({ null })).methods.map { it.id })
  }
}
