package com.yutakobayashi.yosuga.ui.review

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.data.analysis.AnalysisFailure
import com.yutakobayashi.yosuga.domain.Attention
import com.yutakobayashi.yosuga.domain.Candidate
import com.yutakobayashi.yosuga.domain.CandidateReview
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.CardField
import com.yutakobayashi.yosuga.domain.ContentHash
import com.yutakobayashi.yosuga.domain.DuplicateMatch
import com.yutakobayashi.yosuga.domain.FolderImage
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.QrValue
import com.yutakobayashi.yosuga.domain.ReadResultReview
import com.yutakobayashi.yosuga.ui.common.DeleteImageAction
import com.yutakobayashi.yosuga.ui.common.canCaptureBack
import com.yutakobayashi.yosuga.ui.common.duplicateReasonText
import com.yutakobayashi.yosuga.ui.common.failureMessage
import com.yutakobayashi.yosuga.ui.common.label
import com.yutakobayashi.yosuga.ui.common.nameParts
import com.yutakobayashi.yosuga.ui.common.rememberBackCapture
import com.yutakobayashi.yosuga.ui.home.FolderThumbnails
import com.yutakobayashi.yosuga.ui.home.SettingsRequiredNotice
import com.yutakobayashi.yosuga.ui.settings.AnalysisAuthMethodNotice
import com.yutakobayashi.yosuga.ui.settings.LocalSelectedAuthMethod
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import kotlinx.coroutines.Dispatchers

/** 表示用の画像を読み込む関数。読めなければ `null` を返す。 */
typealias ImageLoader = suspend (sizePx: Int) -> ImageBitmap?

