package com.yutakobayashi.yosuga

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object Home : NavKey

@Serializable data object Settings : NavKey

/** フォルダの画像 1 枚のレビュー画面。[documentUri] は SAF の document URI。 */
@Serializable data class Review(val documentUri: String, val displayName: String) : NavKey

/** 名刺を保存した名刺画像の一覧。 */
@Serializable data object SavedImages : NavKey

/** 保存済みの名刺どうしで、同じ人かもしれない組の一覧（ADR 0019）。 */
@Serializable data object Duplicates : NavKey

/** 保存済みの名刺 1 件の編集画面（ADR 0024）。[uid] は名刺の `UID`。 */
@Serializable data class EditCard(val uid: String) : NavKey

/** 名刺画像 1 枚の画像詳細。[contentHash] は名刺画像の内容ハッシュ。 */
@Serializable data class ImageDetail(val contentHash: String) : NavKey
