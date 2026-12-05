package com.yutakobayashi.yosuga.ui.duplicates

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.data.card.DuplicateFinder
import com.yutakobayashi.yosuga.domain.AffiliationSource
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.CardMerge
import com.yutakobayashi.yosuga.domain.DuplicatePair
import com.yutakobayashi.yosuga.domain.DuplicateReason
import com.yutakobayashi.yosuga.domain.DuplicateStrength
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.Uid
import com.yutakobayashi.yosuga.ui.common.duplicateReasonText
import com.yutakobayashi.yosuga.ui.detail.CopiedImageLoader
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 同じ人かもしれない名刺の 1 組と、それぞれの名刺画像の複製。 */
data class DuplicateItem(val pair: DuplicatePair, val firstFile: File?, val secondFile: File?)

/**
 * 保存済みの名刺どうしで、同じ人かもしれない組を並べ、まとめるか「別の人」と答える（ADR 0019）。
 *
 * まとめるときは、先に保存した名刺（組の 1 件目）を残す。連絡先と同期していても、同じ `UID` の連絡先が残る。
 */
class DuplicatesViewModel(
  private val cards: CardRepository,
  private val finder: DuplicateFinder = DuplicateFinder(cards),
) : ViewModel() {
  private val _pairs = MutableStateFlow<List<DuplicateItem>?>(null)

  /** 同じ人かもしれない組。読み込む前は `null`。 */
  val pairs: StateFlow<List<DuplicateItem>?> = _pairs.asStateFlow()

  private var working = false

  fun refresh() {
    viewModelScope.launch { load() }
  }

  private suspend fun load() {
    val files = cards.savedImages().flatMap { saved -> saved.cards.map { it.uid to cards.file(saved.image) } }.toMap()
    _pairs.value = finder.pairs().map { DuplicateItem(it, files[it.first.uid], files[it.second.uid]) }
  }

  /** [pair] の 2 件をまとめる。会社・部署・役職・住所・固定電話は [affiliation] の側のものにする。 */
  fun merge(pair: DuplicatePair, affiliation: AffiliationSource) = act {
    cards.mergeCards(CardMerge.merge(pair.first, pair.second, affiliation, DuplicateFinder::phoneKey), pair.second.uid)
  }

  /** [pair] は別の人だと覚え、以後は候補に出さない。 */
  fun keepSeparate(pair: DuplicatePair) = act { cards.keepSeparate(pair.first.uid, pair.second.uid) }

  /** 1 つずつ実行し、終わったら組を読み直す。まとめると、ほかの組の名刺が変わることがあるため。 */
  private fun act(block: suspend () -> Unit) {
    if (working) return
    working = true
    viewModelScope.launch {
      try {
        block()
        load()
      } finally {
        working = false
      }
    }
  }
}

@Composable
fun DuplicatesScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
  val container = LocalContext.current.appContainer
  val viewModel: DuplicatesViewModel = viewModel { DuplicatesViewModel(container.cardRepository) }
  val pairs by viewModel.pairs.collectAsStateWithLifecycle()
  LifecycleResumeEffect(viewModel) {
    viewModel.refresh()
    onPauseOrDispose {}
  }
  val loader = container.copiedImages
  DuplicatesScreen(
    pairs = pairs,
    onBack = onBack,
    onMerge = viewModel::merge,
    onKeepSeparate = viewModel::keepSeparate,
    loadImage = { file, sizePx -> loader.load(file, sizePx) },
    modifier = modifier,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DuplicatesScreen(
  pairs: List<DuplicateItem>?,
  onBack: () -> Unit,
  onMerge: (DuplicatePair, AffiliationSource) -> Unit,
  onKeepSeparate: (DuplicatePair) -> Unit,
  modifier: Modifier = Modifier,
  loadImage: CopiedImageLoader = { _, _ -> null },
) {
  // まとめると元に戻せないので、確かめてから実行する。
  var confirming by remember { mutableStateOf<Pair<DuplicatePair, AffiliationSource>?>(null) }
  confirming?.let { (pair, affiliation) ->
    AlertDialog(
      onDismissRequest = { confirming = null },
      modifier = Modifier.testTag(DuplicatesTestTags.DIALOG),
      title = { Text(stringResource(R.string.duplicates_confirm_title)) },
      text = { Text(stringResource(R.string.duplicates_confirm_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirming = null
            onMerge(pair, affiliation)
          },
          modifier = Modifier.testTag(DuplicatesTestTags.CONFIRM),
        ) {
          Text(stringResource(R.string.duplicates_merge))
        }
      },
      dismissButton = {
        TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.detail_delete_cancel)) }
      },
    )
  }
  Scaffold(
    modifier = modifier,
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.duplicates_title)) },
        navigationIcon = {
          TextButton(onClick = onBack, modifier = Modifier.testTag(DuplicatesTestTags.BACK)) {
            Text(stringResource(R.string.action_back))
          }
        },
      )
    },
  ) { innerPadding ->
    Box(Modifier.padding(innerPadding).fillMaxSize()) {
      when {
        pairs == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        pairs.isEmpty() ->
          Text(
            stringResource(R.string.duplicates_empty),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(16.dp).testTag(DuplicatesTestTags.EMPTY),
          )
        else ->
          LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag(DuplicatesTestTags.LIST),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            itemsIndexed(pairs, key = { _, item -> "${item.pair.first.uid}/${item.pair.second.uid}" }) { index, item ->
              PairCard(
                index,
                item,
                onMerge = { confirming = item.pair to it },
                onKeepSeparate = { onKeepSeparate(item.pair) },
                loadImage,
              )
            }
          }
      }
    }
  }
}