@Composable
fun ReviewScreen(
  documentUri: String,
  displayName: String,
  onBack: () -> Unit,
  onOpenSettings: () -> Unit,
  onOpenDetail: (ContentHash) -> Unit,
  modifier: Modifier = Modifier,
  /** 保存したあと、次の確認待ちの画像の解析画面へ移る。既定では一覧に戻る。 */
  onOpenNext: (FolderImage) -> Unit = { onBack() },
) {
  val container = LocalContext.current.appContainer
  val viewModel: ReviewViewModel = viewModel {
    ReviewViewModel(
      documentUri = documentUri,
      isAnalysisReady = container.authMethodSelection.isReady,
      folders = container.folderRepository,
      cards = container.cardRepository,
      analysisQueue = container.analysisQueue,
    )
  }
  val state by viewModel.state.collectAsStateWithLifecycle()
  val isSettingsComplete by viewModel.isSettingsComplete.collectAsStateWithLifecycle()
  val backImage by viewModel.backImage.collectAsStateWithLifecycle()
  val deletionFailure by viewModel.deletionFailure.collectAsStateWithLifecycle()
  val context = LocalContext.current
  LaunchedEffect(deletionFailure) {
    deletionFailure?.failureMessage()?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    if (deletionFailure != null) viewModel.onDeletionFailureShown()
  }
  val backFailure by viewModel.backFailure.collectAsStateWithLifecycle()
  LaunchedEffect(backFailure) {
    backFailure?.let {
      Toast.makeText(context, it.message(), Toast.LENGTH_LONG).show()
      viewModel.onBackFailureShown()
    }
  }
  val captureBack = rememberBackCapture(onCaptured = viewModel::addBack, onFailed = viewModel::onBackScanFailed)
  val canCaptureBack = canCaptureBack()
  val images = remember(container) { FolderThumbnails(container.folderAccess, Dispatchers.IO) }
  LaunchedEffect(state) {
    when (val current = state) {
      // 保存したら、次の確認待ちへ続けて移る。無ければ一覧に戻る。
      ReviewUiState.Done -> viewModel.nextToReview.value?.let(onOpenNext) ?: onBack()
      // レビューを終えた画像を開いたら、保存済みの名刺を操作できる画像詳細へ移る。
      is ReviewUiState.AlreadyCompleted -> onOpenDetail(current.sourceImage)
      else -> Unit
    }
  }
  ReviewScreen(
    title = displayName,
    state = state,
    isSettingsComplete = isSettingsComplete,
    onBack = onBack,
    onOpenSettings = onOpenSettings,
    onAnalyze = viewModel::analyze,
    onRestorePreviousResult = viewModel::restorePreviousResult,
    onSelect = viewModel::select,
    onSave = viewModel::save,
    onChooseDuplicate = viewModel::chooseDuplicate,
    onChooseEdit = viewModel::chooseEdit,
    onDeleteImage = viewModel::deleteImage,
    onAddBack = if (canCaptureBack) captureBack else null,
    loadImage = { sizePx -> images.load(FolderImage(documentUri, displayName, null, null), sizePx) },
    loadBackImage = remember(backImage) { backImage?.let { back -> { sizePx: Int -> images.load(back, sizePx) } } },
    modifier = modifier,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReviewScreen(
  title: String,
  state: ReviewUiState,
  isSettingsComplete: Boolean,
  onBack: () -> Unit,
  onOpenSettings: () -> Unit,
  onAnalyze: () -> Unit,
  onSelect: (index: Int, include: Boolean) -> Unit,
  onSave: () -> Unit,
  modifier: Modifier = Modifier,
  onChooseDuplicate: (index: Int, choice: DuplicateChoice) -> Unit = { _, _ -> },
  /** 手で直した値を残すか、新しい読み取りを使うかを選ぶ（ADR 0024）。 */
  onChooseEdit: (index: Int, field: CardField, useNewReading: Boolean) -> Unit = { _, _, _ -> },
  onDeleteImage: () -> Unit = {},
  /** 解析し直す前の読み取り結果の確認に戻る（ADR 0016）。 */
  onRestorePreviousResult: () -> Unit = {},
  /** 裏を撮って解析する（ADR 0016）。スキャナを使えない端末では `null` にし、ボタンを出さない。 */
  onAddBack: (() -> Unit)? = null,
  loadImage: ImageLoader = { null },
  /** 両面の名刺（ADR 0014）の裏を読み込む関数。片面なら `null`。 */
  loadBackImage: ImageLoader? = null,
) {
  Scaffold(
    modifier = modifier,
    topBar = {
      TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
          TextButton(onClick = onBack, modifier = Modifier.testTag(ReviewTestTags.BACK)) {
            Text(stringResource(R.string.action_back))
          }
        },
        actions = {
          // 解析中と保存中は消させない。解析の結果や保存する名刺の行き先が無くなるため。
          val canDelete =
            state is ReviewUiState.NotAnalyzed ||
              state is ReviewUiState.Unavailable ||
              (state is ReviewUiState.Reviewing && !state.isSaving)
          // 片面の画像には、裏を後から足せる（ADR 0016）。足すと、表と裏で解析する。
          // 候補を見る場所を狭めないよう、画像の下ではなく上部のバーに置く。
          val canAddBack =
            state is ReviewUiState.NotAnalyzed || (state is ReviewUiState.Reviewing && !state.isSaving)
          if (onAddBack != null && loadBackImage == null && canAddBack) {
            TextButton(
              onClick = onAddBack,
              enabled = isSettingsComplete,
              modifier = Modifier.testTag(ReviewTestTags.ADD_BACK),
            ) {
              Text(stringResource(R.string.back_add_short))
            }
          }
          DeleteImageAction(enabled = canDelete, onConfirm = onDeleteImage)
        },
      )
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier.padding(innerPadding).padding(horizontal = 16.dp).padding(bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // 候補を切り替えても画像は動かさない。
      if (loadBackImage == null) {
        FixedImage(loadImage, Modifier.fillMaxWidth().testTag(ReviewTestTags.IMAGE))
      } else {
        // 両面の名刺は、解析に送る表と裏を見出し付きで横に並べる。
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          LabeledImage(R.string.detail_front, loadImage, Modifier.weight(1f).testTag(ReviewTestTags.IMAGE))
          LabeledImage(R.string.detail_back, loadBackImage, Modifier.weight(1f).testTag(ReviewTestTags.BACK_IMAGE))
        }
      }
      if (state is ReviewUiState.Reviewing && state.replaces > 0) {
        Text(
          pluralStringResource(R.plurals.review_replaces_saved, state.replaces, state.replaces),
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.testTag(ReviewTestTags.REPLACES_NOTICE),
        )
      }
      Box(Modifier.weight(1f).fillMaxWidth()) {
        when (state) {
          ReviewUiState.Loading,
          ReviewUiState.Done -> Centered { CircularProgressIndicator() }
          ReviewUiState.Unavailable -> Message(stringResource(R.string.review_unavailable))
          is ReviewUiState.AlreadyCompleted -> Message(stringResource(R.string.review_already_completed))
          ReviewUiState.Analyzing ->
            Centered {
              Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.testTag(ReviewTestTags.ANALYZING))
                Text(stringResource(R.string.review_analyzing))
              }
            }
          is ReviewUiState.NotAnalyzed ->
            BeforeAnalysis(
              state.failure,
              isSettingsComplete,
              onOpenSettings,
              onAnalyze,
              onRestorePreviousResult.takeIf { state.hasPreviousResult },
            )
          is ReviewUiState.Reviewing ->
            if (state.review.isNoCardsFound) {
              NoCardsFound(enabled = !state.isSaving, onClose = onSave)
            } else {
              Candidates(
                state,
                enabled = !state.isSaving,
                onSelect = onSelect,
                onChooseDuplicate = onChooseDuplicate,
                onChooseEdit = onChooseEdit,
                onSave = onSave,
              )
            }
        }
      }
    }
  }
}

