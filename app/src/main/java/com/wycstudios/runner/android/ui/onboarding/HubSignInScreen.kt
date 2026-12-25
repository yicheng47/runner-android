package com.wycstudios.runner.android.ui.onboarding

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.wycstudios.runner.android.BuildConfig
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.DEFAULT_ORIGIN
import com.wycstudios.runner.android.models.OriginValidationException
import com.wycstudios.runner.android.models.SecretRedactor
import com.wycstudios.runner.android.services.account.ClientEnrollmentInfo
import com.wycstudios.runner.android.stores.AccountSignedOutReason
import com.wycstudios.runner.android.stores.AccountState
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.ui.components.BannerTone
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerPrimaryButton
import com.wycstudios.runner.android.ui.components.RunnerSecondaryButton
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.RunnerStatusBanner
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.i18n.LocalValidationMessages
import com.wycstudios.runner.android.ui.i18n.LocalValidationStrings
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch

@Composable
fun HubSignInScreen(
    accountStore: AccountStore,
    deviceName: String,
    onBack: () -> Unit,
    onSignedIn: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val resources = LocalResources.current
    val validationStrings = remember(resources) { LocalValidationStrings.fromResources(resources) }
    val scope = rememberCoroutineScope()
    val accountState by accountStore.state.collectAsState()
    var originInput by remember { mutableStateOf(DEFAULT_ORIGIN) }
    var starting by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var localErrorReason by remember { mutableStateOf<AccountSignedOutReason?>(null) }
    var pollError by remember { mutableStateOf<String?>(null) }
    var pollAttempt by remember { mutableIntStateOf(0) }
    var copiedNotice by remember { mutableStateOf(false) }
    var handledSignedInIdentity by remember { mutableStateOf<Pair<String, String>?>(null) }

    fun openBrowser(enrolling: AccountState.Enrolling) {
        accountStore.beginBrowserVisit(enrolling)?.let { ExternalLinks.openInCustomTab(context, it) }
    }

    // Key polling strictly to enrollment identity + explicit retry attempt so unrelated updates never restart it.
    val enrollingKey = (accountState as? AccountState.Enrolling)?.let { it.origin to it.userCode }
    LaunchedEffect(enrollingKey, pollAttempt) {
        if (enrollingKey != null) {
            pollError = null
            val pollRes = accountStore.pollUntilFinished()
            pollRes.onFailure { err ->
                pollError = SecretRedactor.redact(err.message ?: resources.getString(R.string.hub_sign_in_poll_failed_fallback))
            }
        }
    }

    // Fire approval handoff at most once per signed-in identity (unaffected by host sync updates).
    val signedInIdentity = (accountState as? AccountState.SignedIn)?.let { it.origin to it.clientId }
    LaunchedEffect(signedInIdentity) {
        if (signedInIdentity != null && handledSignedInIdentity != signedInIdentity) {
            handledSignedInIdentity = signedInIdentity
            onSignedIn()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(
            title = stringResource(R.string.hub_sign_in_title),
            onBack = {
                if (accountState is AccountState.Enrolling) {
                    accountStore.cancelEnrollment()
                }
                onBack()
            },
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (val state = accountState) {
                is AccountState.Enrolling -> {
                    RunnerCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.hub_sign_in_approve_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.fg,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = stringResource(R.string.hub_sign_in_approve_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg2,
                                textAlign = TextAlign.Center,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(colors.raised)
                                    .border(1.dp, colors.accentBorder, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 24.dp, vertical = 14.dp),
                            ) {
                                Text(
                                    text = state.userCode,
                                    style = MaterialTheme.typography.headlineSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    color = colors.accent,
                                )
                            }
                            RunnerPrimaryButton(
                                text = stringResource(R.string.hub_sign_in_open_hub),
                                icon = RunnerIcons.ExternalLink,
                                onClick = { openBrowser(state) },
                            )
                            RunnerSecondaryButton(
                                text = if (copiedNotice) {
                                    stringResource(R.string.hub_sign_in_code_copied)
                                } else {
                                    stringResource(R.string.hub_sign_in_copy_code)
                                },
                                icon = RunnerIcons.Copy,
                                onClick = {
                                    ExternalLinks.copyToClipboard(
                                        context,
                                        resources.getString(R.string.common_clipboard_hub_code_label),
                                        state.userCode,
                                    )
                                    copiedNotice = true
                                },
                            )
                            if (pollError == null) {
                                Text(
                                    text = stringResource(R.string.hub_sign_in_waiting),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg3,
                                )
                            }
                        }
                    }

                    if (pollError != null) {
                        RunnerStatusBanner(
                            title = stringResource(R.string.hub_sign_in_poll_failed_title),
                            body = pollError!!,
                            tone = BannerTone.Warning,
                            icon = RunnerIcons.WifiOff,
                            primaryActionLabel = stringResource(R.string.common_retry),
                            onPrimaryAction = { pollAttempt++ },
                        )
                    }

                    RunnerSecondaryButton(
                        text = stringResource(R.string.hub_sign_in_cancel),
                        onClick = { accountStore.cancelEnrollment() },
                    )
                }

                is AccountState.SignedOut -> {
                    Text(
                        text = stringResource(R.string.hub_sign_in_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.fg2,
                    )

                    RunnerSectionLabel(text = stringResource(R.string.hub_sign_in_service_origin))
                    RunnerCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedTextField(
                                value = originInput,
                                onValueChange = {
                                    originInput = it
                                    localError = null
                                    localErrorReason = null
                                },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.fg,
                                ),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = colors.accent,
                                    unfocusedBorderColor = colors.lineStrong,
                                    focusedContainerColor = colors.raised,
                                    unfocusedContainerColor = colors.raised,
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            RunnerPrimaryButton(
                                text = if (starting) {
                                    stringResource(R.string.hub_sign_in_starting)
                                } else {
                                    stringResource(R.string.hub_sign_in_continue)
                                },
                                icon = RunnerIcons.ExternalLink,
                                enabled = !starting && originInput.isNotBlank(),
                                onClick = {
                                    starting = true
                                    localError = null
                                    localErrorReason = null
                                    pollError = null
                                    scope.launch {
                                        val info = ClientEnrollmentInfo(
                                            name = deviceName,
                                            osVersion = "Android ${Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT}",
                                            runnerVersion = BuildConfig.VERSION_NAME,
                                        )
                                        val res = accountStore.startEnrollment(info, originInput.trim())
                                        starting = false
                                        res.fold(
                                            onSuccess = ::openBrowser,
                                            onFailure = { err ->
                                                localErrorReason = (err as? OriginValidationException)?.let {
                                                    AccountSignedOutReason.InvalidOrigin(it.error)
                                                }
                                                localError = SecretRedactor.redact(
                                                    err.message ?: resources.getString(R.string.hub_sign_in_unable_to_start),
                                                )
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    }

                    val errText = LocalValidationMessages.formatAccountSignedOutError(
                        reason = localErrorReason ?: state.lastErrorReason,
                        rawMessage = localError ?: state.lastError,
                        strings = validationStrings,
                    )
                    if (errText != null) {
                        RunnerStatusBanner(
                            title = stringResource(R.string.hub_sign_in_error_title),
                            body = errText,
                            tone = BannerTone.Warning,
                            icon = RunnerIcons.AlertTriangle,
                        )
                    }
                }

                is AccountState.SignedIn -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = stringResource(
                                R.string.hub_sign_in_signed_in_as,
                                state.account.displayName.ifBlank { state.account.username },
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.accent,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
