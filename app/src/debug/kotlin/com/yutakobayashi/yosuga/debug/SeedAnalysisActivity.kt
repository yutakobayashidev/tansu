package com.yutakobayashi.yosuga.debug

import android.app.Activity
import android.os.Bundle
import android.util.Log
import androidx.lifecycle.lifecycleScope
import androidx.activity.ComponentActivity
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.data.folder.FolderListing
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.ConfirmationResult
import com.yutakobayashi.yosuga.domain.TwoSidedCard
import kotlinx.coroutines.launch

/**
 * 選択中のフォルダの画像 1 枚について、解析の状態を用意する。debug ビルド専用。
 *
 * 解析クライアントを経由せずに `確認待ち` や `完了` を作り、一覧のバッジを E2E で確かめるために使う。
 *
 * ```
 * adb shell am start -W -a android.intent.action.VIEW \
 *   -d 'yosuga-debug://seed?name=card-b.jpg&state=completed'
 * ```
 *
 * `state` は `awaiting`（確認待ち）か `completed`（完了）。候補と名刺の中身は架空の固定値。
 *
 * `back` を付けると、`name` を表、`back` を裏とする両面の名刺の組を記録する（ADR 0014）。スキャナを使えない
 * エミュレータで、撮影して保存した後の状態を作るためのもので、`state` を省けば組の記録だけをする。
 *
 * ```
 * adb shell am start -W -a android.intent.action.VIEW \
 *   -d 'yosuga-debug://seed?name=front.jpg&back=back.jpg'
 * ```
 */
class SeedAnalysisActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val name = intent.data?.getQueryParameter("name")
    val state = intent.data?.getQueryParameter("state")
    val back = intent.data?.getQueryParameter("back")
    lifecycleScope.launch {
      val result = runCatching { seed(requireNotNull(name) { "name is required" }, state, back) }
      result.exceptionOrNull()?.let { Log.e(TAG, "Failed to seed $name as $state", it) }
      setResult(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED)
      finish()
    }
  }

  private suspend fun seed(name: String, state: String?, back: String?) {
    val container = appContainer
    val listing = container.folderRepository.list()
    check(listing is FolderListing.Listed) { "Folder is not readable: $listing" }
    fun find(displayName: String) =
      listing.images.firstOrNull { it.displayName == displayName } ?: error("$displayName is not in the folder")
    val image = find(name)
    val cards = container.cardRepository
    if (back != null) {
      val folders = container.folderRepository
      val front = checkNotNull(folders.contentHash(image.uri)) { "$name is not readable" }
      val backHash = checkNotNull(folders.contentHash(find(back).uri)) { "$back is not readable" }
      cards.recordTwoSided(TwoSidedCard(front, backHash))
      Log.i(TAG, "Recorded $name and $back as a two-sided card")
      if (state == null) return
    }
    val hash = container.folderAccess.open(image.uri).use { cards.import(it) }.sourceImage
    cards.startAnalysis(hash)
    val candidate = Candidate.fromRaw(hash, SAMPLE_FN)
    cards.recordReadResult(hash, listOf(candidate))
    when (state) {
      "awaiting" -> Unit
      "completed" -> {
        val card = (candidate.confirm() as ConfirmationResult.Confirmed).card
        cards.completeReview(hash, listOf(card))
      }
      else -> error("Unknown state: $state")
    }
    Log.i(TAG, "Seeded $name as $state")
  }

  private companion object {
    const val TAG = "YosugaSeed"
    const val SAMPLE_FN = "見本 太郎"
  }
}
