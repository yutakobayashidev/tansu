package com.yutakobayashi.yosuga.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yutakobayashi.yosuga.R

/**
 * vCard の `N`（`姓;名;ミドルネーム;敬称;接尾辞`）を、画面に出す形にする。
 *
 * 空でない要素だけを、名前を付けて並べる（「姓 山田 / 名 太郎」）。区切りの無い値は、そのまま返す。
 */
@Composable
fun nameParts(n: String): String {
  if (';' !in n) return n
  val labels =
    listOf(
      R.string.name_part_family,
      R.string.name_part_given,
      R.string.name_part_additional,
      R.string.name_part_prefix,
      R.string.name_part_suffix,
    )
  val parts = n.split(';')
  val shown =
    labels.mapIndexedNotNull { index, label ->
      parts.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.name_part, stringResource(label), it) }
    }
  return if (shown.isEmpty()) n else shown.joinToString(stringResource(R.string.name_part_separator))
}
