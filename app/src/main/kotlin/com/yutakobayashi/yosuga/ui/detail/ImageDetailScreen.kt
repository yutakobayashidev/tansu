package com.yutakobayashi.yosuga.ui.detail

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.data.card.SharedImage
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.Uid
import com.yutakobayashi.yosuga.ui.common.DeleteImageAction
import com.yutakobayashi.yosuga.ui.common.canCaptureBack
import com.yutakobayashi.yosuga.ui.common.failureMessage
import com.yutakobayashi.yosuga.ui.common.nameParts
import com.yutakobayashi.yosuga.ui.common.registeredDate
import com.yutakobayashi.yosuga.ui.common.rememberBackCapture
import com.yutakobayashi.yosuga.ui.review.PropertyRow
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import java.io.File
import java.util.UUID

@Composable
fun ImageDetailScreen(
  sourceImage: ContentHash,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
  /** 裏を足して解析し直し始めた画像の、解析画面へ移る（ADR 0016）。 */
  onOpenReview: (FolderImage) -> Unit = {},
  /** 名刺の項目を手で直す画面を開く（ADR 0024）。 */
  onEditCard: (Uid) -> Unit = {},
) {
  val context = LocalContext.current
  val container = context.appContainer
  val viewModel: ImageDetailViewModel = viewModel {
    ImageDetailViewModel(sourceImage, container.cardRepository, container.folderRepository, container.analysisQueue)
  }
  val state by viewModel.state.collectAsStateWithLifecycle()
  // 編集画面から戻ったときに、直した内容を出す。
  LifecycleResumeEffect(viewModel) {
    viewModel.refresh()
    onPauseOrDispose {}
  }
  LaunchedEffect(state) {
    if (state == ImageDetailUiState.Discarded) {
      Toast.makeText(context, R.string.detail_discarded, Toast.LENGTH_SHORT).show()
      onBack()
    }
    if (state == ImageDetailUiState.Deleted) {
      Toast.makeText(context, R.string.image_deleted, Toast.LENGTH_SHORT).show()
      onBack()
    }
  }
  LaunchedEffect(viewModel) {
    viewModel.events.collect { event ->
      when (event) {
        is ImageDetailEvent.Share -> context.share(event.image)
        ImageDetailEvent.ShareFailed ->
          Toast.makeText(context, R.string.detail_share_failed, Toast.LENGTH_SHORT).show()
        ImageDetailEvent.DeleteFailed ->
          Toast.makeText(context, R.string.detail_delete_failed, Toast.LENGTH_SHORT).show()
        is ImageDetailEvent.DeleteCompletelyFailed ->
          event.reason.failureMessage()?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        is ImageDetailEvent.Reanalyzing -> onOpenReview(event.image)
        is ImageDetailEvent.AddBackFailed ->
          Toast.makeText(context, event.reason.message(), Toast.LENGTH_LONG).show()
      }
    }
  }
  val images = container.copiedImages
  val isAnalysisReady by container.authMethodSelection.isReady.collectAsStateWithLifecycle()
  val captureBack = rememberBackCapture(onCaptured = viewModel::addBack, onFailed = viewModel::onBackScanFailed)
  val canCaptureBack = canCaptureBack()
  ImageDetailScreen(
    state = state,
    onBack = onBack,
    onShare = viewModel::share,
    onDelete = viewModel::delete,
    onEdit = onEditCard,
    onDeleteCompletely = viewModel::deleteCompletely,
    onAddBack = if (canCaptureBack && isAnalysisReady) captureBack else null,
    onAnalyzeAgain = if (isAnalysisReady) viewModel::analyzeAgain else null,
    loadImage = { file, sizePx -> images.load(file, sizePx) },
    modifier = modifier,
  )
}

