package com.orbitdesk.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.orbitdesk.app.ui.OrbitSecurityRuntime
import com.orbitdesk.core.design.components.EmptyState
import com.orbitdesk.core.design.components.ErrorState
import com.orbitdesk.core.design.components.GlassCard
import com.orbitdesk.core.design.components.StatusPill
import com.orbitdesk.core.design.components.StatusTone
import com.orbitdesk.core.design.theme.LocalOrbitColors
import com.orbitdesk.core.design.theme.LocalOrbitTypography
import com.orbitdesk.core.design.theme.OrbitSpacing
import com.orbitdesk.feature.meetings.assistant.AiMeetingAssistantMode
import com.orbitdesk.feature.meetings.assistant.SttProviderOption
import com.orbitdesk.feature.meetings.model.AudioOutputRoute
import com.orbitdesk.feature.meetings.model.MediaPermissionSnapshot
import com.orbitdesk.feature.meetings.model.MeetingMode
import com.orbitdesk.feature.meetings.model.MeetingState
import com.orbitdesk.feature.meetings.model.ParticipantRole
import com.orbitdesk.feature.meetings.model.RtcEngineStatus
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

private const val MEETING_LOCAL_USER_ID = "local_owner"
private const val MEETING_LOCAL_USER_NAME = "You (Host)"

/**
 * M5.6 Voice & Video Meetings screen:
 * Dashboard, Schedule Meeting, Pre-Join Permissions, Active Meeting Stage
 * (Main Speaker, Participant Grid, Floating Self-View, Host Controls, Meeting Chat,
 * Audio Route & Network Health Indicator).
 */
