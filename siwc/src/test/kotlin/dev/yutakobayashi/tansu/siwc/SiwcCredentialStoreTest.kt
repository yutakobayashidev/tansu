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

  @Test
  fun `検証済みのアカウントと ID トークンも戻せる`() {
    val account = SiwcAccount("https://auth.openai.com", "user-subject-1", "test-user@example.invalid", "id-token")
    val credentials = SiwcCredentials("oaiapp_test", SiwcTokens("a", "r", 42L, "openid"), account)
    assertEquals(credentials, roundTrip(credentials))
    assertEquals(credentials.copy(tokens = null), roundTrip(credentials.copy(tokens = null)))
    assertEquals(credentials.copy(account = account.copy(email = null)), roundTrip(credentials.copy(account = account.copy(email = null))))
  }

  @Test
  fun `アカウントを保存する前の形式も読める`() {
    val decoded = SharedPreferencesSiwcCredentialStore.decode("""{"client_id":"oaiapp_test","access_token":"a","expires_at":42}""")
    assertEquals(SiwcCredentials("oaiapp_test", SiwcTokens("a", null, 42L, null), account = null), decoded)
  }

  private fun roundTrip(credentials: SiwcCredentials) =
    SharedPreferencesSiwcCredentialStore.decode(SharedPreferencesSiwcCredentialStore.encode(credentials))
}
