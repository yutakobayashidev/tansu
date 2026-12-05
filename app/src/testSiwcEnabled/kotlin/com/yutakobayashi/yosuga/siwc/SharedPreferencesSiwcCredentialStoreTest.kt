package com.yutakobayashi.yosuga.siwc

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 資格情報を読めないとき、二度と読めない値だけを消すことを確かめる。 */
@RunWith(RobolectricTestRunner::class)
class SharedPreferencesSiwcCredentialStoreTest {
  private val preferences =
    ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("siwc-store-test", Context.MODE_PRIVATE)
  private val cipher = FakeCipher()
  private val store = SharedPreferencesSiwcCredentialStore(preferences, cipher)
  private val state = SiwcStoredState(hostId = "urn:uuid:00000000-0000-4000-8000-000000000001")

  @Before
  fun setUp() {
    preferences.edit().clear().commit()
    store.write(state)
  }

  @Test
  fun `一時的に復号できないときは値を残し、読めないことを例外で伝える`() {
    cipher.failure = IllegalStateException("keystore busy")

    assertThrows(SiwcStoreUnavailableException::class.java) { store.read() }

    cipher.failure = null
    assertEquals(state, store.read())
  }

  @Test
  fun `二度と復号できない値は消す`() {
    cipher.failure = SiwcUndecryptableException()

    assertNull(store.read())

    cipher.failure = null
    assertNull(store.read())
  }

  private class FakeCipher : SiwcCipher {
    var failure: Exception? = null

    override fun encrypt(plaintext: String): String = "enc:$plaintext"

    override fun decrypt(ciphertext: String): String {
      failure?.let { throw it }
      return ciphertext.removePrefix("enc:")
    }
  }
}
