package dev.yutakobayashi.tansu.siwc

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.Json

/**
 * 保存する SIWC の資格情報。
 *
 * [tokens] が `null` で [clientId] だけが残っているのは、更新に失敗して再サインインを待っている状態である。
 */
data class SiwcCredentials(
  /** コールバックで返った発行済みの client_id（`oaiapp_...`）。`dynamic_agent_client` は入れない。 */
  val clientId: String,
  val tokens: SiwcTokens?,
  /** 検証済みの ID トークンから取ったアカウント。ID トークンを検証する前に保存した資格情報では `null`。 */
  val account: SiwcAccount? = null,
) {
  override fun toString(): String = "SiwcCredentials(clientId=***, tokens=$tokens, account=$account)"
}

/**
 * サインインで検証した ID トークンのアカウント。
 *
 * 再サインインでは [subject] が一致するかを確かめてから資格情報を置き換える。
 * [idToken] は次回のサインインで `id_token_hint` に渡すために残す。期限が切れていても識別には使える。
 */
data class SiwcAccount(
  val issuer: String,
  /** ID トークンの `sub`。アカウントの識別子。 */
  val subject: String,
  /** 表示用。ID トークンに無ければ `null`。 */
  val email: String?,
  val idToken: String,
) {
  override fun toString(): String = "SiwcAccount(issuer=$issuer, subject=***, email=***, idToken=***)"
}

data class SiwcTokens(
  val accessToken: String,
  val refreshToken: String?,
  /** アクセストークンの期限（UNIX 時刻、ミリ秒）。 */
  val expiresAtMillis: Long,
  val scope: String?,
) {
  override fun toString(): String =
    "SiwcTokens(accessToken=***, refreshToken=${if (refreshToken == null) "null" else "***"}, " +
      "expiresAtMillis=$expiresAtMillis, scope=$scope)"
}

/** [SiwcCredentials] の保存先。実装は平文を残さない。 */
interface SiwcCredentialStore {
  /** 保存が無い、または読めない（鍵が失われた）なら `null`。読めない値は消す。 */
  fun read(): SiwcCredentials?

  fun write(credentials: SiwcCredentials)

  fun clear()
}

/** 秘密の文字列を、保存してよい形式へ暗号化・復号する。 */
interface SiwcCipher {
  fun encrypt(plaintext: String): String

  /** 復号できない場合は例外を投げる。 */
  fun decrypt(ciphertext: String): String
}

/**
 * 資格情報を JSON にまとめ、[SiwcCipher] で暗号化した 1 つの値として SharedPreferences に置く。
 */
class SharedPreferencesSiwcCredentialStore(
  private val preferences: SharedPreferences,
  private val cipher: SiwcCipher,
) : SiwcCredentialStore {

  override fun read(): SiwcCredentials? {
    val encrypted = preferences.getString(KEY_ENCRYPTED, null) ?: return null
    val decoded = runCatching { decode(cipher.decrypt(encrypted)) }.getOrNull()
    if (decoded == null) {
      // 鍵が失われた（端末の初期化やバックアップ復元など）暗号文は二度と復号できない。
      clear()
    }
    return decoded
  }

  override fun write(credentials: SiwcCredentials) {
    val encrypted = cipher.encrypt(encode(credentials))
    preferences.edit(commit = true) { putString(KEY_ENCRYPTED, encrypted) }
  }

  override fun clear() {
    preferences.edit(commit = true) { remove(KEY_ENCRYPTED) }
  }

  companion object {
    const val FILE_NAME = "siwc_credentials"
    private const val KEY_ENCRYPTED = "credentials_encrypted"

    internal fun encode(credentials: SiwcCredentials): String =
      buildJsonObject {
          put("client_id", credentials.clientId)
          credentials.tokens?.let { tokens ->
            put("access_token", tokens.accessToken)
            tokens.refreshToken?.let { put("refresh_token", it) }
            put("expires_at", tokens.expiresAtMillis)
            tokens.scope?.let { put("scope", it) }
          }
          credentials.account?.let { account ->
            put("issuer", account.issuer)
            put("subject", account.subject)
            account.email?.let { put("email", it) }
            put("id_token", account.idToken)
          }
        }
        .toString()

    internal fun decode(text: String): SiwcCredentials? {
      val obj = Json.parseToJsonElement(text) as? JsonObject ?: return null
      fun string(key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull
      val clientId = string("client_id") ?: return null
      val accessToken = string("access_token")
      val expiresAt = (obj["expires_at"] as? JsonPrimitive)?.longOrNull
      val tokens =
        if (accessToken != null && expiresAt != null) {
          SiwcTokens(accessToken, string("refresh_token"), expiresAt, string("scope"))
        } else {
          null
        }
      val issuer = string("issuer")
      val subject = string("subject")
      val idToken = string("id_token")
      val account =
        if (issuer != null && subject != null && idToken != null) {
          SiwcAccount(issuer, subject, string("email"), idToken)
        } else {
          null
        }
      return SiwcCredentials(clientId, tokens, account)
    }
  }
}

/**
 * Android Keystore に置いた AES-256 鍵で、AES-GCM により暗号化する。
 *
 * 鍵素材は Keystore の外へ出ない。保存形式は `v1:<IV>:<暗号文>`（各 Base64）。
 * BYO の API キーとは別の鍵（alias）を使い、サインアウトや再サインインが BYO に影響しないようにする。
 */
class KeystoreSiwcCipher(private val alias: String = DEFAULT_ALIAS) : SiwcCipher {

  override fun encrypt(plaintext: String): String {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, secretKey())
    val body = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
    val encoder = Base64.getEncoder()
    return listOf(VERSION, encoder.encodeToString(cipher.iv), encoder.encodeToString(body)).joinToString(SEPARATOR)
  }

  override fun decrypt(ciphertext: String): String {
    val parts = ciphertext.split(SEPARATOR)
    require(parts.size == 3 && parts[0] == VERSION) { "Unsupported ciphertext format" }
    val decoder = Base64.getDecoder()
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, decoder.decode(parts[1])))
    return String(cipher.doFinal(decoder.decode(parts[2])), Charsets.UTF_8)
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
    const val DEFAULT_ALIAS = "tansu.siwc.credentials"
    const val KEYSTORE = "AndroidKeyStore"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val VERSION = "v1"
    const val SEPARATOR = ":"
    const val TAG_BITS = 128
    const val KEY_BITS = 256
  }
}
