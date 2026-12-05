package com.yutakobayashi.yosuga.ui.edit

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.domain.Uid

@Composable
fun EditCardScreen(uid: Uid, onBack: () -> Unit, modifier: Modifier = Modifier) {
  val container = LocalContext.current.appContainer
  val viewModel: EditCardViewModel = viewModel { EditCardViewModel(uid, container.cardRepository) }
  val state by viewModel.state.collectAsStateWithLifecycle()
  LaunchedEffect(state) { if (state == EditCardUiState.Done) onBack() }
  EditCardScreen(state = state, onBack = onBack, onChange = viewModel::update, onSave = viewModel::save, modifier = modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditCardScreen(
  state: EditCardUiState,
  onBack: () -> Unit,
  onChange: (CardForm) -> Unit,
  onSave: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Scaffold(
    modifier = modifier,
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.edit_title)) },
        navigationIcon = {
          TextButton(onClick = onBack, modifier = Modifier.testTag(EditCardTestTags.CANCEL)) {
            Text(stringResource(R.string.edit_cancel))
          }
        },
      )
    },
  ) { innerPadding ->
    Box(Modifier.padding(innerPadding).fillMaxSize().imePadding()) {
      when (state) {
        EditCardUiState.Loading,
        EditCardUiState.Done -> CircularProgressIndicator(Modifier.align(Alignment.Center))
        EditCardUiState.Missing ->
          Text(
            stringResource(R.string.edit_missing),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(16.dp).testTag(EditCardTestTags.MISSING),
          )
        is EditCardUiState.Editing -> Form(state, onChange, onSave)
      }
    }
  }
}

@Composable
private fun Form(state: EditCardUiState.Editing, onChange: (CardForm) -> Unit, onSave: () -> Unit) {
  val form = state.form
  val enabled = !state.isSaving
  Column(
    Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(stringResource(R.string.edit_reanalysis_hint), style = MaterialTheme.typography.bodySmall)
    Field(R.string.property_fn, "FN", form.fn, enabled, isError = form.fn.isBlank()) { onChange(form.copy(fn = it)) }
    if (form.fn.isBlank()) {
      Text(
        stringResource(R.string.edit_fn_required),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag(EditCardTestTags.FN_REQUIRED),
      )
    }
    Field(R.string.property_fn_alt, "FN_ALT", form.fnAlt, enabled) { onChange(form.copy(fnAlt = it)) }
    Field(R.string.edit_family_name, "FAMILY", form.familyName, enabled) { onChange(form.copy(familyName = it)) }
    Field(R.string.edit_given_name, "GIVEN", form.givenName, enabled) { onChange(form.copy(givenName = it)) }
    Field(R.string.property_org, "ORG", form.org, enabled) { onChange(form.copy(org = it)) }
    Field(R.string.property_org_alt, "ORG_ALT", form.orgAlt, enabled) { onChange(form.copy(orgAlt = it)) }
    Field(R.string.property_org_unit, "ORG_UNIT", form.orgUnit, enabled) { onChange(form.copy(orgUnit = it)) }
    Field(R.string.property_title, "TITLE", form.title, enabled) { onChange(form.copy(title = it)) }
    Text(stringResource(R.string.edit_multiple_hint), style = MaterialTheme.typography.bodySmall)
    Field(R.string.property_tel, "TEL", form.tel, enabled, lines = true, keyboard = KeyboardType.Phone) {
      onChange(form.copy(tel = it))
    }
    Field(R.string.property_tel_cell, "TEL_CELL", form.telCell, enabled, lines = true, keyboard = KeyboardType.Phone) {
      onChange(form.copy(telCell = it))
    }
    Field(R.string.property_fax, "FAX", form.fax, enabled, lines = true, keyboard = KeyboardType.Phone) {
      onChange(form.copy(fax = it))
    }
    Field(R.string.property_email, "EMAIL", form.email, enabled, lines = true, keyboard = KeyboardType.Email) {
      onChange(form.copy(email = it))
    }
    Field(R.string.property_url, "URL", form.url, enabled, lines = true, keyboard = KeyboardType.Uri) {
      onChange(form.copy(url = it))
    }
    Field(R.string.property_adr, "ADR", form.adr, enabled) { onChange(form.copy(adr = it)) }
    Field(R.string.property_note, "NOTE", form.note, enabled, lines = true) { onChange(form.copy(note = it)) }
    Button(
      onClick = onSave,
      enabled = state.canSave,
      modifier = Modifier.fillMaxWidth().testTag(EditCardTestTags.SAVE),
    ) {
      Text(stringResource(R.string.edit_save))
    }
  }
}

@Composable
private fun Field(
  @StringRes label: Int,
  name: String,
  value: String,
  enabled: Boolean,
  lines: Boolean = false,
  isError: Boolean = false,
  keyboard: KeyboardType = KeyboardType.Text,
  onChange: (String) -> Unit,
) {
  OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(stringResource(label)) },
    enabled = enabled,
    isError = isError,
    singleLine = !lines,
    minLines = if (lines) 2 else 1,
    keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    modifier = Modifier.fillMaxWidth().testTag(EditCardTestTags.field(name)),
  )
}

object EditCardTestTags {
  const val CANCEL = "edit_cancel"
  const val SAVE = "edit_save"
  const val MISSING = "edit_missing"
  const val FN_REQUIRED = "edit_fn_required"

  fun field(name: String) = "edit_field_$name"
}
