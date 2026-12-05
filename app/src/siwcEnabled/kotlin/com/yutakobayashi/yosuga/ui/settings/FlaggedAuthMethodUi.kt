package com.yutakobayashi.yosuga.ui.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yutakobayashi.yosuga.R
import com.yutakobayashi.yosuga.data.auth.ByoAuthMethod
import com.yutakobayashi.yosuga.data.auth.SiwcDependencies
import com.yutakobayashi.yosuga.siwc.Siwc
import com.yutakobayashi.yosuga.siwc.SiwcAuthState
import com.yutakobayashi.yosuga.siwc.SiwcSignInError
import com.yutakobayashi.yosuga.ui.review.CHATGPT_USAGE_URL
import com.yutakobayashi.yosuga.ui.theme.YosugaTheme

// `yosuga.siwc=true` のビルドに入る。SIWC の設定と文言はこの source set にだけ置く（ADR 0006）。

@Composable
internal fun flaggedAuthMethodLabel(id: String): String? =
  if (id == Siwc.AUTH_METHOD_ID) stringResource(R.string.siwc_auth_method_label) else null

@Composable
internal fun flaggedSettingsRequiredBody(id: String): String? =
  if (id == Siwc.AUTH_METHOD_ID) stringResource(R.string.siwc_settings_required_body) else null

@Composable
internal fun FlaggedAuthMethodSettings(
  id: String,
  onSelectAuthMethod: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  if (id == Siwc.AUTH_METHOD_ID) SiwcSettings(onUseApiKey = { onSelectAuthMethod(ByoAuthMethod.ID) }, modifier)
}

@Composable
internal fun FlaggedAnalysisAuthMethodNotice(id: String, modifier: Modifier = Modifier) {
  if (id == Siwc.AUTH_METHOD_ID) UsingChatGptPlanNotice(modifier)
}

/** 解析ボタンの近くに出す「ChatGPT のプランを使用中」と「使用量を管理」（UI/UX ガイドラインの「Using ChatGPT plan」）。 */
@Composable
internal fun UsingChatGptPlanNotice(modifier: Modifier = Modifier) {
  val uriHandler = LocalUriHandler.current
  Row(
    modifier = modifier.fillMaxWidth().testTag(SiwcSettingsTestTags.USING_PLAN),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      stringResource(R.string.siwc_using_plan),
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.weight(1f),
    )
    TextButton(
      onClick = { uriHandler.openUri(CHATGPT_USAGE_URL) },
      modifier = Modifier.testTag(SiwcSettingsTestTags.USING_PLAN_MANAGE_USAGE),
    ) {
      Text(stringResource(R.string.manage_usage))
    }
  }
}

