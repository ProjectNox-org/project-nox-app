package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import eu.kanade.translation.api.ApiConnectionTestResult
import eu.kanade.translation.api.ApiCredentialProfile
import eu.kanade.translation.api.ApiCredentialsStore
import eu.kanade.translation.api.ApiProviderGuide
import eu.kanade.translation.api.ApiProviderMetadata
import kotlinx.coroutines.launch
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.util.UUID
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_test
import tachiyomi.i18n.action_testing
import tachiyomi.i18n.api_credential_save_profile
import tachiyomi.i18n.api_key_manager_title
import tachiyomi.i18n.api_mgr_add_profile_title
import tachiyomi.i18n.api_mgr_api_key_optional
import tachiyomi.i18n.api_mgr_api_key_required
import tachiyomi.i18n.api_mgr_endpoint_label
import tachiyomi.i18n.api_mgr_key_default_label
import tachiyomi.i18n.api_mgr_make_primary
import tachiyomi.i18n.api_mgr_model_label
import tachiyomi.i18n.api_mgr_next_btn
import tachiyomi.i18n.api_mgr_prev_btn
import tachiyomi.i18n.api_mgr_primary_badge
import tachiyomi.i18n.api_mgr_profile_name_label
import tachiyomi.i18n.api_mgr_provider_prefix
import tachiyomi.i18n.api_mgr_region_label
import tachiyomi.i18n.api_mgr_remove_profile_cd
import tachiyomi.i18n.api_mgr_saved_profiles
import tachiyomi.i18n.api_setup_tutorial_cd

/**
 * Multi-key / multi-endpoint API credential manager allowing users to store primary + fallback
 * credentials per OCR/Translator provider, run live connection tests (with redacted logs), and
 * open individual per-provider `(?)` setup tutorials.
 */
@Composable
fun ApiCredentialManagerDialog(
    preferences: TranslationPreferences,
    initialProviderId: String? = null,
    onDismissRequest: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedGuide by remember(initialProviderId) {
        mutableStateOf(
            initialProviderId?.let(ApiProviderMetadata::get) ?: ApiProviderMetadata.all.first(),
        )
    }
    var profiles by remember { mutableStateOf(ApiCredentialsStore.loadAll(preferences)) }
    var showTutorialFor by remember { mutableStateOf<ApiProviderGuide?>(null) }

    var label by remember(selectedGuide.providerId) { mutableStateOf("") }
    var apiKey by remember(selectedGuide.providerId) { mutableStateOf("") }
    var endpoint by remember(selectedGuide.providerId) { mutableStateOf(selectedGuide.defaultEndpoint) }
    var region by remember(selectedGuide.providerId) { mutableStateOf(selectedGuide.defaultRegion) }
    var model by remember(selectedGuide.providerId) { mutableStateOf(selectedGuide.defaultModel) }
    var testingId by remember { mutableStateOf<String?>(null) }
    var testResult by remember { mutableStateOf<ApiConnectionTestResult?>(null) }

    if (showTutorialFor != null) {
        ApiProviderTutorialDialog(
            guide = showTutorialFor!!,
            onDismissRequest = { showTutorialFor = null },
        )
    }

    val providerProfiles = profiles
        .filter { it.providerId == selectedGuide.providerId }
        .sortedWith(compareByDescending<ApiCredentialProfile> { it.isPrimary }.thenBy { it.priority })

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(MR.strings.api_key_manager_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(onClick = { showTutorialFor = selectedGuide }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = stringResource(MR.strings.api_setup_tutorial_cd),
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.api_mgr_provider_prefix, selectedGuide.title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val currentIdx = ApiProviderMetadata.all.indexOfFirst { it.providerId == selectedGuide.providerId }
                    OutlinedButton(
                        onClick = {
                            val prev = (currentIdx - 1 + ApiProviderMetadata.all.size) % ApiProviderMetadata.all.size
                            selectedGuide = ApiProviderMetadata.all[prev]
                            testResult = null
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(MR.strings.api_mgr_prev_btn)) }
                    OutlinedButton(
                        onClick = {
                            val next = (currentIdx + 1) % ApiProviderMetadata.all.size
                            selectedGuide = ApiProviderMetadata.all[next]
                            testResult = null
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(MR.strings.api_mgr_next_btn)) }
                }

                Text(
                    text = selectedGuide.freeTierSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (providerProfiles.isNotEmpty()) {
                    Text(
                        text = stringResource(MR.strings.api_mgr_saved_profiles, providerProfiles.size),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    providerProfiles.forEach { profile ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (profile.isPrimary) {
                                            stringResource(MR.strings.api_mgr_primary_badge, profile.label)
                                        } else {
                                            profile.label
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    Text(
                                        text = ApiCredentialsStore.redactSecret(profile.apiKey),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (!profile.isPrimary) {
                                        TextButton(
                                            onClick = { profiles = ApiCredentialsStore.setPrimary(preferences, profile.id) },
                                        ) { Text(stringResource(MR.strings.api_mgr_make_primary)) }
                                    }
                                    TextButton(
                                        enabled = testingId == null,
                                        onClick = {
                                            testingId = profile.id
                                            scope.launch {
                                                testResult = ApiCredentialsStore.testConnection(profile)
                                                testingId = null
                                            }
                                        },
                                    ) {
                                        Text(
                                            stringResource(
                                                if (testingId == profile.id) MR.strings.action_testing else MR.strings.action_test,
                                            ),
                                        )
                                    }
                                    IconButton(
                                        onClick = { profiles = ApiCredentialsStore.delete(preferences, profile.id) },
                                    ) {
                                        Icon(
                                            Icons.Outlined.DeleteOutline,
                                            contentDescription = stringResource(MR.strings.api_mgr_remove_profile_cd),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                testResult?.let { res ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (res.success) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (res.success) Icon(Icons.Outlined.CheckCircle, contentDescription = null)
                            Text(
                                text = res.summary,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(MR.strings.api_mgr_add_profile_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(MR.strings.api_mgr_profile_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = {
                        Text(
                            stringResource(
                                if (selectedGuide.requiresApiKey) MR.strings.api_mgr_api_key_required else MR.strings.api_mgr_api_key_optional,
                            ),
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (selectedGuide.requiresEndpoint || selectedGuide.providerId == ApiProviderMetadata.PROVIDER_TRANS_CUSTOM_OPENAI) {
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = { Text(stringResource(MR.strings.api_mgr_endpoint_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (selectedGuide.requiresRegion) {
                    OutlinedTextField(
                        value = region,
                        onValueChange = { region = it },
                        label = { Text(stringResource(MR.strings.api_mgr_region_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (selectedGuide.supportsModelSelection) {
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text(stringResource(MR.strings.api_mgr_model_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val defaultKeyWord = stringResource(MR.strings.api_mgr_key_default_label)
                Button(
                    onClick = {
                        val profile = ApiCredentialProfile(
                            id = UUID.randomUUID().toString(),
                            providerId = selectedGuide.providerId,
                            label = label.ifBlank { "$defaultKeyWord #${providerProfiles.size + 1}" },
                            apiKey = apiKey,
                            endpoint = endpoint,
                            region = region,
                            model = model,
                            isPrimary = providerProfiles.isEmpty(),
                            priority = providerProfiles.size,
                        )
                        profiles = ApiCredentialsStore.upsert(preferences, profile)
                        label = ""
                        apiKey = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Text(stringResource(MR.strings.api_credential_save_profile))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_close))
            }
        },
    )
}
