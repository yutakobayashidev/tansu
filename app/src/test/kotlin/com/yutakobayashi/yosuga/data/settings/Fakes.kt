package com.yutakobayashi.yosuga.data.settings

class InMemoryByoSettingsStore(var stored: StoredByoSettings? = null) : ByoSettingsStore {
  override fun read(): StoredByoSettings? = stored

  override fun write(settings: StoredByoSettings) {
    stored = settings
  }

  override fun clearApiKey() {
    stored = stored?.copy(encryptedApiKey = null)
  }
}

/**
 * 平文を含まない値へ可逆に変換する偽の暗号。`brokenKey` が真なら二度と復号できず、
 * `temporarilyUnavailable` が真なら一時的に復号できない。
 */
class FakeSecretCipher(var brokenKey: Boolean = false, var temporarilyUnavailable: Boolean = false) : SecretCipher {
  override fun encrypt(plaintext: String): String = "enc:" + plaintext.reversed()

  override fun decrypt(ciphertext: String): String {
    if (brokenKey) throw UndecryptableSecretException()
    check(!temporarilyUnavailable) { "keystore busy" }
    require(ciphertext.startsWith("enc:"))
    return ciphertext.removePrefix("enc:").reversed()
  }
}
