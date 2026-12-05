package com.yutakobayashi.yosuga.siwc

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 保存する SIWC の状態。端末（このインストール）の識別子と、発行済みの client_id ごとの登録を持つ。
 *
 * 公式の手順に合わせて登録は client_id と検証済みの `sub` ごとに分けて持つが、yosuga が使うのは
 * [selected] の 1 件だけで、別の登録へ切り替える手段は用意していない。
 */
data class SiwcStoredState(
  /**
   * `ext_agent_host_id`。最初のサインインの前に 1 回だけ作り、サインアウトしても消さない。
   * 端末の識別子を保存する前の形式から読んだ場合だけ `null` になる。
   */
  val hostId: String?,
  val registrations: List<SiwcCredentials> = emptyList(),
  /** サインインと解析に使う登録の client_id。 */
  val selectedClientId: String? = null,
  /**
   * 同意画面でプランの利用を断った（`access_denied`）。トークンが無くても、再起動後に
   * サインアウトではなく「プランを使わない」状態を出すために残す。サインインの成功とサインアウトで戻す。
   */
  val planUsageDeclined: Boolean = false,
) {
  val selected: SiwcCredentials?
    get() = registrations.firstOrNull { it.clientId == selectedClientId }

  /** [registration] と同じ client_id の登録を置き換える。無ければ末尾に加える。 */
  fun withRegistration(registration: SiwcCredentials): SiwcStoredState {
    val index = registrations.indexOfFirst { it.clientId == registration.clientId }
    val updated =
      if (index < 0) registrations + registration
      else registrations.toMutableList().also { it[index] = registration }
    return copy(registrations = updated)
  }

  override fun toString(): String =
    "SiwcStoredState(hostId=${if (hostId == null) "null" else "***"}, registrations=$registrations, " +
      "selectedClientId=${if (selectedClientId == null) "null" else "***"}, planUsageDeclined=$planUsageDeclined)"
}

/**
 * 発行済みの client_id 1 つ分の登録と、その資格情報。
 *
 * [tokens] が `null` のときは、[idToken] が残っていれば更新に失敗して再サインインを待っている状態、
 * [idToken] も無ければサインアウトした状態である。どちらの場合も client_id とアカウントは次のサインインに使う。
 */
data class SiwcCredentials(
  /** コールバックで返った発行済みの client_id（`oaiapp_...`）。`dynamic_agent_client` は入れない。 */
  val clientId: String,
  val tokens: SiwcTokens?,
  /** 検証済みの ID トークンから取ったアカウント。ID トークンを検証する前に保存した資格情報では `null`。 */
  val account: SiwcAccount? = null,
  /**
   * 直近のサインインで検証した ID トークン。次回のサインインで `id_token_hint` に渡す。
   * 期限が切れていても識別には使える。サインアウトで消す。
   */
  val idToken: String? = null,
) {
  override fun toString(): String =
    "SiwcCredentials(clientId=***, tokens=$tokens, account=$account, " +
      "idToken=${if (idToken == null) "null" else "***"})"
}

/**
 * サインインで検証した ID トークンのアカウント。
 *
 * 再サインインでは [subject] が一致するかを確かめてから資格情報を置き換える。
 */