/** 表示用に縮小した複製を読み込む関数。読めなければ `null` を返す。 */
typealias CopiedImageLoader = suspend (file: File, sizePx: Int) -> ImageBitmap?

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImageDetailScreen(
  state: ImageDetailUiState,
  onBack: () -> Unit,
  onShare: () -> Unit,
  onDelete: (Uid) -> Unit,
  onDeleteCompletely: () -> Unit = {},
  onEdit: (Uid) -> Unit = {},
  /** 裏を撮って解析し直す（ADR 0016）。スキャナか解析を使えないときは `null` にし、ボタンを出さない。 */
  onAddBack: (() -> Unit)? = null,
  /** 足してある裏と表で解析し直す（ADR 0016）。解析を使えないときは `null`。 */
  onAnalyzeAgain: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
  loadImage: CopiedImageLoader = { _, _ -> null },
) {
  val loaded = state as? ImageDetailUiState.Loaded
  Scaffold(
    modifier = modifier,
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.detail_title)) },
        navigationIcon = {
          TextButton(onClick = onBack, modifier = Modifier.testTag(ImageDetailTestTags.BACK)) {
            Text(stringResource(R.string.action_back))
          }
        },
        actions = {
          if (loaded != null) {
            DeleteImageAction(enabled = !loaded.isBusy, onConfirm = onDeleteCompletely)
            TextButton(
              onClick = onShare,
              enabled = !loaded.isBusy,
              modifier = Modifier.testTag(ImageDetailTestTags.SHARE),
            ) {
              Text(stringResource(R.string.detail_share))
            }
          }
        },
      )
    },
  ) { innerPadding ->
    Box(Modifier.padding(innerPadding).fillMaxSize()) {
      when (state) {
        ImageDetailUiState.Loading,
        ImageDetailUiState.Deleted,
        ImageDetailUiState.Discarded ->
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        ImageDetailUiState.Missing ->
          Text(
            stringResource(R.string.detail_missing),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(16.dp).testTag(ImageDetailTestTags.MISSING),
          )
        is ImageDetailUiState.Loaded -> Loaded(state, onDelete, loadImage, onAddBack, onAnalyzeAgain, onEdit)
      }
    }
  }
}

@Composable
private fun Loaded(
  state: ImageDetailUiState.Loaded,
  onDelete: (Uid) -> Unit,
  loadImage: CopiedImageLoader,
  onAddBack: (() -> Unit)?,
  onAnalyzeAgain: (() -> Unit)?,
  onEdit: (Uid) -> Unit = {},
) {
  // 全画面で出している面。表は 0、裏は 1。
  var fullScreenSide by rememberSaveable { mutableStateOf<Int?>(null) }
  val sides = listOfNotNull(state.file, state.backFile)
  // 削除を確かめている名刺。画面を回しても確認を続けられるよう、UID の文字列で覚える。
  var confirming by rememberSaveable { mutableStateOf<String?>(null) }
  Column(
    Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    sides.forEachIndexed { side, file ->
      // 両面の名刺（ADR 0014）では、表と裏を見出し付きで縦に並べる。
      if (sides.size > 1) {
        Text(
          stringResource(if (side == 0) R.string.detail_front else R.string.detail_back),
          style = MaterialTheme.typography.titleSmall,
        )
      }
      CopiedImage(
        file,
        loadImage,
        maxHeight = IMAGE_MAX_HEIGHT,
        modifier =
          Modifier.clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = stringResource(R.string.detail_view_full)) { fullScreenSide = side }
            .testTag(if (side == 0) ImageDetailTestTags.IMAGE else ImageDetailTestTags.BACK_IMAGE),
      )
    }
    // 解析し直しは、いつでもできる（ADR 0016）。読み取りが違っていたときや、指示文が新しくなったときに使う。
    // 保存済みの名刺は、新しい結果を確認して保存するまで残る。
    if (state.reanalysisFailed) {
      Text(
        stringResource(R.string.reanalysis_failed_notice),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag(ImageDetailTestTags.REANALYSIS_FAILED),
      )
    }
    if (onAnalyzeAgain != null) {
      OutlinedButton(
        onClick = onAnalyzeAgain,
        enabled = !state.isBusy,
        modifier = Modifier.fillMaxWidth().testTag(ImageDetailTestTags.ANALYZE_AGAIN),
      ) {
        val hasBack = state.hasUnanalyzedBack || state.backFile != null
        Text(stringResource(if (hasBack) R.string.back_analyze_again else R.string.reanalysis_retry))
      }
    }
    // 片面の名刺画像には、裏を後から足せる（ADR 0016）。裏を足してあれば、撮り直さずに上のボタンで解析し直す。
    if (onAddBack != null && state.backFile == null && !state.hasUnanalyzedBack) {
      OutlinedButton(
        onClick = onAddBack,
        enabled = !state.isBusy,
        modifier = Modifier.fillMaxWidth().testTag(ImageDetailTestTags.ADD_BACK),
      ) {
        Text(stringResource(R.string.back_add_action_again))
      }
    }
    Text(
      stringResource(R.string.detail_cards, state.cards.size),
      style = MaterialTheme.typography.titleMedium,
      modifier = Modifier.testTag(ImageDetailTestTags.CARD_COUNT),
    )
    state.cards.forEachIndexed { index, card ->
      SavedCardItem(
        index = index,
        card = card,
        registeredAt = state.registeredAt[card.uid],
        enabled = !state.isBusy,
        onDelete = { confirming = card.uid.toString() },
        onEdit = { onEdit(card.uid) },
      )
    }
    // 同じ人の名刺をまとめたとき（ADR 0019）の、もう一方の名刺の写真。昔の名刺を見返せる。
    if (state.mergedFiles.isNotEmpty()) {
      Text(stringResource(R.string.detail_merged_images), style = MaterialTheme.typography.titleMedium)
      state.mergedFiles.forEachIndexed { index, file ->
        CopiedImage(
          file,
          loadImage,
          maxHeight = IMAGE_MAX_HEIGHT,
          modifier =
            Modifier.clip(RoundedCornerShape(8.dp))
              .clickable(onClickLabel = stringResource(R.string.detail_view_full)) { fullScreenSide = sides.size + index }
              .testTag(ImageDetailTestTags.mergedImage(index)),
        )
      }
    }
  }
  fullScreenSide?.let((sides + state.mergedFiles)::getOrNull)?.let { file ->
    FullScreenImage(file, loadImage, onDismiss = { fullScreenSide = null })
  }
  val target = state.cards.firstOrNull { it.uid.toString() == confirming }
  if (target != null) {
    DeleteDialog(
      card = target,
      isLast = state.cards.size == 1,
      onConfirm = {
        confirming = null
        onDelete(target.uid)
      },
      onDismiss = { confirming = null },
    )
  }
}

