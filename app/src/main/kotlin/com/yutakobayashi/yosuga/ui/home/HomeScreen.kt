package com.yutakobayashi.yosuga.ui.home

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.data.analysis.QueuedAnalysisFailure
import com.yutakobayashi.yosuga.data.capture.ScannerUnavailableException
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.ImageProgress
import com.yutakobayashi.yosuga.ui.export.ExportAction
import com.yutakobayashi.yosuga.ui.review.guidance
import com.yutakobayashi.yosuga.ui.review.toFailure
import com.yutakobayashi.yosuga.ui.settings.LocalSelectedAuthMethod
import com.yutakobayashi.yosuga.ui.settings.settingsRequiredBody
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers

/** 縮小画像を読み込む関数。読めなければ `null` を返す。 */
typealias ThumbnailLoader = suspend (image: FolderImage, sizePx: Int) -> ImageBitmap?

@Composable
fun HomeScreen(
  onOpenSettings: () -> Unit,
  onOpenImage: (FolderImage) -> Unit,
  onOpenSavedImages: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val container = LocalContext.current.appContainer
  val activity = LocalActivity.current
  val scanner = container.documentScanner
  val viewModel: HomeViewModel = viewModel {
    HomeViewModel(container.authMethodSelection.isReady, container.folderRepository, scanner, container.analysisQueue)
  }
  val isSettingsComplete by viewModel.isSettingsComplete.collectAsStateWithLifecycle()
  val folder by viewModel.folder.collectAsStateWithLifecycle()
  val selectedFolder by viewModel.selectedFolder.collectAsStateWithLifecycle()
  val canCapture by viewModel.canCapture.collectAsStateWithLifecycle()
  val analyzingCount by viewModel.analyzingCount.collectAsStateWithLifecycle()
  val capture by viewModel.capture.collectAsStateWithLifecycle()
  val halted by viewModel.halted.collectAsStateWithLifecycle()
  val pickFolder =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
      if (uri != null) viewModel.onFolderSelected(uri.toString()) else viewModel.onFolderPickCancelled()
    }
  val scan =
    rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
      val pages = if (result.resultCode == Activity.RESULT_OK) scanner.pages(result.data) else emptyList()
      viewModel.onScanned(pages)
    }
  LaunchedEffect(capture) {
    when (val current = capture) {
      CaptureUiState.PickFolder -> {
        pickFolder.launch(selectedFolder?.toUri())
        viewModel.onCaptureLaunched()
      }
      CaptureUiState.Scan ->
        // 状態を変えると、この効果ごと取り消される。撮影画面を開き終えてから変える。
        try {
          val intent = scanner.scanIntent(checkNotNull(activity))
          scan.launch(IntentSenderRequest.Builder(intent).build())
          viewModel.onCaptureLaunched()
        } catch (e: CancellationException) {
          throw e
        } catch (_: ScannerUnavailableException) {
          viewModel.onScannerUnavailable()
        } catch (_: Exception) {
          viewModel.onScanFailed()
        }
      is CaptureUiState.Saved -> {
        viewModel.onCaptureHandled()
        onOpenImage(current.image)
      }
      else -> Unit
    }
  }
  // フォルダ選択や他の画面から戻ったときにも、フォルダの変更と解析の進み具合を反映する。
  LifecycleResumeEffect(viewModel) {
    viewModel.refresh()
    onPauseOrDispose {}
  }
  val thumbnails = remember(container) { FolderThumbnails(container.folderAccess, Dispatchers.IO) }
  HomeScreen(
    isSettingsComplete = isSettingsComplete,
    folder = folder,
    onOpenSettings = onOpenSettings,
    onOpenImage = onOpenImage,
    onOpenSavedImages = onOpenSavedImages,
    onPickFolder = { pickFolder.launch(selectedFolder?.toUri()) },
    loadThumbnail = thumbnails::load,
    exportAction = { ExportAction() },
    canCapture = canCapture,
    capture = capture,
    onCapture = viewModel::onCaptureRequested,
    onRepickFolderForCapture = viewModel::onRepickFolderForCapture,
    onDismissCapture = viewModel::onCaptureHandled,
    analyzingCount = analyzingCount,
    halted = halted,
    onAnalyzeAll = viewModel::analyzeAllUnprocessed,
    onCancelAnalysis = viewModel::cancelWaitingAnalyses,
    modifier = modifier,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
  isSettingsComplete: Boolean,
  onOpenSettings: () -> Unit,
  modifier: Modifier = Modifier,
  onOpenImage: (FolderImage) -> Unit = {},
  onOpenSavedImages: () -> Unit = {},
  folder: FolderUiState = FolderUiState.NotSelected,
  onPickFolder: () -> Unit = {},
  loadThumbnail: ThumbnailLoader = { _, _ -> null },
  exportAction: @Composable () -> Unit = {},
  canCapture: Boolean = false,
  capture: CaptureUiState = CaptureUiState.Idle,
  onCapture: () -> Unit = {},
  onRepickFolderForCapture: () -> Unit = {},
  onDismissCapture: () -> Unit = {},
  analyzingCount: Int = 0,
  /** 列が、待っている画像を残して止まった理由。 */
  halted: QueuedAnalysisFailure? = null,
  /** 未処理の画像をすべて解析する。利用者が枚数を確かめたあとに呼ぶ。 */
  onAnalyzeAll: () -> Unit = {},
  /** 解析を待っている画像を、列から外す。 */
  onCancelAnalysis: () -> Unit = {},
) {
  val unprocessedCount =
    (folder as? FolderUiState.Loaded)?.images.orEmpty().count { it.progress == ImageProgress.Unprocessed }
  var confirmingAnalyzeAll by remember { mutableStateOf(false) }
  if (confirmingAnalyzeAll) {
    AlertDialog(
      onDismissRequest = { confirmingAnalyzeAll = false },
      modifier = Modifier.testTag(HomeTestTags.ANALYZE_ALL_CONFIRM),
      title = { Text(pluralStringResource(R.plurals.home_analyze_all_title, unprocessedCount, unprocessedCount)) },
      text = { Text(pluralStringResource(R.plurals.home_analyze_all_body, unprocessedCount, unprocessedCount)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirmingAnalyzeAll = false
            onAnalyzeAll()
          },
          modifier = Modifier.testTag(HomeTestTags.ANALYZE_ALL_CONFIRM_ACTION),
        ) {
          Text(stringResource(R.string.home_analyze_all_confirm))
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmingAnalyzeAll = false }) { Text(stringResource(R.string.home_analyze_all_dismiss)) }
      },
    )
  }
  CaptureDialog(capture, onRepickFolder = onRepickFolderForCapture, onDismiss = onDismissCapture)
  Scaffold(
    modifier = modifier,
    floatingActionButton = {
      if (canCapture) {
        val busy = capture == CaptureUiState.Saving
        ExtendedFloatingActionButton(
          onClick = { if (!busy) onCapture() },
          modifier = Modifier.testTag(HomeTestTags.CAPTURE),
        ) {
          if (busy) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
          }
          Text(stringResource(if (busy) R.string.capture_saving else R.string.capture_action))
        }
      }
    },
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.app_name)) },
        actions = {
          TextButton(onClick = onOpenSavedImages, modifier = Modifier.testTag(HomeTestTags.SAVED_IMAGES_ACTION)) {
            Text(stringResource(R.string.saved_images_action))
          }
          exportAction()
          TextButton(onClick = onOpenSettings, modifier = Modifier.testTag(HomeTestTags.SETTINGS_ACTION)) {
            Text(stringResource(R.string.settings_title))
          }
        },
      )
    }
  ) { innerPadding ->
    Column(
      modifier = Modifier.padding(innerPadding).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      if (!isSettingsComplete) {
        SettingsRequiredNotice(onOpenSettings = onOpenSettings)
      }
      if (analyzingCount > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            pluralStringResource(R.plurals.home_analyzing, analyzingCount, analyzingCount),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).testTag(HomeTestTags.ANALYZING_NOTICE),
          )
          // 2 枚以上あれば、まだ始めていない画像を外せる。解析中の 1 枚は最後まで進む。
          if (analyzingCount > 1) {
            TextButton(onClick = onCancelAnalysis, modifier = Modifier.testTag(HomeTestTags.ANALYSIS_CANCEL)) {
              Text(stringResource(R.string.home_analysis_cancel))
            }
          }
        }
      }
      if (halted != null) {
        // 次の画像も同じ理由で失敗するので、列を止めた。理由と、残りを送っていないことを伝える。
        Card(
          modifier = Modifier.fillMaxWidth().testTag(HomeTestTags.ANALYSIS_HALTED),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        ) {
          Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val guidance = halted.toFailure().guidance()
            Text(stringResource(R.string.home_analysis_halted_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(guidance.message), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.home_analysis_halted_rest), style = MaterialTheme.typography.bodyMedium)
            if (guidance.opensSettings) {
              OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.settings_required_action)) }
            }
          }
        }
      }
      // 未処理の画像をまとめて解析する。解析が動いている間は出さない。
      if (unprocessedCount > 0 && analyzingCount == 0) {
        OutlinedButton(
          onClick = { confirmingAnalyzeAll = true },
          enabled = isSettingsComplete,
          modifier = Modifier.fillMaxWidth().testTag(HomeTestTags.ANALYZE_ALL),
        ) {
          Text(pluralStringResource(R.plurals.home_analyze_all, unprocessedCount, unprocessedCount))
        }
      }
      FolderSection(
        folder = folder,
        onPickFolder = onPickFolder,
        onOpenImage = onOpenImage,
        loadThumbnail = loadThumbnail,
        modifier = Modifier.weight(1f),
      )
    }
  }
}