@Composable
private fun SiwcSettings(onUseApiKey: () -> Unit, modifier: Modifier = Modifier) {
  val siwc = SiwcDependencies.get(LocalContext.current)
  val viewModel: SiwcSettingsViewModel = viewModel {
    val session = siwc.launcher.session
    SiwcSettingsViewModel(
      authState = session.state,
      lastSignInResult = siwc.launcher.lastResult,
      modelPreference = siwc.modelPreference,
      accessToken = { session.accessToken() },
      listModels = siwc.modelsClient::listModels,
      isSigningOut = siwc.launcher.isSigningOut,
      lastSignOutResult = siwc.launcher.lastSignOutResult,
      signOut = siwc.launcher::signOut,
      planWelcome = siwc.planWelcome,
    )
  }
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val activity = LocalActivity.current
  SiwcSettingsContent(
    uiState = uiState,
    onSignIn = viewModel::requestSignIn,
    onAcceptConsent = { viewModel.acceptConsent { activity?.let(siwc.launcher::start) } },
    onDismissConsent = viewModel::dismissConsent,
    onSignOut = viewModel::signOut,
    onSelectModel = viewModel::selectModel,
    onReloadModels = viewModel::reloadModels,
    onUseApiKey = onUseApiKey,
    onDismissPlanWelcome = viewModel::dismissPlanWelcome,
    modifier = modifier,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SiwcSettingsContent(
  uiState: SiwcSettingsUiState,
  onSignIn: () -> Unit,
  onAcceptConsent: () -> Unit,
  onDismissConsent: () -> Unit,
  onSignOut: () -> Unit,
  onSelectModel: (String) -> Unit,
  onReloadModels: () -> Unit,
  onUseApiKey: () -> Unit,
  onDismissPlanWelcome: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(stringResource(R.string.siwc_settings_description), style = MaterialTheme.typography.bodyMedium)
    Text(
      text =
        stringResource(
          when (uiState.authState) {
            SiwcAuthState.SignedIn -> R.string.siwc_status_signed_in
            SiwcAuthState.SignedOut -> R.string.siwc_status_signed_out
            SiwcAuthState.SigningIn -> R.string.siwc_status_signing_in
            SiwcAuthState.ReauthRequired -> R.string.siwc_status_reauth_required
            SiwcAuthState.PlanUsageDisabled -> R.string.siwc_status_plan_usage_disabled
          }
        ),
      style = MaterialTheme.typography.titleMedium,
      color =
        if (uiState.authState == SiwcAuthState.ReauthRequired) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.testTag(SiwcSettingsTestTags.STATUS),
    )
    if (uiState.authState == SiwcAuthState.PlanUsageDisabled) {
      PlanUsageDisabledChoice(
        isSigningOut = uiState.isSigningOut,
        onAllowAgain = onSignIn,
        onUseApiKey = onUseApiKey,
        onSignOut = onSignOut,
      )
    } else {
      SignInRow(uiState, onSignIn, onSignOut)
    }
    if (uiState.isRevocationUnconfirmed && uiState.authState == SiwcAuthState.SignedOut) {
      Text(
        text = stringResource(R.string.siwc_sign_out_revocation_unconfirmed),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag(SiwcSettingsTestTags.REVOCATION_UNCONFIRMED),
      )
    }
    uiState.signInError?.let { error ->
      if (!uiState.isSignedIn) {
        Text(
          text = signInErrorMessage(error),
          color = MaterialTheme.colorScheme.error,
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.testTag(SiwcSettingsTestTags.SIGN_IN_ERROR),
        )
      }
    }

    var expanded by remember { mutableStateOf(false) }
    val options = uiState.modelOptions
    val canSelect = uiState.isSignedIn && options.isNotEmpty()
    ExposedDropdownMenuBox(expanded = expanded && canSelect, onExpandedChange = { expanded = it && canSelect }) {
      OutlinedTextField(
        value = uiState.model,
        onValueChange = {},
        readOnly = true,
        enabled = uiState.isSignedIn,
        label = { Text(stringResource(R.string.siwc_model_label)) },
        supportingText = {
          Text(
            stringResource(
              when {
                uiState.authState == SiwcAuthState.PlanUsageDisabled -> R.string.siwc_model_requires_plan_usage
                !uiState.isSignedIn -> R.string.siwc_model_requires_sign_in
                uiState.models == SiwcModelsState.Loading -> R.string.siwc_model_loading
                uiState.models == SiwcModelsState.Failed -> R.string.siwc_model_load_failed
                else -> R.string.siwc_model_help
              }
            )
          )
        },
        isError = uiState.isSignedIn && uiState.models == SiwcModelsState.Failed,
        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && canSelect) },
        singleLine = true,
        modifier =
          Modifier.fillMaxWidth()
            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = canSelect)
            .testTag(SiwcSettingsTestTags.MODEL),
      )
      ExposedDropdownMenu(expanded = expanded && canSelect, onDismissRequest = { expanded = false }) {
        options.forEach { slug ->
          DropdownMenuItem(
            text = { Text(slug) },
            onClick = {
              onSelectModel(slug)
              expanded = false
            },
            contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
          )
        }
      }
    }
    if (uiState.isSignedIn && uiState.models == SiwcModelsState.Failed) {
      TextButton(onClick = onReloadModels) { Text(stringResource(R.string.siwc_model_reload)) }
    }
    ManageUsage()
  }

  if (uiState.isConsentVisible) {
    AlertDialog(
      onDismissRequest = onDismissConsent,
      title = { Text(stringResource(R.string.siwc_consent_title)) },
      text = { Text(stringResource(R.string.siwc_consent_body)) },
      confirmButton = {
        TextButton(onClick = onAcceptConsent, modifier = Modifier.testTag(SiwcSettingsTestTags.CONSENT_ACCEPT)) {
          Text(stringResource(R.string.siwc_consent_accept))
        }
      },
      dismissButton = { TextButton(onClick = onDismissConsent) { Text(stringResource(R.string.siwc_consent_cancel)) } },
      modifier = Modifier.testTag(SiwcSettingsTestTags.CONSENT),
    )
  }

  if (uiState.isPlanWelcomeVisible) {
    AlertDialog(
      onDismissRequest = onDismissPlanWelcome,
      title = { Text(stringResource(R.string.siwc_plan_welcome_title)) },
      text = { Text(stringResource(R.string.siwc_plan_welcome_body)) },
      confirmButton = {
        TextButton(onClick = onDismissPlanWelcome, modifier = Modifier.testTag(SiwcSettingsTestTags.PLAN_WELCOME_OK)) {
          Text(stringResource(R.string.siwc_plan_welcome_ok))
        }
      },
      modifier = Modifier.testTag(SiwcSettingsTestTags.PLAN_WELCOME),
    )
  }
}