@Composable
private fun LabeledImage(@StringRes label: Int, loadImage: ImageLoader, modifier: Modifier = Modifier) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
    FixedImage(loadImage, Modifier.fillMaxWidth())
  }
}

@Composable
private fun FixedImage(loadImage: ImageLoader, modifier: Modifier = Modifier) {
  val sizePx = with(LocalDensity.current) { IMAGE_SIZE.roundToPx() }
  val image by produceState<ImageBitmap?>(null, sizePx, loadImage) { value = loadImage(sizePx) }
  Box(
    modifier
      .heightIn(max = IMAGE_MAX_HEIGHT)
      .clip(RoundedCornerShape(8.dp))
      .background(MaterialTheme.colorScheme.surfaceVariant),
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
    } ?: Box(Modifier.fillMaxWidth().heightIn(min = IMAGE_MAX_HEIGHT))
  }
}

@Composable
private fun BeforeAnalysis(
  failure: Failure?,
  isSettingsComplete: Boolean,
  onOpenSettings: () -> Unit,
  onAnalyze: () -> Unit,
  onRestorePreviousResult: (() -> Unit)? = null,
) {
  Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    if (!isSettingsComplete) SettingsRequiredNotice(onOpenSettings = onOpenSettings)
    if (failure != null) {
      Card(
        modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.FAILURE),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
      ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          val guidance = failure.guidance()
          Text(stringResource(R.string.review_failed_title), style = MaterialTheme.typography.titleMedium)
          Text(stringResource(guidance.message), style = MaterialTheme.typography.bodyMedium)
          if (guidance.opensUsagePage) {
            val uriHandler = LocalUriHandler.current
            Button(
              onClick = { uriHandler.openUri(CHATGPT_USAGE_URL) },
              modifier = Modifier.testTag(ReviewTestTags.FAILURE_OPEN_USAGE),
            ) {
              Text(stringResource(R.string.manage_usage))
            }
          }
          if (guidance.opensSettings) {
            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.testTag(ReviewTestTags.FAILURE_OPEN_SETTINGS)) {
              Text(stringResource(R.string.settings_required_action))
            }
          }
        }
      }
    } else {
      Text(stringResource(R.string.review_analyze_hint), style = MaterialTheme.typography.bodyMedium)
    }
    // 解析に使う認証方式の表示（ChatGPT のプランを使用中、など）。解析できる状態のときだけ出す。
    if (isSettingsComplete) AnalysisAuthMethodNotice(LocalSelectedAuthMethod.current)
    Button(
      onClick = onAnalyze,
      enabled = isSettingsComplete,
      modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.ANALYZE_BUTTON),
    ) {
      Text(stringResource(if (failure == null) R.string.review_analyze else R.string.review_retry))
    }
    // 裏を足した解析が失敗しても、表だけで読んだ前の結果は残っている（ADR 0016）。
    if (onRestorePreviousResult != null) {
      Text(stringResource(R.string.review_previous_result_hint), style = MaterialTheme.typography.bodyMedium)
      OutlinedButton(
        onClick = onRestorePreviousResult,
        modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.PREVIOUS_RESULT),
      ) {
        Text(stringResource(R.string.review_previous_result_action))
      }
    }
  }
}

