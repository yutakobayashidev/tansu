package com.yutakobayashi.yosuga.siwc

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * アプリが通信できる状態に戻るのを待つ。
 *
 * Android 15 以降は、裏にあるアプリの通信を止める。サインインの承認中は、ブラウザが前面にあり、アプリは裏にある。
 * コールバックを受けてアプリを前面に戻しても、通信が戻るまでに少し間がある。その間にトークンを交換しようとすると、
 * 名前解決に失敗して「接続できませんでした」になる（認可コードは 1 回しか使えないので、やり直しになる）。
 *
 * `ConnectivityManager.getActiveNetwork` は、既定のネットワークが無いときと、このアプリの通信が止められているときに
 * `null` を返す。`null` でなくなるまで待つ。[timeoutMillis] を過ぎても戻らなければ、待つのをやめて先へ進む。
 * 本当に圏外なら、続くトークン交換が失敗して、これまでどおり通信の失敗として伝わる。
 *
 * @return 通信できる状態になったら `true`。
 */
internal suspend fun awaitNetwork(
  isAvailable: () -> Boolean,
  timeoutMillis: Long = NETWORK_WAIT_MILLIS,
  pollMillis: Long = NETWORK_POLL_MILLIS,
): Boolean =
  withTimeoutOrNull(timeoutMillis) {
    while (!isAvailable()) delay(pollMillis)
    true
  } ?: false

/** このアプリが、いま通信できるか。権限が無いなどで確かめられなければ、できるものとして扱う。 */
internal fun Context.hasActiveNetwork(): Boolean =
  try {
    getSystemService(ConnectivityManager::class.java)?.let { it.activeNetwork != null } ?: true
  } catch (_: SecurityException) {
    true
  }

internal const val NETWORK_WAIT_MILLIS = 10_000L
private const val NETWORK_POLL_MILLIS = 100L
