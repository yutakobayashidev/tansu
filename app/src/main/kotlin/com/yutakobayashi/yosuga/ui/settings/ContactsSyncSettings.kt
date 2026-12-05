package com.yutakobayashi.yosuga.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.appContainer
import com.yutakobayashi.yosuga.data.contacts.AddressBook
import com.yutakobayashi.yosuga.data.contacts.ContactsSync
import com.yutakobayashi.yosuga.data.contacts.ContactsSyncStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 同期先を選ぶ途中の状態。 */
sealed interface AddressBookChoice {
  data object Hidden : AddressBookChoice

  /** 選べるアドレス帳が無い。同期アプリの用意を案内する。 */
  data object NoneAvailable : AddressBookChoice

  data class Choose(val books: List<AddressBook>) : AddressBookChoice
}

/** 連絡先との同期（ADR 0018）の設定。同期先を選び、同期の結果を出す。 */
class ContactsSyncViewModel(private val sync: ContactsSync) : ViewModel() {
  val addressBook: StateFlow<AddressBook?> = sync.addressBook
  val status: StateFlow<ContactsSyncStatus> = sync.status

  private val _choice = MutableStateFlow<AddressBookChoice>(AddressBookChoice.Hidden)
  val choice: StateFlow<AddressBookChoice> = _choice.asStateFlow()

  private val _isPermissionDenied = MutableStateFlow(false)

  /** 連絡先の権限を断られた。端末の設定で許可するよう案内する。 */
  val isPermissionDenied: StateFlow<Boolean> = _isPermissionDenied.asStateFlow()

  private val _isWorking = MutableStateFlow(false)
  val isWorking: StateFlow<Boolean> = _isWorking.asStateFlow()

  /** 連絡先の権限をもらえた。選べるアドレス帳を出す。 */
  fun onPermissionDenied() {
    _isPermissionDenied.value = true
  }

  fun onPermissionGranted() {
    _isPermissionDenied.value = false
    viewModelScope.launch {
      val books = sync.addressBooks()
      _choice.value = if (books.isEmpty()) AddressBookChoice.NoneAvailable else AddressBookChoice.Choose(books)
    }
  }

  fun onChoiceDismissed() {
    _choice.value = AddressBookChoice.Hidden
  }

  /** 同期先を選ぶ。`null` なら同期をやめる。書いた連絡先は消さない。 */
  fun select(book: AddressBook?) {
    _choice.value = AddressBookChoice.Hidden
    work { sync.selectAddressBook(book) }
  }

  fun syncNow() = work { sync.sync() }

  /** 連絡先の側で編集された名刺も、yosuga の内容で上書きする。 */
  fun overwriteEdited() = work { sync.sync(overwriteEdited = true) }

  private fun work(block: suspend () -> Unit) {
    if (_isWorking.value) return
    _isWorking.value = true
    viewModelScope.launch {
      try {
        block()
      } finally {
        _isWorking.value = false
      }
    }
  }
}

/** 設定画面の「連絡先との同期」。 */
@Composable
fun ContactsSyncSettings(modifier: Modifier = Modifier) {
  val container = LocalContext.current.appContainer
  val viewModel: ContactsSyncViewModel = viewModel { ContactsSyncViewModel(container.contactsSync) }
  val addressBook by viewModel.addressBook.collectAsStateWithLifecycle()
  val status by viewModel.status.collectAsStateWithLifecycle()
  val choice by viewModel.choice.collectAsStateWithLifecycle()
  val isWorking by viewModel.isWorking.collectAsStateWithLifecycle()
  val requestPermission =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
      if (granted.values.all { it }) viewModel.onPermissionGranted() else viewModel.onPermissionDenied()
    }
  val isPermissionDenied by viewModel.isPermissionDenied.collectAsStateWithLifecycle()
  ContactsSyncSettings(
    addressBook = addressBook,
    status = status,
    choice = choice,
    isWorking = isWorking,
    isPermissionDenied = isPermissionDenied,
    // 権限を持っていれば、求める画面は出ずにそのまま結果が返る。
    onChoose = { requestPermission.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)) },
    onSelect = viewModel::select,
    onDismissChoice = viewModel::onChoiceDismissed,
    onSyncNow = viewModel::syncNow,
    onOverwriteEdited = viewModel::overwriteEdited,
    modifier = modifier,
  )
}