/** 該当なし（AC18）。失敗とは色も文言も分け、名刺が得られなかった理由を示す。 */
@Composable
private fun NoCardsFound(enabled: Boolean, onClose: () -> Unit) {
  Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Card(
      modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.NO_CARDS_FOUND),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
      Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.review_no_cards_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.review_no_cards_body), style = MaterialTheme.typography.bodyMedium)
      }
    }
    Button(
      onClick = onClose,
      enabled = enabled,
      modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.SAVE_BUTTON),
    ) {
      Text(stringResource(R.string.review_no_cards_close))
    }
  }
}

@Composable
private fun Candidates(
  state: ReviewUiState.Reviewing,
  enabled: Boolean,
  onSelect: (index: Int, include: Boolean) -> Unit,
  onChooseDuplicate: (index: Int, choice: DuplicateChoice) -> Unit,
  onChooseEdit: (index: Int, field: CardField, useNewReading: Boolean) -> Unit,
  onSave: () -> Unit,
) {
  val review = state.review
  val pagerState = rememberPagerState { review.candidates.size }
  Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
      stringResource(R.string.review_page, pagerState.currentPage + 1, review.candidates.size),
      style = MaterialTheme.typography.labelLarge,
      modifier = Modifier.testTag(ReviewTestTags.PAGE_INDICATOR),
    )
    HorizontalPager(
      state = pagerState,
      pageSpacing = 16.dp,
      verticalAlignment = Alignment.Top,
      modifier = Modifier.weight(1f).fillMaxWidth().testTag(ReviewTestTags.PAGER),
    ) { index ->
      CandidatePage(
        index = index,
        review = review.candidates[index],
        selected = review.isSelected(index),
        enabled = enabled,
        onSelect = { onSelect(index, it) },
        duplicate = state.duplicates[index],
        duplicateChoice = state.duplicateChoice(index),
        onChooseDuplicate = { onChooseDuplicate(index, it) },
        editConflicts = state.editConflicts[index].orEmpty(),
        newReadings = state.newReadings[index].orEmpty(),
        onChooseEdit = { field, useNewReading -> onChooseEdit(index, field, useNewReading) },
      )
    }
    val count = review.selected.size
    Button(
      onClick = onSave,
      enabled = enabled,
      modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.SAVE_BUTTON),
    ) {
      Text(if (count == 0) stringResource(R.string.review_save_none) else stringResource(R.string.review_save, count))
    }
  }
}