@Composable
private fun CopiedImage(file: File, loadImage: CopiedImageLoader, maxHeight: Dp, modifier: Modifier = Modifier) {
  val sizePx = with(LocalDensity.current) { IMAGE_SIZE.roundToPx() }
  val image by produceState<ImageBitmap?>(null, file, sizePx) { value = loadImage(file, sizePx) }
  Box(
    modifier.fillMaxWidth().heightIn(max = maxHeight).background(MaterialTheme.colorScheme.surfaceVariant),
    contentAlignment = Alignment.Center,
  ) {
    image?.let {
      // 名刺の文字が切れないよう、切り抜かずに全体を収める。
      Image(
        it,
        contentDescription = stringResource(R.string.review_image_description),
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxWidth(),
      )
    } ?: Box(Modifier.fillMaxWidth().heightIn(min = maxHeight.coerceAtMost(IMAGE_MAX_HEIGHT)))
  }
}

/** 画像を画面いっぱいに出す。どこを押しても閉じる。 */
@Composable
private fun FullScreenImage(file: File, loadImage: CopiedImageLoader, onDismiss: () -> Unit) {
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Box(
      Modifier.fillMaxSize()
        .background(Color.Black)
        .clickable(onClickLabel = stringResource(R.string.detail_close_full), onClick = onDismiss)
        .testTag(ImageDetailTestTags.FULL_SCREEN),
      contentAlignment = Alignment.Center,
    ) {
      CopiedImage(file, loadImage, maxHeight = FULL_SCREEN_MAX_HEIGHT, modifier = Modifier.background(Color.Black))
    }
  }
}

@Composable
private fun SavedCardItem(
  index: Int,
  card: Card,
  registeredAt: Long?,
  enabled: Boolean,
  onDelete: () -> Unit,
  onEdit: () -> Unit = {},
) {
  Card(Modifier.fillMaxWidth().testTag(ImageDetailTestTags.card(index))) {
    Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      PropertyRow(stringResource(R.string.property_fn), card.fn.value)
      val details = card.details
      details.fnAlt?.let { PropertyRow(stringResource(R.string.property_fn_alt), it.value) }
      details.n?.let { PropertyRow(stringResource(R.string.property_n), nameParts(it.value)) }
      details.org?.let { PropertyRow(stringResource(R.string.property_org), it.value) }
      details.orgAlt?.let { PropertyRow(stringResource(R.string.property_org_alt), it.value) }
      details.orgUnit?.let { PropertyRow(stringResource(R.string.property_org_unit), it.value) }
      details.title?.let { PropertyRow(stringResource(R.string.property_title), it.value) }
      details.tel.forEach { PropertyRow(stringResource(R.string.property_tel), it.value) }
      details.telCell.forEach { PropertyRow(stringResource(R.string.property_tel_cell), it.value) }
      details.fax.forEach { PropertyRow(stringResource(R.string.property_fax), it.value) }
      details.email.forEach { PropertyRow(stringResource(R.string.property_email), it.value) }
      details.adr?.let { PropertyRow(stringResource(R.string.property_adr), it.value) }
      details.url.forEach { PropertyRow(stringResource(R.string.property_url), it.value) }
      details.social.forEach { profile ->
        PropertyRow(
          stringResource(R.string.property_social),
          profile.service?.let { "${it.value}: ${profile.value.value}" } ?: profile.value.value,
        )
      }
      details.note?.let { PropertyRow(stringResource(R.string.property_note), it.value) }
      registeredAt?.let { PropertyRow(stringResource(R.string.property_registered), registeredDate(it)) }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onEdit, enabled = enabled, modifier = Modifier.testTag(ImageDetailTestTags.edit(index))) {
          Text(stringResource(R.string.edit_action))
        }
        TextButton(onClick = onDelete, enabled = enabled, modifier = Modifier.testTag(ImageDetailTestTags.delete(index))) {
          Text(stringResource(R.string.detail_delete), color = if (enabled) MaterialTheme.colorScheme.error else Color.Unspecified)
        }
      }
    }
  }
}

