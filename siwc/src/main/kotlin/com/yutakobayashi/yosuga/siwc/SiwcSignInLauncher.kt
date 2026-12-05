package com.yutakobayashi.yosuga.siwc

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 画面からサインインを始め、認可 URL を Custom Tabs で開き、コールバックを受けたらアプリへ戻す。
 *
 * 待ち受けは画面ではなくプロセスのスコープで動かすので、承認中に画面が作り直されても続く。
 * プロセスが終了したら待ち受けも消え、ブラウザのリダイレクトは接続に失敗する。利用者はアプリから再試行する。
 */
class SiwcSignInLauncher(
  context: Context,
  val session: SiwcSession,
  private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
  private val appContext = context.applicationContext
  private var job: Job? = null
  private val _lastResult = MutableStateFlow<SiwcSignInResult?>(null)

  /** 直近のサインインの結果。プロセスが終了したら `null` に戻る。 */
  val lastResult: StateFlow<SiwcSignInResult?> = _lastResult.asStateFlow()

  private var signOutJob: Job? = null
  private val _isSigningOut = MutableStateFlow(false)
  private val _lastSignOutResult = MutableStateFlow<SiwcSignOutResult?>(null)

  /** サインアウト（revoke の再試行を含む）が進行中か。 */
  val isSigningOut: StateFlow<Boolean> = _isSigningOut.asStateFlow()

  /** 直近のサインアウトの結果。サインインを始めたら `null` に戻る。 */
  val lastSignOutResult: StateFlow<SiwcSignOutResult?> = _lastSignOutResult.asStateFlow()

  /**
   * サインアウトする。revoke の再試行に数秒かかるので、画面を閉じても途中で止まらないようプロセスのスコープで行う。
   * 進行中のサインアウトがあれば何もしない。
   */
  fun signOut() {
    if (signOutJob?.isActive == true) return
    _isSigningOut.value = true
    _lastSignOutResult.value = null
    signOutJob =
      scope.launch {
        try {
          _lastSignOutResult.value = session.signOut()
        } finally {
          _isSigningOut.value = false
        }
      }
  }

  /**
   * サインインを始める。進行中のものがあれば取り消してから始める。
   *
   * ブラウザを閉じてしまったときは、コールバックの時間切れを待たずに、もう一度押してやり直せる。
   */
  fun start(activity: Activity) {
    val previous = job
    val returnTo = ComponentName(activity, activity.javaClass)
    val activityRef = WeakReference(activity)
    _lastResult.value = null
    _lastSignOutResult.value = null
    job =
      scope.launch {
        // 前のサインインが待ち受けを閉じ、状態を戻し終えてから始める。
        previous?.cancelAndJoin()
        _lastResult.value =
          try {
            session.signIn(
              openAuthorization = { url ->
                withContext(Dispatchers.Main.immediate) {
                  val host = activityRef.get() ?: return@withContext false
                  openCustomTab(host, url)
                }
              },
              onCallbackReceived = {
                withContext(Dispatchers.Main.immediate) { bringToFront(returnTo) }
                // 裏にある間は通信を止められている（Android 15 以降）。前面に戻って通信できるようになってから、
                // トークンを交換する。
                awaitNetwork(isAvailable = appContext::hasActiveNetwork)
              },
            )
          } catch (e: CancellationException) {
            throw e
          } catch (_: Exception) {
            // 待ち受けを開けないなどの想定外の失敗で、アプリを落とさない。
            SiwcSignInResult.Failure(SiwcSignInError.NetworkError)
          }
      }
  }

  private fun openCustomTab(activity: Activity, url: String): Boolean =
    try {
      CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(activity, url.toUri())
      true
    } catch (_: ActivityNotFoundException) {
      false
    }

  /**
   * サインインを始めた画面を前面に戻し、その上に積まれた Custom Tab を閉じる。
   *
   * Custom Tab は既定でアプリと同じタスクに積まれるので、前面のタスクにアプリの画面がある扱いになり、
   * バックグラウンドからの Activity 起動の制限を受けない。
   */
  private fun bringToFront(component: ComponentName) {
    val intent =
      Intent()
        .setComponent(component)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    runCatching { appContext.startActivity(intent) }
  }

  companion object {
    @Volatile private var instance: SiwcSignInLauncher? = null

    /** プロセスで 1 つだけ作る。保存先は Android Keystore で暗号化した SharedPreferences。 */
    fun get(context: Context): SiwcSignInLauncher =
      instance
        ?: synchronized(this) {
          instance
            ?: run {
              val appContext = context.applicationContext
              val store =
                SharedPreferencesSiwcCredentialStore(
                  appContext.getSharedPreferences(SharedPreferencesSiwcCredentialStore.FILE_NAME, Context.MODE_PRIVATE),
                  KeystoreSiwcCipher(),
                )
              SiwcSignInLauncher(appContext, SiwcSession(store)).also { instance = it }
            }
        }
  }
}