@Composable
private fun CandidatePage(
  index: Int,
  review: CandidateReview,
  selected: Boolean,
  enabled: Boolean,
  onSelect: (Boolean) -> Unit,
  duplicate: DuplicateMatch? = null,
  duplicateChoice: DuplicateChoice? = null,
  onChooseDuplicate: (DuplicateChoice) -> Unit = {},
  editConflicts: List<EditConflict> = emptyList(),
  newReadings: Set<CardField> = emptySet(),
  onChooseEdit: (field: CardField, useNewReading: Boolean) -> Unit = { _, _ -> },
) {
  val attention = review.attention
  val colors = attentionColors(attention)
  Card(
    modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.candidate(index, attention)),
    border = colors?.let { BorderStroke(2.dp, it.content) },
  ) {
    Column(
      Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      val confirmable = review.candidate.isConfirmable
      Row(
        Modifier.fillMaxWidth()
          .toggleable(
            value = selected,
            enabled = enabled && confirmable,
            role = Role.Switch,
            onValueChange = onSelect,
          )
          .testTag(ReviewTestTags.toggle(index)),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(stringResource(R.string.review_include), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Switch(checked = selected, onCheckedChange = null, enabled = enabled && confirmable)
      }
      if (attention == Attention.Blocking) {
        Banner(stringResource(R.string.review_blocking), Attention.Blocking, ReviewTestTags.blockingNotice(index))
      }
      if (review.malformedEmails.isNotEmpty()) {
        Banner(stringResource(R.string.review_warning), Attention.Warning, ReviewTestTags.warningNotice(index))
      }
      if (review.sharesFn) {
        Banner(stringResource(R.string.review_same_fn), null, ReviewTestTags.sameFnNotice(index))
      }
      // 保存する候補にだけ、保存済みの名刺との重複（ADR 0019）を尋ねる。
      if (duplicate != null && duplicateChoice != null && selected) {
        DuplicateNotice(index, duplicate, duplicateChoice, enabled, onChooseDuplicate)
      }
      // 手で直した値と新しい読み取りが食い違う項目（ADR 0024）。保存する候補にだけ出す。
      if (editConflicts.isNotEmpty() && selected) {
        EditConflicts(index, editConflicts, newReadings, enabled, onChooseEdit)
      }
      Properties(index, review)
    }
  }
}

/** 手で直した値を残すか、新しい読み取りに替えるかを、項目ごとに選ばせる（ADR 0024）。既定は手で直した値。 */
@Composable
private fun EditConflicts(
  index: Int,
  conflicts: List<EditConflict>,
  newReadings: Set<CardField>,
  enabled: Boolean,
  onChoose: (field: CardField, useNewReading: Boolean) -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    shape = RoundedCornerShape(4.dp),
    modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.editConflicts(index)),
  ) {
    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(stringResource(R.string.edit_conflicts_title), style = MaterialTheme.typography.titleSmall)
      Text(stringResource(R.string.edit_conflicts_body), style = MaterialTheme.typography.bodySmall)
      val empty = stringResource(R.string.edit_conflict_empty)
      conflicts.forEach { conflict ->
        val useNew = conflict.field in newReadings
        Text(stringResource(conflict.field.label()), style = MaterialTheme.typography.labelLarge)
        Column(Modifier.selectableGroup()) {
          listOf(false to conflict.edited, true to conflict.read).forEach { (isNew, values) ->
            Row(
              Modifier.fillMaxWidth()
                .selectable(
                  selected = isNew == useNew,
                  enabled = enabled,
                  role = Role.RadioButton,
                  onClick = { onChoose(conflict.field, isNew) },
                )
                .padding(vertical = 6.dp)
                .testTag(ReviewTestTags.editChoice(index, conflict.field, isNew)),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              RadioButton(selected = isNew == useNew, onClick = null, enabled = enabled)
              val text = values.joinToString("\n").ifEmpty { empty }
              Text(
                stringResource(if (isNew) R.string.edit_conflict_new else R.string.edit_conflict_keep, text),
                style = MaterialTheme.typography.bodyMedium,
              )
            }
          }
        }
      }
    }
  }
}