/** 削除の確認。最後の 1 件なら、アプリ内の複製も消えることを伝える。どちらでも原本は残る。 */
@Composable
private fun DeleteDialog(card: Card, isLast: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.detail_delete_title, card.fn.value)) },
    text = {
      Text(stringResource(if (isLast) R.string.detail_delete_body_last else R.string.detail_delete_body))
    },
    confirmButton = {
      TextButton(onClick = onConfirm, modifier = Modifier.testTag(ImageDetailTestTags.DELETE_CONFIRM)) {
        Text(stringResource(R.string.detail_delete_confirm), color = MaterialTheme.colorScheme.error)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, modifier = Modifier.testTag(ImageDetailTestTags.DELETE_CANCEL)) {
        Text(stringResource(R.string.detail_delete_cancel))
      }
    },
    modifier = Modifier.testTag(ImageDetailTestTags.DELETE_DIALOG),
  )
}

/** 名刺画像の複製を `ACTION_SEND` で渡す。受け取り側には読み取りだけを一時的に許す。 */
private fun Context.share(image: SharedImage) {
  val uri = FileProvider.getUriForFile(this, "$packageName.exports", image.file)
  val send =
    Intent(Intent.ACTION_SEND).apply {
      type = image.mimeType
      putExtra(Intent.EXTRA_STREAM, uri)
      clipData = ClipData.newRawUri(image.file.name, uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
  startActivity(Intent.createChooser(send, getString(R.string.detail_share_chooser_title)))
}

private val IMAGE_SIZE = 1080.dp
private val IMAGE_MAX_HEIGHT = 240.dp
private val FULL_SCREEN_MAX_HEIGHT = 2000.dp

object ImageDetailTestTags {
  fun mergedImage(index: Int) = "detail_merged_image_$index"

  const val BACK = "detail_back"
  const val SHARE = "detail_share"
  const val IMAGE = "detail_image"
  const val BACK_IMAGE = "detail_back_image"
  const val ADD_BACK = "detail_add_back"
  const val ANALYZE_AGAIN = "detail_analyze_again"
  const val REANALYSIS_FAILED = "detail_reanalysis_failed"
  const val FULL_SCREEN = "detail_full_screen"
  const val CARD_COUNT = "detail_card_count"
  const val MISSING = "detail_missing"
  const val DELETE_DIALOG = "detail_delete_dialog"
  const val DELETE_CONFIRM = "detail_delete_confirm"
  const val DELETE_CANCEL = "detail_delete_cancel"

  fun card(index: Int) = "detail_card_$index"

  fun delete(index: Int) = "detail_delete_$index"

  fun edit(index: Int) = "detail_edit_$index"
}

private val PREVIEW_CARDS =
  listOf(
    Card.of(
      Uid(UUID(0, 1)),
      PropertyValue.of("山田 太郎")!!,
      CardDetails.fromRaw(
        fnAlt = "Taro Yamada",
        org = "株式会社サンプル商事",
        title = "営業部 部長",
        email = listOf("taro@example.com"),
      ),
    ),
    Card.of(Uid(UUID(0, 2)), PropertyValue.of("佐藤 花子")!!, CardDetails.fromRaw(org = "架空大学")),
  )

@Preview(showBackground = true)
@Composable
private fun ImageDetailScreenPreview() {
  YosugaTheme {
    ImageDetailScreen(
      state = ImageDetailUiState.Loaded(File("preview"), PREVIEW_CARDS),
      onBack = {},
      onShare = {},
      onDelete = {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun ImageDetailScreenTwoSidedPreview() {
  YosugaTheme {
    ImageDetailScreen(
      state = ImageDetailUiState.Loaded(File("front"), PREVIEW_CARDS.take(1), backFile = File("back")),
      onBack = {},
      onShare = {},
      onDelete = {},
    )
  }
}