@Composable
private fun PairCard(
  index: Int,
  item: DuplicateItem,
  onMerge: (AffiliationSource) -> Unit,
  onKeepSeparate: () -> Unit,
  loadImage: CopiedImageLoader,
) {
  val pair = item.pair
  Card(Modifier.fillMaxWidth().testTag(DuplicatesTestTags.pair(index))) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
        stringResource(
          if (pair.strength == DuplicateStrength.Likely) R.string.duplicates_likely else R.string.duplicates_possible,
          duplicateReasonText(pair.reasons),
        ),
        style = MaterialTheme.typography.labelLarge,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Side(R.string.duplicates_first, pair.first, item.firstFile, loadImage, Modifier.weight(1f))
        Side(R.string.duplicates_second, pair.second, item.secondFile, loadImage, Modifier.weight(1f))
      }
      // 会社や役職が違うときだけ、どちらを残すかを選ばせる。
      if (pair.first.details.affiliation() == pair.second.details.affiliation()) {
        Button(
          onClick = { onMerge(AffiliationSource.Existing) },
          modifier = Modifier.fillMaxWidth().testTag(DuplicatesTestTags.merge(index, AffiliationSource.Existing)),
        ) {
          Text(stringResource(R.string.duplicates_merge))
        }
      } else {
        Button(
          onClick = { onMerge(AffiliationSource.Existing) },
          modifier = Modifier.fillMaxWidth().testTag(DuplicatesTestTags.merge(index, AffiliationSource.Existing)),
        ) {
          Text(stringResource(R.string.duplicates_merge_first))
        }
        Button(
          onClick = { onMerge(AffiliationSource.Incoming) },
          modifier = Modifier.fillMaxWidth().testTag(DuplicatesTestTags.merge(index, AffiliationSource.Incoming)),
        ) {
          Text(stringResource(R.string.duplicates_merge_second))
        }
      }
      OutlinedButton(
        onClick = onKeepSeparate,
        modifier = Modifier.fillMaxWidth().testTag(DuplicatesTestTags.separate(index)),
      ) {
        Text(stringResource(R.string.duplicates_separate))
      }
    }
  }
}

/** まとめるときに片方を選ぶ項目。 */
private fun CardDetails.affiliation() = listOf(org, orgAlt, orgUnit, title, tel, fax, adr)

@Composable
private fun Side(label: Int, card: Card, file: File?, loadImage: CopiedImageLoader, modifier: Modifier = Modifier) {
  val sizePx = with(LocalDensity.current) { 160.dp.roundToPx() }
  val thumbnail by produceState<ImageBitmap?>(null, file, sizePx) { value = file?.let { loadImage(it, sizePx) } }
  Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Box(
      Modifier.fillMaxWidth()
        .aspectRatio(4f / 3f)
        .clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
      thumbnail?.let {
        Image(
          it,
          contentDescription = stringResource(R.string.review_image_description),
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize(),
        )
      }
    }
    Text(card.fn.value, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    listOfNotNull(card.details.org, card.details.orgUnit, card.details.title).forEach {
      Text(it.value, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
  }
}

object DuplicatesTestTags {
  const val BACK = "duplicates_back"
  const val LIST = "duplicates_list"
  const val EMPTY = "duplicates_empty"
  const val DIALOG = "duplicates_dialog"
  const val CONFIRM = "duplicates_confirm"

  fun pair(index: Int) = "duplicates_pair_$index"

  fun merge(index: Int, affiliation: AffiliationSource) = "duplicates_merge_${index}_${affiliation.name}"

  fun separate(index: Int) = "duplicates_separate_$index"
}

@Preview(showBackground = true)
@Composable
private fun DuplicatesScreenPreview() {
  fun card(id: Long, org: String, title: String) =
    Card.of(Uid(UUID(0, id)), PropertyValue.of("山田 太郎")!!, CardDetails.fromRaw(org = org, title = title))
  YosugaTheme {
    DuplicatesScreen(
      pairs =
        listOf(
          DuplicateItem(
            DuplicatePair(
              card(1, "株式会社サンプル商事", "課長"),
              card(2, "株式会社見本システムズ", "部長"),
              DuplicateStrength.Likely,
              setOf(DuplicateReason.MobilePhone, DuplicateReason.Name),
            ),
            null,
            null,
          )
        ),
      onBack = {},
      onMerge = { _, _ -> },
      onKeepSeparate = {},
    )
  }
}
