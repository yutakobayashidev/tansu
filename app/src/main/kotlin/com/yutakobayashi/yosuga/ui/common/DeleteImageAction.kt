package com.yutakobayashi.yosuga.ui.common

import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.folder.ImageDeletion

/**
 * フォルダの画像ごと名刺を完全に削除する操作（ADR 0016）。上部のバーに置く。
 *
 * 元に戻せないので、押したら確認を出し、確認で [onConfirm] を呼ぶ。
 */
@Composable
fun DeleteImageAction(enabled: Boolean, onConfirm: () -> Unit, modifier: Modifier = Modifier) {
  var confirming by rememberSaveable { mutableStateOf(false) }
  TextButton(
    onClick = { confirming = true },
    enabled = enabled,
    modifier = modifier.testTag(DeleteImageTestTags.ACTION),
  ) {
    Text(stringResource(R.string.image_delete_action), color = if (enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
  }
  if (confirming) {
    AlertDialog(
      onDismissRequest = { confirming = false },
      modifier = Modifier.testTag(DeleteImageTestTags.DIALOG),
      title = { Text(stringResource(R.string.image_delete_title)) },
      text = { Text(stringResource(R.string.image_delete_body)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirming = false
            onConfirm()
          },
          modifier = Modifier.testTag(DeleteImageTestTags.CONFIRM),
        ) {
          Text(stringResource(R.string.image_delete_confirm), color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.detail_delete_cancel)) }
      },
    )
  }
}

/** 削除できなかった理由の文言。削除できたときは `null`。 */
@StringRes
fun ImageDeletion.failureMessage(): Int? =
  when (this) {
    ImageDeletion.Deleted -> null
    ImageDeletion.NotWritable -> R.string.image_delete_not_writable
    ImageDeletion.Failed -> R.string.image_delete_failed
  }

object DeleteImageTestTags {
  const val ACTION = "delete_image_action"
  const val DIALOG = "delete_image_dialog"
  const val CONFIRM = "delete_image_confirm"
}