@Composable
internal fun ContactsSyncSettings(
  addressBook: AddressBook?,
  status: ContactsSyncStatus,
  choice: AddressBookChoice,
  isWorking: Boolean,
  onChoose: () -> Unit,
  onSelect: (AddressBook?) -> Unit,
  onDismissChoice: () -> Unit,
  onSyncNow: () -> Unit,
  onOverwriteEdited: () -> Unit,
  modifier: Modifier = Modifier,
  isPermissionDenied: Boolean = false,
) {
  Column(modifier.testTag(ContactsSyncTestTags.SECTION), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(stringResource(R.string.contacts_sync_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.contacts_sync_body), style = MaterialTheme.typography.bodyMedium)
    if (isPermissionDenied) {
      Text(
        stringResource(R.string.contacts_sync_permission_denied),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag(ContactsSyncTestTags.PERMISSION_DENIED),
      )
    }
    if (addressBook == null) {
      OutlinedButton(onClick = onChoose, enabled = !isWorking, modifier = Modifier.testTag(ContactsSyncTestTags.CHOOSE)) {
        Text(stringResource(R.string.contacts_sync_choose))
      }
    } else {
      Text(
        stringResource(R.string.contacts_sync_target, addressBook.name),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag(ContactsSyncTestTags.TARGET),
      )
      statusMessage(status)?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(ContactsSyncTestTags.STATUS))
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onSyncNow, enabled = !isWorking, modifier = Modifier.testTag(ContactsSyncTestTags.SYNC_NOW)) {
          Text(stringResource(R.string.contacts_sync_now))
        }
        OutlinedButton(onClick = { onSelect(null) }, enabled = !isWorking, modifier = Modifier.testTag(ContactsSyncTestTags.STOP)) {
          Text(stringResource(R.string.contacts_sync_stop))
        }
      }
      if (status is ContactsSyncStatus.Done && status.edited > 0) {
        OutlinedButton(onClick = onOverwriteEdited, enabled = !isWorking, modifier = Modifier.testTag(ContactsSyncTestTags.OVERWRITE)) {
          Text(stringResource(R.string.contacts_sync_overwrite))
        }
      }
      if (status == ContactsSyncStatus.PermissionRequired || status == ContactsSyncStatus.AddressBookMissing) {
        OutlinedButton(onClick = onChoose, enabled = !isWorking) { Text(stringResource(R.string.contacts_sync_choose_again)) }
      }
    }
  }
  when (choice) {
    AddressBookChoice.Hidden -> Unit
    AddressBookChoice.NoneAvailable ->
      AlertDialog(
        onDismissRequest = onDismissChoice,
        modifier = Modifier.testTag(ContactsSyncTestTags.NONE_AVAILABLE),
        title = { Text(stringResource(R.string.contacts_sync_none_title)) },
        text = { Text(stringResource(R.string.contacts_sync_none_body)) },
        confirmButton = { TextButton(onClick = onDismissChoice) { Text(stringResource(R.string.capture_ok)) } },
      )
    is AddressBookChoice.Choose ->
      AlertDialog(
        onDismissRequest = onDismissChoice,
        title = { Text(stringResource(R.string.contacts_sync_choose)) },
        text = {
          Column {
            choice.books.forEach { book ->
              Row(
                Modifier.fillMaxWidth()
                  .selectable(selected = book == addressBook, role = Role.RadioButton, onClick = { onSelect(book) })
                  .testTag(ContactsSyncTestTags.book(book.name)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                RadioButton(selected = book == addressBook, onClick = null)
                Text(book.name)
              }
            }
          }
        },
        confirmButton = { TextButton(onClick = onDismissChoice) { Text(stringResource(R.string.capture_cancel)) } },
      )
  }
}

@Composable
private fun statusMessage(status: ContactsSyncStatus): String? =
  when (status) {
    ContactsSyncStatus.Disabled, ContactsSyncStatus.Idle -> null
    ContactsSyncStatus.PermissionRequired -> stringResource(R.string.contacts_sync_permission_required)
    ContactsSyncStatus.AddressBookMissing -> stringResource(R.string.contacts_sync_book_missing)
    ContactsSyncStatus.Failed -> stringResource(R.string.contacts_sync_failed)
    is ContactsSyncStatus.Done ->
      listOfNotNull(
          pluralStringResource(R.plurals.contacts_sync_synced, status.synced, status.synced),
          if (status.edited > 0) {
            pluralStringResource(R.plurals.contacts_sync_edited, status.edited, status.edited) +
              status.editedNames.joinToString(separator = "") { "\n・$it" }
          } else {
            null
          },
          if (status.removed > 0) pluralStringResource(R.plurals.contacts_sync_removed, status.removed, status.removed) else null,
        )
        .joinToString("\n")
  }

object ContactsSyncTestTags {
  const val SECTION = "contacts_sync_section"
  const val CHOOSE = "contacts_sync_choose"
  const val TARGET = "contacts_sync_target"
  const val STATUS = "contacts_sync_status"
  const val SYNC_NOW = "contacts_sync_now"
  const val STOP = "contacts_sync_stop"
  const val OVERWRITE = "contacts_sync_overwrite"
  const val NONE_AVAILABLE = "contacts_sync_none_available"
  const val PERMISSION_DENIED = "contacts_sync_permission_denied"

  fun book(name: String) = "contacts_sync_book_$name"
}