/** 撮影で利用者に伝えることがあれば、ダイアログで示す。 */
@Composable
private fun CaptureDialog(capture: CaptureUiState, onRepickFolder: () -> Unit, onDismiss: () -> Unit) {
  when (capture) {
    CaptureUiState.WriteNotPermitted ->
      AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(HomeTestTags.CAPTURE_WRITE_NOT_PERMITTED),
        title = { Text(stringResource(R.string.capture_write_not_permitted_title)) },
        text = { Text(stringResource(R.string.capture_write_not_permitted_body)) },
        confirmButton = {
          TextButton(onClick = onRepickFolder, modifier = Modifier.testTag(HomeTestTags.CAPTURE_REPICK)) {
            Text(stringResource(R.string.folder_repick))
          }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.capture_cancel)) } },
      )
    CaptureUiState.ScannerUnavailable,
    CaptureUiState.ScanFailed,
    CaptureUiState.Failed ->
      AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(HomeTestTags.CAPTURE_FAILED),
        text = {
          Text(
            stringResource(
              when (capture) {
                CaptureUiState.ScannerUnavailable -> R.string.capture_scanner_unavailable
                CaptureUiState.ScanFailed -> R.string.capture_scan_failed
                else -> R.string.capture_failed
              }
            )
          )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.capture_ok)) } },
      )
    // 保存先の確認・スキャナの起動・保存の間は、ほかの操作を受け付けない。途中で別の画面へ移ると、
    // 戻ったときにスキャナや解析画面が不意に開くため。途中で閉じると、取り消したはずの撮影が進んだり
    // スキャナを二重に開けたりするので、閉じさせない。スキャナとフォルダ選択は、閉じれば必ず結果を返す。
    CaptureUiState.Waiting,
    CaptureUiState.Scan,
    CaptureUiState.PickFolder,
    CaptureUiState.Saving ->
      Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
      ) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.testTag(HomeTestTags.CAPTURE_BUSY)) {
          Row(
            Modifier.padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            Text(
              stringResource(if (capture == CaptureUiState.Saving) R.string.capture_saving else R.string.capture_preparing)
            )
          }
        }
      }
    else -> Unit
  }
}