data class SiwcAccount(
  val issuer: String,
  /** ID トークンの `sub`。アカウントの識別子。 */
  val subject: String,
  /** 表示と `login_hint` に使う。ID トークンに無ければ `null`。 */
  val email: String?,
) {
  override fun toString(): String = "SiwcAccount(issuer=$issuer, subject=***, email=***)"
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

/** [SiwcStoredState] の保存先。実装は平文を残さない。 */
interface SiwcCredentialStore {
  /**
   * 保存が無い、または二度と読めない（鍵が失われた・値が壊れている）なら `null`。二度と読めない値は消す。
   *
   * 一時的に読めないだけ（鍵の保管先を今は使えないなど）のときは [SiwcStoreUnavailableException] を投げ、
   * 値は消さない。あとで読めることがある。
   */
  fun read(): SiwcStoredState?

  fun write(state: SiwcStoredState)

  fun clear()
}

/** 保存した資格情報を、今は読めない。値は残っていて、あとで読めることがある。 */
class SiwcStoreUnavailableException(cause: Throwable? = null) : Exception(cause)

/** 暗号文を二度と復号できない。鍵が失われたか、暗号文が壊れている。 */
class SiwcUndecryptableException(cause: Throwable? = null) : Exception(cause)

/** 秘密の文字列を、保存してよい形式へ暗号化・復号する。 */
interface SiwcCipher {
  fun encrypt(plaintext: String): String

  /**
   * 復号する。二度と復号できないときは [SiwcUndecryptableException] を投げる。
   * ほかの例外は一時的な失敗で、あとで復号できることがある。
   */
  fun decrypt(ciphertext: String): String
}

/**
 * 状態を JSON にまとめ、[SiwcCipher] で暗号化した 1 つの値として SharedPreferences に置く。
 *
 * 鍵が失われて読めなくなったら、端末の識別子ごと消す。鍵は端末の外へ出ないので、
 * 読めない値はほかの端末から持ち込まれたものとみなし、識別子も作り直してよい。
 * 鍵の保管先を一時的に使えないだけのときは消さない。サインインし直させないためである。
 */
class SharedPreferencesSiwcCredentialStore(
  private val preferences: SharedPreferences,
  private val cipher: SiwcCipher,
) : SiwcCredentialStore {

  override fun read(): SiwcStoredState? {
    val encrypted = preferences.getString(KEY_ENCRYPTED, null) ?: return null
    val plaintext =
      try {
        cipher.decrypt(encrypted)
      } catch (_: SiwcUndecryptableException) {
        // 鍵が失われた（端末の初期化やバックアップ復元など）暗号文は二度と復号できない。
        clear()
        return null
      } catch (e: Exception) {
        throw SiwcStoreUnavailableException(e)
      }
    // 復号できたのに読めない値は、壊れている。残しても使えない。
    return runCatching { decode(plaintext) }.getOrNull() ?: null.also { clear() }
  }

  override fun write(state: SiwcStoredState) {
    val encrypted = cipher.encrypt(encode(state))
    preferences.edit(commit = true) { putString(KEY_ENCRYPTED, encrypted) }
  }

  override fun clear() {
    preferences.edit(commit = true) { remove(KEY_ENCRYPTED) }
  }

  companion object {
    const val FILE_NAME = "siwc_credentials"
    private const val KEY_ENCRYPTED = "credentials_encrypted"
    private const val KEY_REGISTRATIONS = "registrations"
    private const val KEY_PLAN_USAGE_DECLINED = "plan_usage_declined"

    internal fun encode(state: SiwcStoredState): String =
      buildJsonObject {
          state.hostId?.let { put("ext_agent_host_id", it) }
          state.selectedClientId?.let { put("selected_client_id", it) }
          if (state.planUsageDeclined) put(KEY_PLAN_USAGE_DECLINED, true)
          put(KEY_REGISTRATIONS, JsonArray(state.registrations.map(::encodeRegistration)))
        }
        .toString()

    private fun encodeRegistration(credentials: SiwcCredentials): JsonObject = buildJsonObject {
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
      }
      credentials.idToken?.let { put("id_token", it) }
    }

    /**
     * 登録を 1 件だけ最上位に置いていた以前の形式も読む。その場合は端末の識別子が無く、
     * その登録を選択中として扱う。
     */
    internal fun decode(text: String): SiwcStoredState? {
      val obj = Json.parseToJsonElement(text) as? JsonObject ?: return null
      val registrations = obj[KEY_REGISTRATIONS]
      if (registrations == null) {
        val legacy = decodeRegistration(obj) ?: return null
        return SiwcStoredState(hostId = null, registrations = listOf(legacy), selectedClientId = legacy.clientId)
      }
      val list = (registrations as? JsonArray)?.map { (it as? JsonObject)?.let(::decodeRegistration) } ?: return null
      return SiwcStoredState(
        hostId = obj.string("ext_agent_host_id"),
        registrations = list.filterNotNull(),
        selectedClientId = obj.string("selected_client_id"),
        planUsageDeclined = (obj[KEY_PLAN_USAGE_DECLINED] as? JsonPrimitive)?.booleanOrNull == true,
      )
    }

    private fun decodeRegistration(obj: JsonObject): SiwcCredentials? {
      val clientId = obj.string("client_id") ?: return null
      val accessToken = obj.string("access_token")
      val expiresAt = (obj["expires_at"] as? JsonPrimitive)?.longOrNull
      val tokens =
        if (accessToken != null && expiresAt != null) {
          SiwcTokens(accessToken, obj.string("refresh_token"), expiresAt, obj.string("scope"))
        } else {
          null
        }
      val issuer = obj.string("issuer")
      val subject = obj.string("subject")
      val account = if (issuer != null && subject != null) SiwcAccount(issuer, subject, obj.string("email")) else null
      return SiwcCredentials(clientId, tokens, account, obj.string("id_token"))
    }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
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
    if (parts.size != 3 || parts[0] != VERSION) throw SiwcUndecryptableException()
    val (iv, body) =
      try {
        val decoder = Base64.getDecoder()
        decoder.decode(parts[1]) to decoder.decode(parts[2])
      } catch (e: IllegalArgumentException) {
        throw SiwcUndecryptableException(e)
      }
    return try {
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
      String(cipher.doFinal(body), Charsets.UTF_8)
    } catch (e: AEADBadTagException) {
      // 鍵が作り直された（端末の初期化やバックアップ復元など）か、暗号文が壊れている。
      throw SiwcUndecryptableException(e)
    } catch (e: KeyPermanentlyInvalidatedException) {
      throw SiwcUndecryptableException(e)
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
    const val DEFAULT_ALIAS = "yosuga.siwc.credentials"
    const val KEYSTORE = "AndroidKeyStore"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val VERSION = "v1"
    const val SEPARATOR = ":"
    const val TAG_BITS = 128
    const val KEY_BITS = 256
  }
}