/** 保存済みの名刺と同じ人かもしれないことを伝え、まとめるか別に保存するかを選ばせる（ADR 0019）。 */
@Composable
private fun DuplicateNotice(
  index: Int,
  match: DuplicateMatch,
  choice: DuplicateChoice,
  enabled: Boolean,
  onChoose: (DuplicateChoice) -> Unit,
) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    shape = RoundedCornerShape(4.dp),
    modifier = Modifier.fillMaxWidth().testTag(ReviewTestTags.duplicateNotice(index)),
  ) {
    Column(Modifier.padding(8.dp)) {
      val organization = match.card.details.org?.value
      Text(
        if (organization == null) {
          stringResource(R.string.duplicate_notice, match.card.fn.value)
        } else {
          stringResource(R.string.duplicate_notice_with_org, match.card.fn.value, organization)
        },
        style = MaterialTheme.typography.bodyMedium,
      )
      Text(duplicateReasonText(match.reasons), style = MaterialTheme.typography.bodySmall)
      Column(Modifier.selectableGroup()) {
        DuplicateChoice.entries.forEach { option ->
          Row(
            Modifier.fillMaxWidth()
              .selectable(selected = option == choice, enabled = enabled, role = Role.RadioButton, onClick = { onChoose(option) })
              .padding(vertical = 6.dp)
              .testTag(ReviewTestTags.duplicateChoice(index, option)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            RadioButton(selected = option == choice, onClick = null, enabled = enabled)
            Text(
              stringResource(
                when (option) {
                  DuplicateChoice.MergeWithNewAffiliation -> R.string.duplicate_merge_new
                  DuplicateChoice.MergeWithSavedAffiliation -> R.string.duplicate_merge_saved
                  DuplicateChoice.Separate -> R.string.duplicate_separate
                }
              ),
              style = MaterialTheme.typography.bodyMedium,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun Properties(index: Int, review: CandidateReview) {
  val candidate = review.candidate
  val details = candidate.details

  @Composable
  fun row(label: Int, field: CardField?, name: String, value: PropertyValue, position: Int = 0, attention: Attention = Attention.None) =
    PropertyRow(
      label = stringResource(label),
      value = value.value,
      attention = attention,
      tag = ReviewTestTags.property(index, name, position),
      fromQr = field != null && candidate.isFromQr(field, value),
    )

  @Composable
  fun rows(label: Int, field: CardField, name: String, values: List<PropertyValue>) =
    values.forEachIndexed { position, value -> row(label, field, name, value, position) }

  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    candidate.fn?.let { row(R.string.property_fn, CardField.Fn, "FN", it) }
      ?: PropertyRow(
        label = stringResource(R.string.property_fn),
        value = stringResource(R.string.review_empty_value),
        attention = Attention.Blocking,
        tag = ReviewTestTags.property(index, "FN"),
      )
    details.fnAlt?.let { row(R.string.property_fn_alt, null, "FN_ALT", it) }
    details.n?.let {
      PropertyRow(
        label = stringResource(R.string.property_n),
        value = nameParts(it.value),
        attention = Attention.None,
        tag = ReviewTestTags.property(index, "N"),
        fromQr = candidate.isFromQr(CardField.N, it),
      )
    }
    details.org?.let { row(R.string.property_org, CardField.Org, "ORG", it) }
    details.orgAlt?.let { row(R.string.property_org_alt, null, "ORG_ALT", it) }
    details.orgUnit?.let { row(R.string.property_org_unit, CardField.OrgUnit, "ORG_UNIT", it) }
    details.title?.let { row(R.string.property_title, CardField.Title, "TITLE", it) }
    rows(R.string.property_tel, CardField.Tel, "TEL", details.tel)
    rows(R.string.property_tel_cell, CardField.TelCell, "TEL_CELL", details.telCell)
    rows(R.string.property_fax, CardField.Fax, "FAX", details.fax)
    details.email.forEachIndexed { emailIndex, email ->
      row(
        R.string.property_email,
        CardField.Email,
        "EMAIL",
        email,
        emailIndex,
        attention = if (emailIndex in review.malformedEmails) Attention.Warning else Attention.None,
      )
    }
    details.adr?.let { row(R.string.property_adr, CardField.Adr, "ADR", it) }
    rows(R.string.property_url, CardField.Url, "URL", details.url)
    details.social.forEach { profile ->
      PropertyRow(
        stringResource(R.string.property_social),
        profile.service?.let { "${it.value}: ${profile.value.value}" } ?: profile.value.value,
      )
    }
    details.note?.let { row(R.string.property_note, null, "NOTE", it) }
  }
}

/** @param fromQr 値を QR コードから読んだ。値の横に「QR」の印を出す（ADR 0013）。 */
@Composable
internal fun PropertyRow(
  label: String,
  value: String,
  attention: Attention = Attention.None,
  tag: String? = null,
  fromQr: Boolean = false,
) {
  val colors = attentionColors(attention)
  Surface(
    color = colors?.container ?: Color.Transparent,
    contentColor = colors?.onContainer ?: MaterialTheme.colorScheme.onSurface,
    shape = RoundedCornerShape(4.dp),
    // 項目名と値を 1 つの読み上げ単位にする。
    modifier =
      Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.let { if (tag != null) it.testTag(tag) else it },
  ) {
    Row(
      Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalAlignment = Alignment.Top,
    ) {
      Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(PROPERTY_LABEL_WIDTH))
      Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
      if (fromQr) QrMark()
    }
  }
}

/** QR コードから読んだ値の印。 */
@Composable
private fun QrMark() {
  val description = stringResource(R.string.review_from_qr)
  Surface(
    color = MaterialTheme.colorScheme.tertiaryContainer,
    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    shape = RoundedCornerShape(4.dp),
    modifier = Modifier.semantics { contentDescription = description },
  ) {
    Text(
      stringResource(R.string.review_qr_mark),
      style = MaterialTheme.typography.labelSmall,
      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
    )
  }
}

/** [attention] が `null` なら色を付けない中立の注意（同名の警告）として出す。 */
@Composable
private fun Banner(text: String, attention: Attention?, tag: String) {
  val colors = attention?.let { attentionColors(it) }
  Surface(
    color = colors?.container ?: MaterialTheme.colorScheme.secondaryContainer,
    contentColor = colors?.onContainer ?: MaterialTheme.colorScheme.onSecondaryContainer,
    shape = RoundedCornerShape(4.dp),
    modifier = Modifier.fillMaxWidth().testTag(tag),
  ) {
    Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
  }
}

private data class AttentionColors(val container: Color, val onContainer: Color, val content: Color)

/** 黄と赤の色。注意がなければ `null`。 */
@Composable
private fun attentionColors(attention: Attention): AttentionColors? =
  when (attention) {
    Attention.None -> null
    Attention.Warning ->
      if (isSystemInDarkTheme()) {
        AttentionColors(Color(0xFF4D3D00), Color(0xFFFFE07A), Color(0xFFE3C14A))
      } else {
        AttentionColors(Color(0xFFFFF1B8), Color(0xFF3D3000), Color(0xFFB08A00))
      }
    Attention.Blocking ->
      AttentionColors(
        MaterialTheme.colorScheme.errorContainer,
        MaterialTheme.colorScheme.onErrorContainer,
        MaterialTheme.colorScheme.error,
      )
  }

@Composable
private fun Centered(content: @Composable () -> Unit) {
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Message(text: String) {
  Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
}

private val IMAGE_SIZE = 720.dp
private val IMAGE_MAX_HEIGHT = 220.dp
private val PROPERTY_LABEL_WIDTH = 72.dp

object ReviewTestTags {
  const val BACK = "review_back"
  const val IMAGE = "review_image"
  const val BACK_IMAGE = "review_back_image"
  const val ADD_BACK = "review_add_back"
  const val REPLACES_NOTICE = "review_replaces_notice"
  const val ANALYZE_BUTTON = "review_analyze_button"
  const val PREVIOUS_RESULT = "review_previous_result"

  fun editConflicts(index: Int) = "review_edit_conflicts_$index"

  fun editChoice(index: Int, field: CardField, useNewReading: Boolean) =
    "review_edit_choice_${index}_${field.name}_${if (useNewReading) "new" else "kept"}"
  const val ANALYZING = "review_analyzing"
  const val FAILURE = "review_failure"
  const val FAILURE_OPEN_SETTINGS = "review_failure_open_settings"
  const val FAILURE_OPEN_USAGE = "review_failure_open_usage"
  const val NO_CARDS_FOUND = "review_no_cards_found"
  const val PAGER = "review_pager"
  const val PAGE_INDICATOR = "review_page_indicator"
  const val SAVE_BUTTON = "review_save_button"

  /** 候補のカード。注意の段階を含めて、色の段階をテストで確かめられるようにする。 */
  fun candidate(index: Int, attention: Attention) = "review_candidate_${index}_${attention.name}"

  fun toggle(index: Int) = "review_toggle_$index"

  fun blockingNotice(index: Int) = "review_blocking_$index"

  fun warningNotice(index: Int) = "review_warning_$index"

  fun sameFnNotice(index: Int) = "review_same_fn_$index"

  fun duplicateNotice(index: Int) = "review_duplicate_$index"

  fun duplicateChoice(index: Int, choice: DuplicateChoice) = "review_duplicate_${index}_${choice.name}"

  /** 項目の行。`EMAIL` のように複数ある項目は [position] で区別する。 */
  fun property(index: Int, name: String, position: Int = 0) = "review_property_${index}_${name}_$position"
}

private val PREVIEW_HASH = ContentHash("0".repeat(64))

private val PREVIEW_REVIEW =
  ReadResultReview.of(
    listOf(
      Candidate.fromRaw(
        PREVIEW_HASH,
        "山田 太郎",
        CardDetails.fromRaw(fnAlt = "Taro Yamada", org = "株式会社サンプル商事", title = "営業部 部長", email = listOf("taro@@example")),
      ),
      Candidate.fromRaw(PREVIEW_HASH, null, CardDetails.fromRaw(org = "架空大学")),
      Candidate.fromRaw(PREVIEW_HASH, "山田 太郎", CardDetails(org = PropertyValue.of("Example Inc."))),
    )
  )

private val PREVIEW_QR_REVIEW =
  ReadResultReview.of(
    listOf(
      Candidate.fromRaw(
          PREVIEW_HASH,
          "検証 花子",
          CardDetails.fromRaw(org = "株式会社見本システムズ", telCell = listOf("090-0000-0000"), email = listOf("hanako@example.com")),
        )
        .let { candidate ->
          candidate.copy(
            qrValues =
              setOf(
                QrValue(CardField.Fn, candidate.fn!!),
                QrValue(CardField.TelCell, candidate.details.telCell.single()),
                QrValue(CardField.Email, candidate.details.email.single()),
              )
          )
        }
    )
  )

@Preview(showBackground = true)
@Composable
private fun ReviewScreenCandidatesPreview() {
  YosugaTheme {
    ReviewScreen(
      title = "card-a.jpg",
      state = ReviewUiState.Reviewing(PREVIEW_REVIEW),
      isSettingsComplete = true,
      onBack = {},
      onOpenSettings = {},
      onAnalyze = {},
      onSelect = { _, _ -> },
      onSave = {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun ReviewScreenQrPreview() {
  YosugaTheme {
    ReviewScreen(
      title = "card-qr.jpg",
      state = ReviewUiState.Reviewing(PREVIEW_QR_REVIEW),
      isSettingsComplete = true,
      onBack = {},
      onOpenSettings = {},
      onAnalyze = {},
      onSelect = { _, _ -> },
      onSave = {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun ReviewScreenNotAnalyzedPreview() {
  YosugaTheme {
    ReviewScreen(
      title = "card-a.jpg",
      state = ReviewUiState.NotAnalyzed(),
      isSettingsComplete = false,
      onBack = {},
      onOpenSettings = {},
      onAnalyze = {},
      onSelect = { _, _ -> },
      onSave = {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun ReviewScreenUsageLimitPreview() {
  YosugaTheme {
    ReviewScreen(
      title = "card-a.jpg",
      state = ReviewUiState.NotAnalyzed(Failure.Analysis(AnalysisFailure.UsageLimitReached)),
      isSettingsComplete = true,
      onBack = {},
      onOpenSettings = {},
      onAnalyze = {},
      onSelect = { _, _ -> },
      onSave = {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun ReviewScreenNoCardsPreview() {
  YosugaTheme {
    ReviewScreen(
      title = "card-a.jpg",
      state = ReviewUiState.Reviewing(ReadResultReview.of(emptyList())),
      isSettingsComplete = true,
      onBack = {},
      onOpenSettings = {},
      onAnalyze = {},
      onSelect = { _, _ -> },
      onSave = {},
    )
  }
}