/** ChatGPT の使用量の設定へのリンク（UI/UX ガイドラインの「Manage usage」）。 */
@Composable
private fun ManageUsage() {
  val uriHandler = LocalUriHandler.current
  Column {
    Text(stringResource(R.string.siwc_usage_description), style = MaterialTheme.typography.bodyMedium)
    TextButton(
      onClick = { uriHandler.openUri(CHATGPT_USAGE_URL) },
      modifier = Modifier.testTag(SiwcSettingsTestTags.MANAGE_USAGE),
    ) {
      Text(stringResource(R.string.manage_usage))
    }
  }
}

/**
 * サインインのボタン。公式のボタン形式（黒地または白地に「Continue with ChatGPT」）に合わせる。
 *
 * ChatGPT のロゴは付けない（OpenAI の商標を使わないため。2026-12-04 に決定し、#64 に記録した）。
 */
@Composable
private fun ContinueWithChatGptButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
  val dark = isSystemInDarkTheme()
  Button(
    onClick = onClick,
    enabled = enabled,
    colors =
      ButtonDefaults.buttonColors(
        containerColor = if (dark) Color.White else Color.Black,
        contentColor = if (dark) Color.Black else Color.White,
      ),
    modifier = modifier,
  ) {
    Text(stringResource(R.string.siwc_sign_in))
  }
}

@Composable
private fun SignInRow(uiState: SiwcSettingsUiState, onSignIn: () -> Unit, onSignOut: () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    if (!uiState.isSignedIn) {
      ContinueWithChatGptButton(
        onClick = onSignIn,
        // サインイン中も押せる。ブラウザを閉じてしまったときに、時間切れを待たずにやり直せる。
        enabled = !uiState.isSigningOut,
        modifier = Modifier.testTag(SiwcSettingsTestTags.SIGN_IN),
      )
    }
    // 再サインインを待つ間も、保存済みのアカウントを消して別のアカウントに切り替えられるようにする。
    if (uiState.isSignedIn || uiState.authState == SiwcAuthState.ReauthRequired) {
      OutlinedButton(
        onClick = onSignOut,
        enabled = !uiState.isSigningOut,
        modifier = Modifier.testTag(SiwcSettingsTestTags.SIGN_OUT),
      ) {
        Text(stringResource(if (uiState.isSigningOut) R.string.siwc_signing_out else R.string.siwc_sign_out))
      }
    }
    if (uiState.authState == SiwcAuthState.SigningIn || uiState.isSigningOut) {
      CircularProgressIndicator(modifier = Modifier.size(24.dp))
    }
  }
}

/**
 * プランを使う許可が無いときの選択。サインインの失敗としては扱わず、API キーの接続を使うか、もう一度許可するかを選ばせる。
 *
 * もう一度許可するときも、名刺画像の送り先と利用枠の説明（同意画面）を出してから始める。
 */
@Composable
private fun PlanUsageDisabledChoice(
  isSigningOut: Boolean,
  onAllowAgain: () -> Unit,
  onUseApiKey: () -> Unit,
  onSignOut: () -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
      stringResource(R.string.siwc_plan_usage_disabled_body),
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.testTag(SiwcSettingsTestTags.PLAN_USAGE_DISABLED),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Button(onClick = onUseApiKey, modifier = Modifier.testTag(SiwcSettingsTestTags.USE_API_KEY)) {
        Text(stringResource(R.string.siwc_use_api_key))
      }
      OutlinedButton(onClick = onAllowAgain, modifier = Modifier.testTag(SiwcSettingsTestTags.ALLOW_AGAIN)) {
        Text(stringResource(R.string.siwc_allow_again))
      }
    }
    TextButton(
      onClick = onSignOut,
      enabled = !isSigningOut,
      modifier = Modifier.testTag(SiwcSettingsTestTags.SIGN_OUT),
    ) {
      Text(stringResource(if (isSigningOut) R.string.siwc_signing_out else R.string.siwc_sign_out))
    }
  }
}

