package com.yutakobayashi.yosuga.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

// `yosuga.siwc` が無効なビルドに入る。機能フラグで組み込む認証方式が無いので、何も出さない。

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun flaggedAuthMethodLabel(id: String): String? = null

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun flaggedSettingsRequiredBody(id: String): String? = null

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun FlaggedAuthMethodSettings(id: String, onSelectAuthMethod: (String) -> Unit, modifier: Modifier = Modifier) =
  Unit

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun FlaggedAnalysisAuthMethodNotice(id: String, modifier: Modifier = Modifier) = Unit
