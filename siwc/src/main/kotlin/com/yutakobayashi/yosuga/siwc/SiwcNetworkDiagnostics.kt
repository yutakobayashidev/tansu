package com.yutakobayashi.yosuga.siwc

import android.util.Log
import java.io.IOException

/**
 * サインインの通信が [IOException] で失敗したことを知らせる先。
 *
 * 画面には「接続できませんでした」としか出ないので、どの通信がなぜ失敗したかを残す。
 * 渡すのは通信の名前と例外だけで、要求の本文（コード・トークン）は含まない。
 */
fun interface SiwcNetworkDiagnostics {
  fun failed(operation: String, error: IOException)

  companion object {
    /** ログに警告として出す。 */
    val Log: SiwcNetworkDiagnostics = SiwcNetworkDiagnostics { operation, error ->
      android.util.Log.w(TAG, "$operation failed: ${error.javaClass.name}", error)
    }

    private const val TAG = "SiwcNetwork"
  }
}