@Composable
private fun signInErrorMessage(error: SiwcSignInError): String =
  stringResource(
    when (error) {
      SiwcSignInError.BrowserUnavailable -> R.string.siwc_error_browser_unavailable
      SiwcSignInError.TimedOut -> R.string.siwc_error_timed_out
      SiwcSignInError.NetworkError -> R.string.siwc_error_network
      SiwcSignInError.StorageUnavailable -> R.string.siwc_error_storage_unavailable
      is SiwcSignInError.AuthorizationFailed -> R.string.siwc_error_denied
      SiwcSignInError.AccountMismatch -> R.string.siwc_error_account_mismatch
      SiwcSignInError.StateMismatch,
      SiwcSignInError.MissingCode,
      SiwcSignInError.MissingClientId,
      SiwcSignInError.ClientIdMismatch,
      SiwcSignInError.InvalidGrant,
      is SiwcSignInError.TokenRejected,
      is SiwcSignInError.InvalidIdToken,
      is SiwcSignInError.ServerError -> R.string.siwc_error_generic
    }
  )

object SiwcSettingsTestTags {
  const val STATUS = "siwc_status"
  const val SIGN_IN = "siwc_sign_in"
  const val SIGN_OUT = "siwc_sign_out"
  const val SIGN_IN_ERROR = "siwc_sign_in_error"
  const val REVOCATION_UNCONFIRMED = "siwc_revocation_unconfirmed"
  const val MODEL = "siwc_model"
  const val CONSENT = "siwc_consent"
  const val CONSENT_ACCEPT = "siwc_consent_accept"
  const val PLAN_USAGE_DISABLED = "siwc_plan_usage_disabled"
  const val USE_API_KEY = "siwc_use_api_key"
  const val ALLOW_AGAIN = "siwc_allow_again"
  const val MANAGE_USAGE = "siwc_manage_usage"
  const val PLAN_WELCOME = "siwc_plan_welcome"
  const val PLAN_WELCOME_OK = "siwc_plan_welcome_ok"
  const val USING_PLAN = "siwc_using_plan"
  const val USING_PLAN_MANAGE_USAGE = "siwc_using_plan_manage_usage"
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsSignedOutPreview() {
  YosugaTheme { SiwcSettingsContent(SiwcSettingsUiState(model = Siwc.DEFAULT_MODEL), {}, {}, {}, {}, {}, {}, {}) }
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsPlanUsageDisabledPreview() {
  YosugaTheme {
    SiwcSettingsContent(
      SiwcSettingsUiState(authState = SiwcAuthState.PlanUsageDisabled, model = Siwc.DEFAULT_MODEL),
      {},
      {},
      {},
      {},
      {},
      {},
      {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsSignedInPreview() {
  YosugaTheme {
    SiwcSettingsContent(
      SiwcSettingsUiState(
        authState = SiwcAuthState.SignedIn,
        model = Siwc.DEFAULT_MODEL,
        models = SiwcModelsState.Loaded(listOf(Siwc.DEFAULT_MODEL, "example-vision-model")),
      ),
      {},
      {},
      {},
      {},
      {},
      {},
      {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsSigningOutPreview() {
  YosugaTheme {
    SiwcSettingsContent(
      SiwcSettingsUiState(authState = SiwcAuthState.SignedIn, model = Siwc.DEFAULT_MODEL, isSigningOut = true),
      {},
      {},
      {},
      {},
      {},
      {},
      {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsRevocationUnconfirmedPreview() {
  YosugaTheme {
    SiwcSettingsContent(
      SiwcSettingsUiState(model = Siwc.DEFAULT_MODEL, isRevocationUnconfirmed = true),
      {},
      {},
      {},
      {},
      {},
      {},
      {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsAccountMismatchPreview() {
  YosugaTheme {
    SiwcSettingsContent(
      SiwcSettingsUiState(
        authState = SiwcAuthState.ReauthRequired,
        model = Siwc.DEFAULT_MODEL,
        signInError = SiwcSignInError.AccountMismatch,
      ),
      {},
      {},
      {},
      {},
      {},
      {},
      {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsPlanWelcomePreview() {
  YosugaTheme {
    SiwcSettingsContent(
      SiwcSettingsUiState(authState = SiwcAuthState.SignedIn, model = Siwc.DEFAULT_MODEL, isPlanWelcomeVisible = true),
      {},
      {},
      {},
      {},
      {},
      {},
      {},
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun UsingChatGptPlanNoticePreview() {
  YosugaTheme { UsingChatGptPlanNotice() }
}
