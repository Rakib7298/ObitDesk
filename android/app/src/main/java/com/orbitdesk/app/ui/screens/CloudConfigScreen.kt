package com.orbitdesk.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.core.common.CloudBackendRuntimeConfig
import com.orbitdesk.core.design.components.ErrorState
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.LoadingSkeleton
import com.orbitdesk.core.design.components.StatusPill
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitSpacing
import kotlinx.coroutines.launch

/**
 * Runtime Supabase + LiveKit SFU Cloud Backend Configuration screen.
 *
 * Security:
 * - Encrypts Supabase publishable `anon` key & optional user JWT in M3 Android Keystore AES-256-GCM.
 * - Strictly blocks `service_role` JWTs and cleartext `http://` / `ws://` URLs.
 * - Never asks for or stores `LIVEKIT_API_SECRET` on the client.
 */
@Composable
fun CloudConfigScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val scope = rememberCoroutineScope()

    val currentConfig by securityRuntime.cloudBackendConfig.collectAsStateWithLifecycle()
    var supabaseUrl by rememberSaveable { mutableStateOf(currentConfig.supabaseUrl) }
    var supabaseAnonKey by rememberSaveable { mutableStateOf("") }
    var userAccessJwt by rememberSaveable { mutableStateOf("") }
    var liveKitWsUrl by rememberSaveable { mutableStateOf(currentConfig.liveKitWsUrl) }
    var isBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(currentConfig.supabaseUrl, currentConfig.liveKitWsUrl) {
        if (supabaseUrl.isBlank() && currentConfig.supabaseUrl.isNotBlank()) {
            supabaseUrl = currentConfig.supabaseUrl
        }
        if (liveKitWsUrl.isBlank() && currentConfig.liveKitWsUrl.isNotBlank()) {
            liveKitWsUrl = currentConfig.liveKitWsUrl
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
    ) {
        OrbitSubScreenTopBar(title = "Cloud Backend Setup", onBack = onBack)

        GlassCard(elevated = true) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = "Connection Status", style = typography.sectionTitle, color = colors.textPrimary)
                    StatusPill(
                        label = when {
                            currentConfig.isLiveKitConfigured -> "Supabase + LiveKit Ready"
                            currentConfig.isSupabaseConfigured -> "Supabase Ready (Local SFU)"
                            else -> "Local-First Only"
                        },
                        tone = when {
                            currentConfig.isLiveKitConfigured -> StatusTone.Success
                            currentConfig.isSupabaseConfigured -> StatusTone.Info
                            else -> StatusTone.Warning
                        },
                    )
                }
                Text(
                    text = currentConfig.redactedSummary(),
                    style = typography.label,
                    color = colors.accentCobalt,
                )
                Text(
                    text = "Keys are encrypted in Android Keystore (AES-256-GCM). Privileged Supabase service_role keys and LiveKit API secrets are strictly rejected on-device — keep them only in Supabase Edge Function secrets.",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
            }
        }

        if (isBusy) LoadingSkeleton(lines = 2)

        errorMessage?.let { err ->
            ErrorState(
                title = "Cloud Configuration Rejected",
                message = err,
                retryLabel = "Dismiss",
                onRetry = { errorMessage = null },
            )
        }

        statusMessage?.let { msg ->
            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = msg, style = typography.secondary, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { statusMessage = null }) { Text("OK") }
                }
            }
        }

        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = "Supabase Project (Collaboration & Private Storage)", style = typography.sectionTitle, color = colors.textPrimary)
                OutlinedTextField(
                    value = supabaseUrl,
                    onValueChange = { supabaseUrl = it },
                    label = { Text("Supabase HTTPS URL (https://xxxx.supabase.co)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = supabaseAnonKey,
                    onValueChange = { supabaseAnonKey = it },
                    label = {
                        Text(
                            if (currentConfig.isSupabaseConfigured) {
                                "Publishable anon key (leave blank to keep stored)"
                            } else {
                                "Publishable anon key (never service_role)"
                            },
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = userAccessJwt,
                    onValueChange = { userAccessJwt = it },
                    label = { Text("Optional User Session JWT (for authenticated RLS)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(text = "LiveKit SFU (Voice & Video Meetings)", style = typography.sectionTitle, color = colors.textPrimary)
                OutlinedTextField(
                    value = liveKitWsUrl,
                    onValueChange = { liveKitWsUrl = it },
                    label = { Text("LiveKit WSS URL (wss://xxxx.livekit.cloud)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = {
                        scope.launch {
                            isBusy = true
                            errorMessage = null
                            val effectiveAnon = supabaseAnonKey.ifBlank { currentConfig.supabaseAnonKey }
                            val effectiveJwt = userAccessJwt.ifBlank { currentConfig.userAccessJwt }
                            securityRuntime.saveCloudBackendConfig(
                                CloudBackendRuntimeConfig(
                                    supabaseUrl = supabaseUrl,
                                    supabaseAnonKey = effectiveAnon,
                                    userAccessJwt = effectiveJwt,
                                    liveKitWsUrl = liveKitWsUrl,
                                ),
                            ).onSuccess { saved ->
                                supabaseAnonKey = ""
                                userAccessJwt = ""
                                statusMessage = "Encrypted & saved to Keystore Vault: ${saved.redactedSummary()}"
                            }.onFailure { err ->
                                errorMessage = err.message ?: "Failed to save cloud backend config"
                            }
                            isBusy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save Encrypted Config")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isBusy = true
                                errorMessage = null
                                val probe = securityRuntime.testCloudBackendConnection()
                                if (probe.reachable) {
                                    statusMessage = probe.message
                                } else {
                                    errorMessage = probe.message
                                }
                                isBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Test HTTPS Probe")
                    }

                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isBusy = true
                                errorMessage = null
                                securityRuntime.clearCloudBackendConfig()
                                    .onSuccess {
                                        supabaseUrl = ""
                                        supabaseAnonKey = ""
                                        userAccessJwt = ""
                                        liveKitWsUrl = ""
                                        statusMessage = "Cleared Keystore cloud credentials; returned to Local-First mode."
                                    }.onFailure { errorMessage = it.message }
                                isBusy = false
                            }
                        },
                    ) {
                        Text("Disconnect")
                    }
                }
            }
        }
    }
}
