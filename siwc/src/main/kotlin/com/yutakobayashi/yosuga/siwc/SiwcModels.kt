package com.yutakobayashi.yosuga.siwc

import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 解析に使うモデルの slug の保存先。 */
interface SiwcModelStore {
  /** 保存が無ければ `null`。 */
  fun read(): String?

  fun write(model: String)
}

class SharedPreferencesSiwcModelStore(private val preferences: SharedPreferences) : SiwcModelStore {
  override fun read(): String? = preferences.getString(KEY_MODEL, null)

  override fun write(model: String) {
    preferences.edit(commit = true) { putString(KEY_MODEL, model) }
  }

  companion object {
    const val FILE_NAME = "siwc_settings"
    private const val KEY_MODEL = "model"
  }
}

/**
 * SIWC の解析に使うモデル。選んでいなければ [Siwc.DEFAULT_MODEL] を使う。
 *
 * サインアウトしても選んだモデルは残す。サインインし直したときに選び直さずに済む。
 */
class SiwcModelPreference(private val store: SiwcModelStore) {
  private val _model = MutableStateFlow(store.read()?.takeIf { it.isNotBlank() } ?: Siwc.DEFAULT_MODEL)

  val model: StateFlow<String> = _model.asStateFlow()

  fun select(model: String) {
    require(model.isNotBlank()) { "モデルの slug が空" }
    store.write(model)
    _model.value = model
  }
}

/** モデル一覧の取得結果。 */
sealed interface SiwcModelsResult {
  /** 画像を入力できる、一覧に出すモデルの slug。応答の順を保つ。 */
  data class Success(val slugs: List<String>) : SiwcModelsResult

  /** 401 / 403。トークンが無効か、スコープが足りない。 */
  data class Unauthorized(val statusCode: Int) : SiwcModelsResult

  /** 上記以外の 2xx でない応答、または 2xx でも本文を読めなかった。 */
  data class Failed(val statusCode: Int) : SiwcModelsResult

  data object NetworkError : SiwcModelsResult
}

/**
 * `GET /v1/models` で、SIWC のアクセストークンで使えるモデルを取得する。
 *
 * 応答は OpenAI 公開 API の `{"data": [...]}` ではなく `{"models": [...]}` の形である（実験記録 E1）。
 * このうち `visibility == "list"` で、`input_modalities` に `image` を含むモデルだけを返す。
 * 自動リトライはせず、リダイレクトにも従わない。
 */
class SiwcModelsClient(
  private val url: String = MODELS_URL,
  private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  suspend fun listModels(accessToken: String): SiwcModelsResult = withContext(ioDispatcher) { request(accessToken) }

  private fun request(accessToken: String): SiwcModelsResult {
    val connection =
      try {
        URL(url).openConnection() as HttpURLConnection
      } catch (_: IOException) {
        return SiwcModelsResult.NetworkError
      }
    return try {
      connection.requestMethod = "GET"
      connection.instanceFollowRedirects = false
      connection.useCaches = false
      connection.connectTimeout = timeoutMillis
      connection.readTimeout = timeoutMillis
      connection.setRequestProperty("Authorization", "Bearer $accessToken")
      connection.setRequestProperty("Accept", "application/json")
      when (val status = connection.responseCode) {
        in 200..299 -> {
          val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
          parse(body)?.let(SiwcModelsResult::Success) ?: SiwcModelsResult.Failed(status)
        }
        401,
        403 -> SiwcModelsResult.Unauthorized(status)
        else -> SiwcModelsResult.Failed(status)
      }
    } catch (_: IOException) {
      SiwcModelsResult.NetworkError
    } finally {
      connection.disconnect()
    }
  }

  companion object {
    const val MODELS_URL = "https://api.openai.com/v1/models"
    const val DEFAULT_TIMEOUT_MILLIS = 15_000

    /** 本文を読めなければ `null`。`models` の要素のうち、形が合わないものは飛ばす。 */
    internal fun parse(body: String): List<String>? {
      val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
      val models = root["models"] as? JsonArray ?: return null
      return models
        .mapNotNull { element ->
          val model = element as? JsonObject ?: return@mapNotNull null
          val slug = (model["slug"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
          val visibility = (model["visibility"] as? JsonPrimitive)?.contentOrNull
          val modalities =
            (model["input_modalities"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
          slug.takeIf { visibility == "list" && modalities?.contains("image") == true }
        }
        .distinct()
    }
  }
}
