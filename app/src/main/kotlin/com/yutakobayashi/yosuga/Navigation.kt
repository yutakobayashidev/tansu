package com.yutakobayashi.yosuga

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.Uid
import com.yutakobayashi.yosuga.ui.detail.ImageDetailScreen
import com.yutakobayashi.yosuga.ui.detail.SavedImagesScreen
import com.yutakobayashi.yosuga.ui.duplicates.DuplicatesScreen
import com.yutakobayashi.yosuga.ui.edit.EditCardScreen
import com.yutakobayashi.yosuga.ui.home.HomeScreen
import com.yutakobayashi.yosuga.ui.review.ReviewScreen
import com.yutakobayashi.yosuga.ui.settings.SettingsScreen
import java.util.UUID

@Composable
fun MainNavigation() {
  val backStack = rememberNavBackStack(Home)
  // 画面からの操作は、その画面がいちばん上にあるときだけ受け付ける。二度押しや、閉じている途中の画面からの
  // 操作で、戻りすぎたり同じ画面を重ねて開いたりしない。
  fun pop(from: NavKey) {
    if (backStack.size > 1 && backStack.lastOrNull() == from) backStack.removeLastOrNull()
  }
  fun push(from: NavKey, to: NavKey) {
    if (backStack.lastOrNull() == from) backStack.add(to)
  }

  NavDisplay(
    backStack = backStack,
    onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
    // 画面ごとに ViewModel を持たせ、画面を閉じたら破棄する。
    // ないと ViewModel が Activity に残り、設定画面を開き直しても前回の状態が出る。
    entryDecorators =
      listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
    entryProvider =
      entryProvider {
        entry<Home> { key ->
          HomeScreen(
            onOpenSettings = { push(key, Settings) },
            onOpenImage = { push(key, Review(it.uri, it.displayName)) },
            onOpenSavedImages = { push(key, SavedImages) },
          )
        }
        entry<Review> { key ->
          ReviewScreen(
            documentUri = key.documentUri,
            displayName = key.displayName,
            onBack = { pop(key) },
            onOpenSettings = { push(key, Settings) },
            // 保存したあとは、この画面を次の確認待ちの画像に置き換える。戻るとフォルダの一覧に戻る。
            onOpenNext = { image ->
              if (backStack.lastOrNull() == key) {
                backStack.removeLastOrNull()
                backStack.add(Review(image.uri, image.displayName))
              }
            },
            // レビュー画面を画像詳細に置き換え、戻るとフォルダの一覧に戻るようにする。
            onOpenDetail = { hash ->
              if (backStack.lastOrNull() == key) {
                backStack.removeLastOrNull()
                backStack.add(ImageDetail(hash.value))
              }
            },
          )
        }
        entry<SavedImages> { key ->
          SavedImagesScreen(
            onBack = { pop(key) },
            onOpenImage = { push(key, ImageDetail(it.value)) },
            onOpenDuplicates = { push(key, Duplicates) },
          )
        }
        entry<Duplicates> { key -> DuplicatesScreen(onBack = { pop(key) }) }
        entry<ImageDetail> { key ->
          ImageDetailScreen(
            sourceImage = ContentHash(key.contentHash),
            onBack = { pop(key) },
            // 画像詳細を解析画面に置き換え、戻ると元の一覧に戻るようにする。
            onOpenReview = { image ->
              if (backStack.lastOrNull() == key) {
                backStack.removeLastOrNull()
                backStack.add(Review(image.uri, image.displayName))
              }
            },
            onEditCard = { uid -> push(key, EditCard(uid.toString())) },
          )
        }
        entry<EditCard> { key -> EditCardScreen(uid = Uid(UUID.fromString(key.uid)), onBack = { pop(key) }) }
        entry<Settings> { key -> SettingsScreen(onBack = { pop(key) }) }
      },
  )
}