/** 設定が未完了のときに、解析できない理由と設定画面への入口を示す。 */
@Composable
fun SettingsRequiredNotice(onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
  Card(
    modifier = modifier.fillMaxWidth().testTag(HomeTestTags.SETTINGS_REQUIRED_NOTICE),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
  ) {
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(stringResource(R.string.settings_required_title), style = MaterialTheme.typography.titleMedium)
      Text(settingsRequiredBody(LocalSelectedAuthMethod.current), style = MaterialTheme.typography.bodyMedium)
      OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.settings_required_action)) }
    }
  }
}

@Composable
private fun FolderSection(
  folder: FolderUiState,
  onPickFolder: () -> Unit,
  onOpenImage: (FolderImage) -> Unit,
  loadThumbnail: ThumbnailLoader,
  modifier: Modifier = Modifier,
) {
  when (folder) {
    FolderUiState.Loading ->
      Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    FolderUiState.NotSelected ->
      FolderNotice(
        title = stringResource(R.string.folder_not_selected_title),
        body = stringResource(R.string.folder_not_selected_body),
        action = stringResource(R.string.folder_pick),
        onAction = onPickFolder,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.testTag(HomeTestTags.FOLDER_NOT_SELECTED),
      )
    FolderUiState.Unavailable ->
      FolderNotice(
        title = stringResource(R.string.folder_unavailable_title),
        body = stringResource(R.string.folder_unavailable_body),
        action = stringResource(R.string.folder_repick),
        onAction = onPickFolder,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.testTag(HomeTestTags.FOLDER_UNAVAILABLE),
      )
    is FolderUiState.Loaded ->
      Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            folder.name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).testTag(HomeTestTags.FOLDER_NAME),
          )
          TextButton(onClick = onPickFolder, modifier = Modifier.testTag(HomeTestTags.FOLDER_CHANGE)) {
            Text(stringResource(R.string.folder_change))
          }
        }
        if (folder.images.isEmpty()) {
          Text(stringResource(R.string.folder_empty), style = MaterialTheme.typography.bodyMedium)
        } else {
          FolderImageGrid(folder.images, onOpenImage, loadThumbnail)
        }
      }
  }
}

