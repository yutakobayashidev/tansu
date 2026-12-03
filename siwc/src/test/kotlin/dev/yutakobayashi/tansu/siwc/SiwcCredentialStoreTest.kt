package dev.yutakobayashi.tansu.siwc

import org.junit.Assert.assertEquals
import org.junit.Test

class SiwcCredentialStoreTest {
  @Test
  fun `JSON に詰めて戻せる`() {
    val credentials = SiwcCredentials("oaiapp_test", SiwcTokens("a", "r", 42L, "openid"))
    assertEquals(credentials, roundTrip(credentials))
  }

  @Test
  fun `トークンが無い状態も戻せる`() {
    val credentials = SiwcCredentials("oaiapp_test", tokens = null)
    assertEquals(credentials, roundTrip(credentials))
  }

  @Test
  fun `省略できる値が無くても戻せる`() {
    val credentials = SiwcCredentials("oaiapp_test", SiwcTokens("a", null, 42L, null))
    assertEquals(credentials, roundTrip(credentials))
  }

  private fun roundTrip(credentials: SiwcCredentials) =
    SharedPreferencesSiwcCredentialStore.decode(SharedPreferencesSiwcCredentialStore.encode(credentials))
}
