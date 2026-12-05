package com.yutakobayashi.yosuga.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.domain.DuplicateReason

/** 同じ人だと考えた理由（ADR 0019）を、画面に出す 1 行にする。 */
@Composable
internal fun duplicateReasonText(reasons: Set<DuplicateReason>): String {
  val separator = stringResource(R.string.duplicate_reason_separator)
  val labels =
    DuplicateReason.entries.filter { it in reasons }.map {
      stringResource(
        when (it) {
          DuplicateReason.Email -> R.string.duplicate_reason_email
          DuplicateReason.MobilePhone -> R.string.duplicate_reason_mobile
          DuplicateReason.NameAndOrganization -> R.string.duplicate_reason_name_and_org
          DuplicateReason.Name -> R.string.duplicate_reason_name
          DuplicateReason.NameVariant -> R.string.duplicate_reason_name_variant
        }
      )
    }
  return labels.joinToString(separator)
}