@Composable
private fun FolderNotice(
  title: String,
  body: String,
  action: String,
  onAction: () -> Unit,
  containerColor: Color,
  modifier: Modifier = Modifier,
) {
  Column(modifier) {
    Card(
      modifier = Modifier.fillMaxWidth(),
      colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
      Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = onAction, modifier = Modifier.testTag(HomeTestTags.FOLDER_PICK)) { Text(action) }
      }
    }
  }
}

@Composable
private fun FolderImageGrid(
  images: List<FolderImage>,
  onOpenImage: (FolderImage) -> Unit,
  loadThumbnail: ThumbnailLoader,
) {
  LazyVerticalGrid(
    columns = GridCells.Adaptive(minSize = 104.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.fillMaxSize().testTag(HomeTestTags.FOLDER_GRID),
  ) {
    items(images, key = { it.uri }) { image -> FolderImageTile(image, { onOpenImage(image) }, loadThumbnail) }
  }
}

@Composable
private fun FolderImageTile(image: FolderImage, onClick: () -> Unit, loadThumbnail: ThumbnailLoader) {
  val sizePx = with(LocalDensity.current) { THUMBNAIL_SIZE.roundToPx() }
  val thumbnail by
    produceState<ImageBitmap?>(null, image.uri, image.lastModified, image.size) {
      value = loadThumbnail(image, sizePx)
    }
  val badge = image.progress?.let { progressLabel(it) }
  val twoSided = if (image.isTwoSided) stringResource(R.string.home_two_sided) else null
  val description = listOfNotNull(image.displayName, badge, twoSided).joinToString("、")
  Column(
    // 画像を開くとレビュー画面へ進む。解析は開いた先で利用者が明示的に始める（AC2）。
    modifier =
      Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).semantics(mergeDescendants = true) {
        contentDescription = description
      },
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Box(
      Modifier.fillMaxWidth()
        .aspectRatio(4f / 3f)
        .clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
      thumbnail?.let {
        // 名刺の文字が切れないよう、切り抜かずに全体を収める。
        Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
      }
      image.progress?.let { ProgressBadge(it, Modifier.align(Alignment.TopStart).padding(4.dp)) }
      // 裏は一覧に出さず、表に印を付ける（ADR 0014）。
      if (twoSided != null) TwoSidedBadge(twoSided, Modifier.align(Alignment.TopEnd).padding(4.dp))
    }
    Text(
      image.displayName,
      style = MaterialTheme.typography.bodySmall,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun ProgressBadge(progress: ImageProgress, modifier: Modifier = Modifier) {
  val (container, content) =
    when (progress) {
      ImageProgress.Unprocessed -> MaterialTheme.colorScheme.surface to MaterialTheme.colorScheme.onSurface
      ImageProgress.Analyzing ->
        MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
      ImageProgress.AwaitingReview ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
      ImageProgress.Completed -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
    }
  Surface(
    color = container,
    contentColor = content,
    shape = RoundedCornerShape(4.dp),
    modifier = modifier.testTag(HomeTestTags.progressBadge(progress)),
  ) {
    Text(
      progressLabel(progress),
      style = MaterialTheme.typography.labelSmall,
      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
    )
  }
}

@Composable
private fun TwoSidedBadge(label: String, modifier: Modifier = Modifier) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    shape = RoundedCornerShape(4.dp),
    modifier = modifier.testTag(HomeTestTags.TWO_SIDED_BADGE),
  ) {
    Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
  }
}

@Composable
private fun progressLabel(progress: ImageProgress): String =
  stringResource(
    when (progress) {
      ImageProgress.Unprocessed -> R.string.progress_unprocessed
      ImageProgress.Analyzing -> R.string.progress_analyzing
      ImageProgress.AwaitingReview -> R.string.progress_awaiting_review
      ImageProgress.Completed -> R.string.progress_completed
    }
  )

private val THUMBNAIL_SIZE = 160.dp

object HomeTestTags {
  const val ANALYZE_ALL = "home_analyze_all"
  const val ANALYZE_ALL_CONFIRM = "home_analyze_all_confirm"
  const val ANALYZE_ALL_CONFIRM_ACTION = "home_analyze_all_confirm_action"
  const val ANALYSIS_CANCEL = "home_analysis_cancel"
  const val ANALYSIS_HALTED = "home_analysis_halted"
  const val SETTINGS_ACTION = "home_settings_action"
  const val SAVED_IMAGES_ACTION = "home_saved_images_action"
  const val SETTINGS_REQUIRED_NOTICE = "home_settings_required_notice"
  const val FOLDER_NOT_SELECTED = "home_folder_not_selected"
  const val FOLDER_UNAVAILABLE = "home_folder_unavailable"
  const val FOLDER_PICK = "home_folder_pick"
  const val FOLDER_CHANGE = "home_folder_change"
  const val FOLDER_NAME = "home_folder_name"
  const val FOLDER_GRID = "home_folder_grid"
  const val CAPTURE = "home_capture"
  const val CAPTURE_WRITE_NOT_PERMITTED = "home_capture_write_not_permitted"
  const val CAPTURE_REPICK = "home_capture_repick"
  const val CAPTURE_BUSY = "home_capture_busy"
  const val ANALYZING_NOTICE = "home_analyzing_notice"
  const val CAPTURE_FAILED = "home_capture_failed"
  const val TWO_SIDED_BADGE = "home_two_sided_badge"

  fun progressBadge(progress: ImageProgress) = "home_progress_badge_${progress.name}"
}

private val PREVIEW_IMAGES =
  listOf(
    FolderImage("e", "yosuga-20261204-120000-1.jpg", 4, 1, ImageProgress.Unprocessed, isTwoSided = true),
    FolderImage("c", "card-c.jpg", 3, 1, ImageProgress.AwaitingReview),
    FolderImage("b", "card-b.jpg", 2, 1, ImageProgress.Completed),
    FolderImage("a", "card-a.jpg", 1, 1, ImageProgress.Unprocessed),
    FolderImage("d", "card-d.jpg", 0, 1, null),
  )

@Preview(showBackground = true)
@Composable
private fun HomeScreenIncompletePreview() {
  YosugaTheme { HomeScreen(isSettingsComplete = false, onOpenSettings = {}) }
}

@Preview(showBackground = true)
@Composable
private fun HomeScreenCompletePreview() {
  YosugaTheme { HomeScreen(isSettingsComplete = true, onOpenSettings = {}) }
}

@Preview(showBackground = true)
@Composable
private fun HomeScreenFolderPreview() {
  YosugaTheme {
    HomeScreen(
      isSettingsComplete = true,
      onOpenSettings = {},
      folder = FolderUiState.Loaded("名刺", PREVIEW_IMAGES),
      canCapture = true,
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun HomeScreenFolderUnavailablePreview() {
  YosugaTheme {
    HomeScreen(isSettingsComplete = true, onOpenSettings = {}, folder = FolderUiState.Unavailable)
  }
}

@Preview(showBackground = true)
@Composable
private fun HomeScreenCaptureWriteNotPermittedPreview() {
  YosugaTheme {
    HomeScreen(
      isSettingsComplete = true,
      onOpenSettings = {},
      folder = FolderUiState.Loaded("名刺", PREVIEW_IMAGES),
      canCapture = true,
      capture = CaptureUiState.WriteNotPermitted,
    )
  }
}
