package dev.yutakobayashi.tansu.ui.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.yutakobayashi.tansu.R
import dev.yutakobayashi.tansu.data.auth.SiwcDependencies
import dev.yutakobayashi.tansu.siwc.Siwc
import dev.yutakobayashi.tansu.siwc.SiwcAuthState
import dev.yutakobayashi.tansu.siwc.SiwcSignInError
import dev.yutakobayashi.tansu.ui.theme.TansuTheme

// `tansu.siwc=true` のビルドに入る。SIWC の設定と文言はこの source set にだけ置く（ADR 0006）。

@Composable
internal fun flaggedAuthMethodLabel(id: String): String? =
  if (id == Siwc.AUTH_METHOD_ID) stringResource(R.string.siwc_auth_method_label) else null

@Composable
internal fun flaggedSettingsRequiredBody(id: String): String? =
  if (id == Siwc.AUTH_METHOD_ID) stringResource(R.string.siwc_settings_required_body) else null

@Composable
internal fun FlaggedAuthMethodSettings(id: String, modifier: Modifier = Modifier) {
  if (id == Siwc.AUTH_METHOD_ID) SiwcSettings(modifier)
}

@Composable
private fun SiwcSettings(modifier: Modifier = Modifier) {
  val siwc = SiwcDependencies.get(LocalContext.current)
  val viewModel: SiwcSettingsViewModel = viewModel {
    val session = siwc.launcher.session
    SiwcSettingsViewModel(
      authState = session.state,
      lastSignInResult = siwc.launcher.lastResult,
      modelPreference = siwc.modelPreference,
      accessToken = { session.accessToken() },
      listModels = siwc.modelsClient::listModels,
      signOut = session::signOut,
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
          }
        ),
      style = MaterialTheme.typography.titleMedium,
      color =
        if (uiState.authState == SiwcAuthState.ReauthRequired) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.testTag(SiwcSettingsTestTags.STATUS),
    )
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      if (!uiState.isSignedIn) {
        Button(
          onClick = onSignIn,
          enabled = uiState.authState != SiwcAuthState.SigningIn,
          modifier = Modifier.testTag(SiwcSettingsTestTags.SIGN_IN),
        ) {
          Text(stringResource(R.string.siwc_sign_in))
        }
      }
      // 再サインインを待つ間も、保存済みのアカウントを消して別のアカウントに切り替えられるようにする。
      if (uiState.isSignedIn || uiState.authState == SiwcAuthState.ReauthRequired) {
        OutlinedButton(onClick = onSignOut, modifier = Modifier.testTag(SiwcSettingsTestTags.SIGN_OUT)) {
          Text(stringResource(R.string.siwc_sign_out))
        }
      }
      if (uiState.authState == SiwcAuthState.SigningIn) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp))
      }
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
}

@Composable
private fun signInErrorMessage(error: SiwcSignInError): String =
  stringResource(
    when (error) {
      SiwcSignInError.InsufficientScope -> R.string.siwc_error_insufficient_scope
      SiwcSignInError.BrowserUnavailable -> R.string.siwc_error_browser_unavailable
      SiwcSignInError.TimedOut -> R.string.siwc_error_timed_out
      SiwcSignInError.NetworkError -> R.string.siwc_error_network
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
  const val MODEL = "siwc_model"
  const val CONSENT = "siwc_consent"
  const val CONSENT_ACCEPT = "siwc_consent_accept"
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsSignedOutPreview() {
  TansuTheme { SiwcSettingsContent(SiwcSettingsUiState(model = Siwc.DEFAULT_MODEL), {}, {}, {}, {}, {}, {}) }
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsSignedInPreview() {
  TansuTheme {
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
    )
  }
}

@Preview(showBackground = true)
@Composable
private fun SiwcSettingsAccountMismatchPreview() {
  TansuTheme {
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
    )
  }
}
