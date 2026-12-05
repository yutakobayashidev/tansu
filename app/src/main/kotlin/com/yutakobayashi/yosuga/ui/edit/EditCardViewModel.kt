package com.yutakobayashi.yosuga.ui.edit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yutakobayashi.yosuga.data.card.CardRepository
import com.yutakobayashi.yosuga.domain.Card
import com.yutakobayashi.yosuga.domain.CardDetails
import com.yutakobayashi.yosuga.domain.PropertyValue
import com.yutakobayashi.yosuga.domain.Uid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 名刺の項目を、入力欄の文字列として持つ（ADR 0024）。
 *
 * 複数持てる項目は、1 行に 1 つずつ書く。`N` は姓と名だけを入力欄にし、ほかの要素（ミドルネーム・敬称・接尾辞）は
 * もとの値を保つ。SNS は編集の対象にせず、もとの値を保つ。
 */
data class CardForm(
  val fn: String = "",
  val fnAlt: String = "",
  val familyName: String = "",
  val givenName: String = "",
  val org: String = "",
  val orgAlt: String = "",
  val orgUnit: String = "",
  val title: String = "",
  val tel: String = "",
  val telCell: String = "",
  val fax: String = "",
  val email: String = "",
  val adr: String = "",
  val url: String = "",
  val note: String = "",
) {
  /** [original] の `UID`・SNS・`N` の残りの要素を保ち、入力欄の値で名刺を作る。氏名が空なら `null`。 */
  fun toCard(original: Card): Card? {
    val name = PropertyValue.of(fn.trim()) ?: return null
    val rest = original.details.n?.value?.split(';').orEmpty().drop(2)
    val parts = listOf(familyName.trim(), givenName.trim()) + List(3) { rest.getOrNull(it).orEmpty() }
    val n = if (parts.all { it.isEmpty() }) null else parts.joinToString(";")
    val details =
      CardDetails.fromRaw(
          fnAlt = fnAlt.trim(),
          n = n,
          org = org.trim(),
          orgAlt = orgAlt.trim(),
          orgUnit = orgUnit.trim(),
          title = title.trim(),
          tel = lines(tel),
          telCell = lines(telCell),
          fax = lines(fax),
          email = lines(email),
          adr = adr.trim(),
          url = lines(url),
          note = note.trim(),
        )
        .copy(social = original.details.social)
    return Card.of(original.uid, name, details)
  }

  companion object {
    fun of(card: Card): CardForm {
      val details = card.details
      val n = details.n?.value?.split(';').orEmpty()
      return CardForm(
        fn = card.fn.value,
        fnAlt = details.fnAlt?.value.orEmpty(),
        familyName = n.getOrNull(0).orEmpty(),
        givenName = n.getOrNull(1).orEmpty(),
        org = details.org?.value.orEmpty(),
        orgAlt = details.orgAlt?.value.orEmpty(),
        orgUnit = details.orgUnit?.value.orEmpty(),
        title = details.title?.value.orEmpty(),
        tel = details.tel.joinToString("\n") { it.value },
        telCell = details.telCell.joinToString("\n") { it.value },
        fax = details.fax.joinToString("\n") { it.value },
        email = details.email.joinToString("\n") { it.value },
        adr = details.adr?.value.orEmpty(),
        url = details.url.joinToString("\n") { it.value },
        note = details.note?.value.orEmpty(),
      )
    }

    private fun lines(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
  }
}

sealed interface EditCardUiState {
  data object Loading : EditCardUiState

  /** 名刺が見つからなかった（削除された）。 */
  data object Missing : EditCardUiState

  data class Editing(val form: CardForm, val isSaving: Boolean = false) : EditCardUiState {
    /** 氏名が空なら保存できない。確定した名刺は `FN` を必ず持つ。 */
    val canSave: Boolean get() = form.fn.isNotBlank() && !isSaving
  }

  /** 保存を終えた。画面を閉じる。 */
  data object Done : EditCardUiState
}

/** 保存済みの名刺 1 件の項目を、手で直す（ADR 0024）。 */
class EditCardViewModel(private val uid: Uid, private val cards: CardRepository) : ViewModel() {
  private val _state = MutableStateFlow<EditCardUiState>(EditCardUiState.Loading)
  val state: StateFlow<EditCardUiState> = _state.asStateFlow()

  private var original: Card? = null

  init {
    viewModelScope.launch {
      val card = cards.card(uid)
      original = card
      _state.value = if (card == null) EditCardUiState.Missing else EditCardUiState.Editing(CardForm.of(card))
    }
  }

  fun update(form: CardForm) {
    val current = _state.value as? EditCardUiState.Editing ?: return
    if (current.isSaving) return
    _state.value = current.copy(form = form)
  }

  /** 入力欄の値で名刺を書き換える。値が変わった項目は、手で直した項目として覚える。 */
  fun save() {
    val current = _state.value as? EditCardUiState.Editing ?: return
    val card = original?.let(current.form::toCard) ?: return
    if (!current.canSave) return
    _state.value = current.copy(isSaving = true)
    viewModelScope.launch {
      _state.value = if (cards.editCard(card)) EditCardUiState.Done else EditCardUiState.Missing
    }
  }
}
