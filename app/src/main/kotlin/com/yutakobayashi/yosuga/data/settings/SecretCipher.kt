package com.yutakobayashi.yosuga.data.settings

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 秘密の文字列を、保存してよい形式へ暗号化・復号する。 */
interface SecretCipher {
  fun encrypt(plaintext: String): String

  /**
   * 復号する。
   *
   * 暗号文を二度と復号できないとき（鍵が失われた・暗号文が壊れている）は [UndecryptableSecretException] を投げる。
   * ほかの例外は一時的な失敗（鍵の保管先を一時的に使えないなど）で、あとで復号できることがある。
   */
  fun decrypt(ciphertext: String): String
}

/** 暗号文を二度と復号できない。鍵が失われたか、暗号文が壊れている。 */
class UndecryptableSecretException(cause: Throwable? = null) : Exception(cause)

/**
 * Android Keystore に置いた AES-256 鍵で、AES-GCM により暗号化する。
 *
 * 鍵素材は Keystore の外へ出ない。保存形式は `v1:<IV>:<暗号文>`（各 Base64）。
 */
class KeystoreSecretCipher(private val alias: String = DEFAULT_ALIAS) : SecretCipher {

  override fun encrypt(plaintext: String): String {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, secretKey())
    val body = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
    val encoder = Base64.getEncoder()
    return listOf(VERSION, encoder.encodeToString(cipher.iv), encoder.encodeToString(body))
      .joinToString(SEPARATOR)
  }

  override fun decrypt(ciphertext: String): String {
    val parts = ciphertext.split(SEPARATOR)
    if (parts.size != 3 || parts[0] != VERSION) throw UndecryptableSecretException()
    val (iv, body) =
      try {
        val decoder = Base64.getDecoder()
        decoder.decode(parts[1]) to decoder.decode(parts[2])
      } catch (e: IllegalArgumentException) {
        throw UndecryptableSecretException(e)
      }
    return try {
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
      String(cipher.doFinal(body), Charsets.UTF_8)
    } catch (e: AEADBadTagException) {
      // 鍵が作り直された（端末の初期化やバックアップ復元など）か、暗号文が壊れている。
      throw UndecryptableSecretException(e)
    } catch (e: KeyPermanentlyInvalidatedException) {
      throw UndecryptableSecretException(e)
    }
  }

  private fun secretKey(): SecretKey {
    val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    (keyStore.getKey(alias, null) as? SecretKey)?.let {
      return it
    }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
    generator.init(
      KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(KEY_BITS)
        .build()
    )
    return generator.generateKey()
  }

  private companion object {
    const val DEFAULT_ALIAS = "yosuga.byo.api_key"
    const val KEYSTORE = "AndroidKeyStore"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val VERSION = "v1"
    const val SEPARATOR = ":"
    const val TAG_BITS = 128
    const val KEY_BITS = 256
  }
}
