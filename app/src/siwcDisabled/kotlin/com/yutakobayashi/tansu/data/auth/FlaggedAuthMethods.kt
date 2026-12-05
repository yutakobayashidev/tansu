package com.yutakobayashi.tansu.data.auth

import android.content.Context

/** `tansu.siwc` が無効なビルドに入る。何も登録しない。 */
@Suppress("UNUSED_PARAMETER")
internal fun registerFlaggedAuthMethods(registry: AuthMethodRegistry, context: Context) = Unit
