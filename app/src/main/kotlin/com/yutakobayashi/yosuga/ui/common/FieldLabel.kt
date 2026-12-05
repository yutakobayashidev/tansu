package com.yutakobayashi.yosuga.ui.common

import androidx.annotation.StringRes
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.domain.CardField

/** 名刺の項目の、画面に出す名前。 */
@StringRes
fun CardField.label(): Int =
  when (this) {
    CardField.Fn -> R.string.property_fn
    CardField.FnAlt -> R.string.property_fn_alt
    CardField.N -> R.string.property_n
    CardField.Org -> R.string.property_org
    CardField.OrgAlt -> R.string.property_org_alt
    CardField.OrgUnit -> R.string.property_org_unit
    CardField.Title -> R.string.property_title
    CardField.Tel -> R.string.property_tel
    CardField.TelCell -> R.string.property_tel_cell
    CardField.Fax -> R.string.property_fax
    CardField.Email -> R.string.property_email
    CardField.Adr -> R.string.property_adr
    CardField.Url -> R.string.property_url
    CardField.Social -> R.string.property_social
    CardField.Note -> R.string.property_note
  }
