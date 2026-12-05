package com.yutakobayashi.yosuga.siwc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SiwcCredentialStoreTest {
  @Test
  fun `JSON に詰めて戻せる`() {
    assertEquals(STATE, roundTrip(STATE))
  }

  @Test
  fun `トークンが無い状態も戻せる`() {
    val state = STATE.withRegistration(REGISTRATION.copy(tokens = null, idToken = null))
    assertEquals(state, roundTrip(state))
  }

  @Test
  fun `省略できる値が無くても戻せる`() {
    val state =
      SiwcStoredState(
        hostId = HOST_ID,
        registrations = listOf(SiwcCredentials("oaiapp_test", SiwcTokens("a", null, 42L, null))),
      )
    assertEquals(state, roundTrip(state))
    assertEquals(SiwcStoredState(hostId = HOST_ID), roundTrip(SiwcStoredState(hostId = HOST_ID)))
  }

  @Test
  fun `複数の登録を client_id ごとに分けて戻せる`() {
    val other =
      SiwcCredentials("oaiapp_other", tokens = null, account = ACCOUNT.copy(subject = "user-subject-2", email = null))
    val state = STATE.withRegistration(other)
    assertEquals(listOf(REGISTRATION, other), roundTrip(state)!!.registrations)
    assertEquals(REGISTRATION, roundTrip(state)!!.selected)
  }

  @Test
  fun `登録を 1 件だけ置いていた以前の形式も読み、その登録を選択中にする`() {
    val decoded =
      SharedPreferencesSiwcCredentialStore.decode(
        """{"client_id":"oaiapp_test","access_token":"a","expires_at":42,""" +
          """"issuer":"https://auth.openai.com","subject":"user-subject-1","email":"test-user@example.invalid",""" +
          """"id_token":"id-token"}"""
      )!!
    assertNull(decoded.hostId)
    assertEquals(SiwcCredentials("oaiapp_test", SiwcTokens("a", null, 42L, null), ACCOUNT, "id-token"), decoded.selected)
  }

  @Test
  fun `アカウントを保存する前の形式も読める`() {
    val decoded = SharedPreferencesSiwcCredentialStore.decode("""{"client_id":"oaiapp_test","access_token":"a","expires_at":42}""")
    assertEquals(SiwcCredentials("oaiapp_test", SiwcTokens("a", null, 42L, null)), decoded!!.selected)
  }

  @Test
  fun `toString に client_id・端末の識別子・ID トークンを出さない`() {
    val text = STATE.toString()
    assertFalse(text.contains("oaiapp_test"))
    assertFalse(text.contains(HOST_ID))
    assertFalse(text.contains("id-token"))
    assertFalse(text.contains(ACCOUNT.subject))
  }

  private fun roundTrip(state: SiwcStoredState) =
    SharedPreferencesSiwcCredentialStore.decode(SharedPreferencesSiwcCredentialStore.encode(state))

  private companion object {
    const val HOST_ID = "urn:uuid:00000000-0000-4000-8000-000000000001"
    val ACCOUNT = SiwcAccount("https://auth.openai.com", "user-subject-1", "test-user@example.invalid")
    val REGISTRATION = SiwcCredentials("oaiapp_test", SiwcTokens("a", "r", 42L, "openid"), ACCOUNT, "id-token")
    val STATE = SiwcStoredState(HOST_ID, listOf(REGISTRATION), selectedClientId = "oaiapp_test")
  }
}