@Composable
fun MeetingsHubScreen(
    contentPadding: PaddingValues,
    securityRuntime: OrbitSecurityRuntime,
    onBack: () -> Unit,
) {
    val colors = LocalOrbitColors.current
    val typography = LocalOrbitTypography.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val meetingManager = securityRuntime.meetingManager
    val aiAssistant = securityRuntime.aiMeetingAssistant
    val collabManager = securityRuntime.collaborationManager

    var selectedWorkspaceId by rememberSaveable { mutableStateOf<String?>(null) }
    var activeMeetingId by rememberSaveable { mutableStateOf<String?>(null) }
    var meetingTitleInput by rememberSaveable { mutableStateOf("") }
    var selectedMode by rememberSaveable { mutableStateOf(MeetingMode.VIDEO) }
    var waitingRoomEnabled by rememberSaveable { mutableStateOf(false) }
    var chatDraft by rememberSaveable { mutableStateOf("") }
    var selectedAssistantMode by rememberSaveable { mutableStateOf(AiMeetingAssistantMode.MEETING_SUMMARY) }
    var selectedSttProvider by rememberSaveable { mutableStateOf(SttProviderOption.LOCAL_MANUAL_NOTES) }
    var selectedLanguage by rememberSaveable { mutableStateOf("en-US") }
    var manualNoteSegment by rememberSaveable { mutableStateOf("") }
    var exportedNotesPreview by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var errorBanner by remember { mutableStateOf<String?>(null) }

    fun currentPermissions(): MediaPermissionSnapshot {
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val cam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        return MediaPermissionSnapshot(microphoneGranted = mic, cameraGranted = cam)
    }

    var permSnapshot by remember { mutableStateOf(currentPermissions()) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        permSnapshot = MediaPermissionSnapshot(
            microphoneGranted = results[Manifest.permission.RECORD_AUDIO] ?: permSnapshot.microphoneGranted,
            cameraGranted = results[Manifest.permission.CAMERA] ?: permSnapshot.cameraGranted,
        )
        statusBanner = "Permissions updated: Mic=${permSnapshot.microphoneGranted}, Camera=${permSnapshot.cameraGranted}"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = OrbitSpacing.md, vertical = OrbitSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OrbitSpacing.sm),
    ) {
        OrbitSubScreenTopBar(title = "Voice & Video Meetings", onBack = onBack)

        if (meetingManager == null || collabManager == null) {
            ErrorState(
                title = "Meetings Engine Unavailable",
                message = "MeetingManager is not initialized in this runtime.",
                retryLabel = "Go Back",
                onRetry = onBack,
            )
            return@Column
        }

        val localMedia by meetingManager.localMediaState.collectAsStateWithLifecycle()
        val netQuality by meetingManager.networkQuality.collectAsStateWithLifecycle()
        val workspaces by remember(collabManager) { collabManager.observeWorkspaces() }
            .collectAsStateWithLifecycle(initialValue = emptyList())
        val activeWorkspace = workspaces.firstOrNull { it.id == selectedWorkspaceId }
            ?: workspaces.firstOrNull()
        val effectiveWorkspaceId = activeWorkspace?.id

        val meetings by remember(meetingManager, effectiveWorkspaceId) {
            if (effectiveWorkspaceId != null) meetingManager.observeWorkspaceMeetings(effectiveWorkspaceId) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        val selectedMeeting = meetings.firstOrNull { it.id == activeMeetingId }
            ?: meetings.firstOrNull { it.state == MeetingState.ACTIVE || it.state == MeetingState.RECONNECTING }

        val participants by remember(meetingManager, selectedMeeting?.id) {
            val mid = selectedMeeting?.id
            if (mid != null) meetingManager.observeParticipants(mid) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        val events by remember(meetingManager, selectedMeeting?.id) {
            val mid = selectedMeeting?.id
            if (mid != null) meetingManager.observeEvents(mid) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        val summaries by remember(aiAssistant, selectedMeeting?.id) {
            val mid = selectedMeeting?.id
            if (mid != null && aiAssistant != null) aiAssistant.observeSummaries(mid) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        // SFU & Media Privacy Status Banner
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = "LiveKit SFU WebRTC", style = typography.sectionTitle, color = colors.textPrimary)
                    StatusPill(
                        label = localMedia.rtcStatus.label,
                        tone = when (localMedia.rtcStatus) {
                            RtcEngineStatus.CONNECTED -> StatusTone.Success
                            RtcEngineStatus.SFU_NOT_CONFIGURED, RtcEngineStatus.RECONNECTING, RtcEngineStatus.CONNECTING -> StatusTone.Warning
                            RtcEngineStatus.DISCONNECTED -> StatusTone.Neutral
                            RtcEngineStatus.FAILED -> StatusTone.Error
                        },
                    )
                }
                Text(
                    text = "SFU group scaling (DTLS-SRTP, STUN/TURN, Simulcast) · Server-minted room tokens (backend/supabase/functions/meeting-token) · Recording & AI Transcription strictly OFF by default.",
                    style = typography.secondary,
                    color = colors.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusPill(
                        label = "Mic: ${if (permSnapshot.microphoneGranted) "Allowed" else "Denied"}",
                        tone = if (permSnapshot.microphoneGranted) StatusTone.Success else StatusTone.Warning,
                    )
                    StatusPill(
                        label = "Cam: ${if (permSnapshot.cameraGranted) "Allowed" else "Denied"}",
                        tone = if (permSnapshot.cameraGranted) StatusTone.Success else StatusTone.Warning,
                    )
                    OutlinedButton(
                        onClick = {
                            permissionLauncher.launch(
                                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA),
                            )
                        },
                    ) {
                        Text("Grant Media")
                    }
                }
            }
        }

        errorBanner?.let { err ->
            val denied = err.contains("PERMISSION_DENIED", ignoreCase = true)
            ErrorState(
                title = if (denied) "Permission Required / Denied" else "Meeting Action Blocked",
                message = err,
                retryLabel = "Dismiss",
                onRetry = { errorBanner = null },
            )
        }

        statusBanner?.let { msg ->
            GlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = msg, style = typography.secondary, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { statusBanner = null }) { Text("OK") }
                }
            }
        }

        if (workspaces.isEmpty()) {
            EmptyState(
                title = "Create a Workspace First",
                description = "Meetings belong to an authorized workspace. Open AI Collaboration to create a workspace first.",
            )
            return@Column
        }

        // Workspace selector
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            workspaces.forEach { ws ->
                FilterChip(
                    selected = ws.id == effectiveWorkspaceId,
                    onClick = {
                        selectedWorkspaceId = ws.id
                        activeMeetingId = null
                    },
                    label = { Text(ws.name) },
                )
            }
        }

        // Active Meeting Stage (Main Speaker + Participant Grid + Floating Self-View + Controls + Host Controls + Chat)
        if (selectedMeeting != null && selectedMeeting.state != MeetingState.ENDED) {
            val activeParticipants = participants.filter { it.leftAtMs == null && it.role != ParticipantRole.WAITING && it.role != ParticipantRole.REMOVED }
            val waitingParticipants = participants.filter { it.role == ParticipantRole.WAITING }
            val self = participants.firstOrNull { it.userId == MEETING_LOCAL_USER_ID }

            GlassCard(elevated = true) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = selectedMeeting.title, style = typography.sectionTitle, color = colors.textPrimary)
                            Text(
                                text = "Room: ${selectedMeeting.roomName} · ${activeParticipants.size} active · ${netQuality.label}",
                                style = typography.label,
                                color = colors.textSecondary,
                            )
                        }
                        StatusPill(
                            label = if (selectedMeeting.isLocked) "Locked" else selectedMeeting.state.wireName.uppercase(),
                            tone = if (selectedMeeting.state == MeetingState.ACTIVE) StatusTone.Success else StatusTone.Warning,
                        )
                    }

                    // Recording & AI Privacy Indicator (always visible!)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill(
                            label = if (selectedMeeting.recordingEnabled) "REC ON" else "Recording OFF",
                            tone = if (selectedMeeting.recordingEnabled) StatusTone.Error else StatusTone.Neutral,
                        )
                        StatusPill(
                            label = if (selectedMeeting.transcriptionEnabled) "AI STT Active" else "AI STT OFF",
                            tone = if (selectedMeeting.transcriptionEnabled) StatusTone.Info else StatusTone.Neutral,
                        )
                        if (self?.isScreenSharing == true) {
                            StatusPill(label = "Screen Sharing", tone = StatusTone.Info)
                        }
                    }

                    // Floating Self-View & Participant Grid
                    Text(text = "Participants (${activeParticipants.size})", style = typography.label, color = colors.textPrimary)
                    activeParticipants.forEach { p ->
                        val micTxt = if (p.isMuted) "Muted" else "Live Mic"
                        val camTxt = if (p.isCameraOn) "Cam ON (${localMedia.cameraFacing.label})" else "Cam OFF"
                        val handTxt = if (p.handRaised) " · Hand Raised" else ""
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${p.displayName} (${p.role.wireName}) · $micTxt · $camTxt$handTxt",
                                style = typography.secondary,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            if (p.userId != MEETING_LOCAL_USER_ID) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            meetingManager.removeParticipant(selectedMeeting.id, MEETING_LOCAL_USER_ID, p.userId)
                                                .onFailure { errorBanner = it.message }
                                        }
                                    },
                                ) { Text("Remove") }
                            }
                        }
                    }

                    // Waiting Room Admission
                    if (waitingParticipants.isNotEmpty()) {
                        Text(text = "Waiting Room (${waitingParticipants.size})", style = typography.label, color = colors.accentCobalt)
                        waitingParticipants.forEach { w ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(text = w.displayName, style = typography.secondary, color = colors.textPrimary)
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            meetingManager.admitWaitingParticipant(selectedMeeting.id, MEETING_LOCAL_USER_ID, w.userId)
                                                .onFailure { errorBanner = it.message }
                                        }
                                    },
                                ) { Text("Admit") }
                            }
                        }
                    }

                    // Bottom Meeting Controls
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val nextMuted = !(self?.isMuted ?: true)
                                    meetingManager.setMicrophoneMuted(
                                        selectedMeeting.id,
                                        MEETING_LOCAL_USER_ID,
                                        muted = nextMuted,
                                        microphonePermissionGranted = permSnapshot.microphoneGranted,
                                    ).onFailure { errorBanner = it.message }
                                }
                            },
                        ) { Text(if (self?.isMuted != false) "Unmute" else "Mute") }

                        if (selectedMeeting.mode == MeetingMode.VIDEO) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val nextCam = !(self?.isCameraOn ?: false)
                                        meetingManager.setCameraEnabled(
                                            selectedMeeting.id,
                                            MEETING_LOCAL_USER_ID,
                                            enabled = nextCam,
                                            cameraPermissionGranted = permSnapshot.cameraGranted,
                                        ).onFailure { errorBanner = it.message }
                                    }
                                },
                            ) { Text(if (self?.isCameraOn == true) "Cam Off" else "Cam On") }

                            OutlinedButton(
                                onClick = { scope.launch { meetingManager.switchCamera() } },
                            ) { Text("Flip") }
                        }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    meetingManager.toggleRaiseHand(selectedMeeting.id, MEETING_LOCAL_USER_ID)
                                        .onFailure { errorBanner = it.message }
                                }
                            },
                        ) { Text(if (self?.handRaised == true) "Lower" else "Hand") }
                    }

                    // Audio Route & Host Controls
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AudioOutputRoute.entries.take(3).forEach { route ->
                            FilterChip(
                                selected = localMedia.audioRoute == route,
                                onClick = { scope.launch { meetingManager.selectAudioRoute(route) } },
                                label = { Text(route.label) },
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    meetingManager.setMeetingLocked(
                                        selectedMeeting.id,
                                        MEETING_LOCAL_USER_ID,
                                        locked = !selectedMeeting.isLocked,
                                    ).onFailure { errorBanner = it.message }
                                }
                            },
                        ) { Text(if (selectedMeeting.isLocked) "Unlock" else "Lock") }

                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    meetingManager.createExternalInvitationLink(
                                        selectedMeeting.id,
                                        MEETING_LOCAL_USER_ID,
                                        inviteeLabel = "External Guest",
                                    ).onSuccess { inv ->
                                        statusBanner = "Expiring invite token (SHA-256 stored only): ${inv.oneTimeInviteToken}"
                                    }.onFailure { errorBanner = it.message }
                                }
                            },
                        ) { Text("Invite Link") }

                        Button(
                            onClick = {
                                scope.launch {
                                    meetingManager.endMeeting(selectedMeeting.id, MEETING_LOCAL_USER_ID)
                                        .onSuccess {
                                            activeMeetingId = null
                                            statusBanner = "Meeting ended cleanly; audio focus and RTC resources released."
                                        }.onFailure { errorBanner = it.message }
                                }
                            },
                        ) { Text("End Call") }
                    }

                    // In-Meeting Chat Panel
                    Text(text = "Meeting Chat & Activity", style = typography.label, color = colors.textPrimary)
                    events.takeLast(5).forEach { ev ->
                        Text(
                            text = "[${ev.eventType}] ${ev.summary}",
                            style = typography.secondary,
                            color = colors.textSecondary,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = chatDraft,
                            onValueChange = { chatDraft = it },
                            label = { Text("Send in-meeting message") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    meetingManager.sendMeetingChat(
                                        selectedMeeting.id,
                                        MEETING_LOCAL_USER_ID,
                                        MEETING_LOCAL_USER_NAME,
                                        chatDraft,
                                    ).onSuccess { chatDraft = "" }
                                        .onFailure { errorBanner = it.message }
                                }
                            },
                        ) { Text("Send") }
                    }
                }
            }

            // Optional M5.7 AI Meeting Assistant (Strictly Consent-Gated)
            if (aiAssistant != null) {
                GlassCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Optional AI Meeting Assistant (Consent-Gated)",
                            style = typography.sectionTitle,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "Disabled by default. Requires explicit unanimous participant consent before any recording or audio transcription. Stop anytime without dropping the call.",
                            style = typography.secondary,
                            color = colors.textSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("My recording & AI transcription consent", style = typography.secondary, color = colors.textPrimary)
                            Switch(
                                checked = self?.recordingConsentGranted == true,
                                onCheckedChange = { granted ->
                                    scope.launch {
                                        aiAssistant.setParticipantConsent(selectedMeeting.id, MEETING_LOCAL_USER_ID, granted)
                                            .onSuccess { st ->
                                                statusBanner = "Consent updated (${st.consentedParticipantCount}/${st.activeParticipantCount} consented)."
                                            }.onFailure { errorBanner = it.message }
                                    }
                                },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("en-US" to "English", "bn-BD" to "বাংলা (bn-BD)").forEach { (code, label) ->
                                FilterChip(
                                    selected = selectedLanguage == code,
                                    onClick = { selectedLanguage = code },
                                    label = { Text(label) },
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SttProviderOption.entries.forEach { stt ->
                                FilterChip(
                                    selected = selectedSttProvider == stt,
                                    onClick = { selectedSttProvider = stt },
                                    label = { Text(stt.key) },
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        aiAssistant.enableAiProcessing(
                                            meetingId = selectedMeeting.id,
                                            actorUserId = MEETING_LOCAL_USER_ID,
                                            enableRecording = false,
                                            enableTranscription = true,
                                            sttProvider = selectedSttProvider,
                                            languageCode = selectedLanguage,
                                        ).onSuccess {
                                            statusBanner = "Consent-verified AI transcription active (${selectedSttProvider.key}, $selectedLanguage)."
                                        }.onFailure { errorBanner = it.message }
                                    }
                                },
                            ) { Text("Start AI STT") }

                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        aiAssistant.stopAiProcessingImmediately(selectedMeeting.id, MEETING_LOCAL_USER_ID)
                                            .onSuccess { statusBanner = "AI processing & recording stopped immediately." }
                                            .onFailure { errorBanner = it.message }
                                    }
                                },
                            ) { Text("Stop AI") }
                        }

                        if (selectedSttProvider == SttProviderOption.LOCAL_MANUAL_NOTES && selectedMeeting.transcriptionEnabled) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = manualNoteSegment,
                                    onValueChange = { manualNoteSegment = it },
                                    label = { Text("Add consented note / transcript line") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            aiAssistant.ingestAudioSegmentForTranscription(
                                                meetingId = selectedMeeting.id,
                                                speakerName = MEETING_LOCAL_USER_NAME,
                                                audioPayload = manualNoteSegment.toByteArray(Charsets.UTF_8),
                                                sttProvider = SttProviderOption.LOCAL_MANUAL_NOTES,
                                                languageCode = selectedLanguage,
                                            ).onSuccess {
                                                manualNoteSegment = ""
                                                statusBanner = "Saved verified transcript segment."
                                            }.onFailure { errorBanner = it.message }
                                        }
                                    },
                                ) { Text("Add") }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                AiMeetingAssistantMode.MEETING_SUMMARY,
                                AiMeetingAssistantMode.ACTION_TRACKER,
                                AiMeetingAssistantMode.DECISION_ASSISTANT,
                            ).forEach { mode ->
                                FilterChip(
                                    selected = selectedAssistantMode == mode,
                                    onClick = { selectedAssistantMode = mode },
                                    label = { Text(mode.label) },
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        aiAssistant.generateAssistantOutput(
                                            selectedMeeting.id,
                                            MEETING_LOCAL_USER_ID,
                                            selectedAssistantMode,
                                        ).onSuccess {
                                            statusBanner = "Generated ${selectedAssistantMode.label}."
                                        }.onFailure { errorBanner = it.message }
                                    }
                                },
                            ) { Text("Generate") }

                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        aiAssistant.exportMeetingNotesMarkdown(selectedMeeting.id, MEETING_LOCAL_USER_ID)
                                            .onSuccess { exportedNotesPreview = it }
                                            .onFailure { errorBanner = it.message }
                                    }
                                },
                            ) { Text("Export MD") }

                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        aiAssistant.purgeMeetingAiData(selectedMeeting.id, MEETING_LOCAL_USER_ID)
                                            .onSuccess {
                                                exportedNotesPreview = null
                                                statusBanner = "Purged meeting transcripts & summaries per retention policy."
                                            }.onFailure { errorBanner = it.message }
                                    }
                                },
                            ) { Text("Purge AI Data") }
                        }

                        summaries.firstOrNull()?.let { latest ->
                            Text(text = latest.summaryMarkdown, style = typography.secondary, color = colors.textPrimary)
                        }
                        exportedNotesPreview?.let { md ->
                            Text(text = md, style = typography.label, color = colors.accentCobalt)
                        }
                    }
                }
            }
        }

        // Start / Schedule Meeting Card
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = "Start or Schedule Meeting", style = typography.sectionTitle, color = colors.textPrimary)
                OutlinedTextField(
                    value = meetingTitleInput,
                    onValueChange = { meetingTitleInput = it },
                    label = { Text("Meeting title (e.g., Weekly AI Review)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = selectedMode == MeetingMode.VIDEO,
                        onClick = { selectedMode = MeetingMode.VIDEO },
                        label = { Text("Video Meeting") },
                    )
                    FilterChip(
                        selected = selectedMode == MeetingMode.AUDIO_ONLY,
                        onClick = { selectedMode = MeetingMode.AUDIO_ONLY },
                        label = { Text("Audio Only") },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Enable waiting room", style = typography.secondary, color = colors.textPrimary)
                    Switch(checked = waitingRoomEnabled, onCheckedChange = { waitingRoomEnabled = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            val wsId = effectiveWorkspaceId ?: return@Button
                            scope.launch {
                                meetingManager.startInstantMeeting(
                                    workspaceId = wsId,
                                    hostUserId = MEETING_LOCAL_USER_ID,
                                    hostDisplayName = MEETING_LOCAL_USER_NAME,
                                    title = meetingTitleInput,
                                    mode = selectedMode,
                                    waitingRoomEnabled = waitingRoomEnabled,
                                    permissions = permSnapshot,
                                ).onSuccess { created ->
                                    activeMeetingId = created.id
                                    meetingTitleInput = ""
                                    statusBanner = "Started ${created.mode.wireName} meeting '${created.title}'."
                                }.onFailure { errorBanner = it.message }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Start Instant") }

                    OutlinedButton(
                        onClick = {
                            val wsId = effectiveWorkspaceId ?: return@OutlinedButton
                            scope.launch {
                                meetingManager.scheduleMeeting(
                                    workspaceId = wsId,
                                    hostUserId = MEETING_LOCAL_USER_ID,
                                    title = meetingTitleInput.ifBlank { "Scheduled Sync" },
                                    mode = selectedMode,
                                    scheduledStartMs = System.currentTimeMillis() + 3_600_000L,
                                    waitingRoomEnabled = waitingRoomEnabled,
                                ).onSuccess { scheduled ->
                                    meetingTitleInput = ""
                                    statusBanner = "Scheduled '${scheduled.title}' (+1 hour)."
                                }.onFailure { errorBanner = it.message }
                            }
                        },
                    ) { Text("Schedule +1h") }
                }
            }
        }

        // Meeting History / Scheduled List
        if (meetings.isEmpty()) {
            EmptyState(
                title = "No Meetings Yet",
                description = "Start an instant audio/video call or schedule a workspace meeting above.",
            )
        } else {
            meetings.forEach { m ->
                GlassCard(onClick = { activeMeetingId = m.id }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = m.title, style = typography.sectionTitle, color = colors.textPrimary)
                            Text(
                                text = "${m.mode.wireName} · ${m.roomName} · waitingRoom=${m.waitingRoomEnabled}",
                                style = typography.label,
                                color = colors.textSecondary,
                            )
                        }
                        StatusPill(
                            label = m.state.wireName,
                            tone = when (m.state) {
                                MeetingState.ACTIVE -> StatusTone.Success
                                MeetingState.SCHEDULED, MeetingState.LOBBY, MeetingState.RECONNECTING -> StatusTone.Warning
                                MeetingState.ENDED -> StatusTone.Neutral
                            },
                        )
                    }
                }
            }
        }
    }
}
