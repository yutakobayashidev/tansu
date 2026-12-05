package com.yutakobayashi.yosuga.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.auth.ByoAuthMethod

/**
 * 選んでいる認証方式の識別子。設定が必要なときの案内の文言を選ぶのに使う。
 *
 * 画面の外側（`MainActivity`）で `AuthMethodSelection.selectedId` を流す。テストとプレビューでは BYO になる。
 */
val LocalSelectedAuthMethod = compositionLocalOf { ByoAuthMethod.ID }

/** 設定画面の選択肢に出す、認証方式の名前。 */
@Composable
internal fun authMethodLabel(id: String): String =
  if (id == ByoAuthMethod.ID) stringResource(R.string.settings_auth_method_byo) else flaggedAuthMethodLabel(id) ?: id

/** 選んだ認証方式が解析に使えないときに出す、案内の本文。 */
@Composable
internal fun settingsRequiredBody(id: String): String =
  (if (id == ByoAuthMethod.ID) null else flaggedSettingsRequiredBody(id))
    ?: stringResource(R.string.settings_required_body)

/** 解析ボタンの近くに出す、解析に使う認証方式の表示。BYO では何も出さない。 */
@Composable
internal fun AnalysisAuthMethodNotice(id: String, modifier: Modifier = Modifier) {
  if (id != ByoAuthMethod.ID) FlaggedAnalysisAuthMethodNotice(id, modifier)
}
