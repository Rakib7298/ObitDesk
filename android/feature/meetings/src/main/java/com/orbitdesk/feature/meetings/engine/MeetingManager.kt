package com.orbitdesk.feature.meetings.engine

import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.CollaborationDao
import com.orbitdesk.core.database.dao.MeetingDao
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.MeetingEntity
import com.orbitdesk.core.database.entity.MeetingEventEntity
import com.orbitdesk.core.database.entity.MeetingInvitationEntity
import com.orbitdesk.core.database.entity.MeetingParticipantEntity
import com.orbitdesk.feature.collaboration.model.WorkspaceAction
import com.orbitdesk.feature.collaboration.model.WorkspaceRbacPolicy
import com.orbitdesk.feature.collaboration.model.WorkspaceRole
import com.orbitdesk.feature.meetings.audio.MeetingAudioControllerPort
import com.orbitdesk.feature.meetings.audio.NoOpMeetingAudioController
import com.orbitdesk.feature.meetings.model.AudioOutputRoute
import com.orbitdesk.feature.meetings.model.CameraFacing
import com.orbitdesk.feature.meetings.model.CreatedMeetingInvitation
import com.orbitdesk.feature.meetings.model.LocalMediaState
import com.orbitdesk.feature.meetings.model.MediaPermissionSnapshot
import com.orbitdesk.feature.meetings.model.Meeting
import com.orbitdesk.feature.meetings.model.MeetingEvent
import com.orbitdesk.feature.meetings.model.MeetingMode
import com.orbitdesk.feature.meetings.model.MeetingParticipant
import com.orbitdesk.feature.meetings.model.MeetingState
import com.orbitdesk.feature.meetings.model.NetworkQuality
import com.orbitdesk.feature.meetings.model.ParticipantRole
import com.orbitdesk.feature.meetings.model.RtcEngineStatus
import com.orbitdesk.feature.meetings.webrtc.MeetingRtcEnginePort
import com.orbitdesk.feature.meetings.webrtc.UnconfiguredLiveKitRtcEngine
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * OrbitDesk M5.6 Voice & Video Meeting Coordinator.
 *
 * Security & privacy invariants:
 * - Recording and AI transcription ALWAYS default to OFF (`false`).
 * - Meeting invitations persist ONLY SHA-256 digests (`invite_digest_sha256`), never raw links.
 * - Host controls (lock, waiting room admission, participant removal, end meeting) strictly check
 *   host/co-host authority on every call.
 * - Microphone, camera, and screen-share controls fail closed when Android runtime permissions are denied.
 * - Leaving or ending a meeting deterministically disconnects WebRTC and releases Android AudioFocus.
 */
class MeetingManager(
    private val meetingDao: MeetingDao,
    private val collaborationDao: CollaborationDao,
    private val rtcEngine: MeetingRtcEnginePort = UnconfiguredLiveKitRtcEngine(),
    private val audioController: MeetingAudioControllerPort = NoOpMeetingAudioController(),
    private val auditEventDao: AuditEventDao? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private val secureRandom = SecureRandom()

    private val _localMediaState = MutableStateFlow(
        LocalMediaState(rtcStatus = rtcEngine.status.value),
    )
    val localMediaState: StateFlow<LocalMediaState> = _localMediaState.asStateFlow()

    val rtcStatus: StateFlow<RtcEngineStatus> = rtcEngine.status
    val networkQuality: StateFlow<NetworkQuality> = rtcEngine.networkQuality

    fun observeWorkspaceMeetings(workspaceId: String): Flow<List<Meeting>> =
        meetingDao.observeWorkspaceMeetings(workspaceId).map { list -> list.map { it.toDomain() } }

    fun observeParticipants(meetingId: String): Flow<List<MeetingParticipant>> =
        meetingDao.observeParticipants(meetingId).map { list -> list.map { it.toDomain() } }

    fun observeEvents(meetingId: String): Flow<List<MeetingEvent>> =
        meetingDao.observeEvents(meetingId).map { list -> list.map { it.toDomain() } }

    suspend fun startInstantMeeting(
        workspaceId: String,
        hostUserId: String,
        hostDisplayName: String,
        title: String,
        mode: MeetingMode,
        waitingRoomEnabled: Boolean = false,
        permissions: MediaPermissionSnapshot = MediaPermissionSnapshot(),
    ): Result<Meeting> = mutex.withLock {
        val role = resolveWorkspaceRole(workspaceId, hostUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.SEND_MESSAGE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val now = clockMs()
        val meetingId = "mtg_${UUID.randomUUID().toString().replace("-", "").take(14)}"
        val roomName = "od_room_${UUID.randomUUID().toString().replace("-", "").take(16)}"

        val entity = MeetingEntity(
            id = meetingId,
            workspaceId = workspaceId,
            title = title.trim().ifEmpty { "Instant Meeting" },
            hostUserId = hostUserId,
            roomName = roomName,
            mode = mode.wireName,
            state = MeetingState.ACTIVE.wireName,
            scheduledStartMs = null,
            startedAtMs = now,
            endedAtMs = null,
            isLocked = false,
            waitingRoomEnabled = waitingRoomEnabled,
            recordingEnabled = false, // ALWAYS OFF by default!
            transcriptionEnabled = false, // ALWAYS OFF by default!
            createdAtMs = now,
            updatedAtMs = now,
        )
        meetingDao.upsertMeeting(entity)

        val micUnmuted = permissions.microphoneGranted
        val camOn = mode == MeetingMode.VIDEO && permissions.cameraGranted
        meetingDao.upsertParticipant(
            MeetingParticipantEntity(
                id = "mp_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                meetingId = meetingId,
                userId = hostUserId,
                displayName = hostDisplayName.trim().ifEmpty { "Host" },
                role = ParticipantRole.HOST.wireName,
                isMuted = !micUnmuted,
                isCameraOn = camOn,
                isScreenSharing = false,
                handRaised = false,
                networkQuality = NetworkQuality.GOOD.wireName,
                recordingConsentGranted = false,
                joinedAtMs = now,
                leftAtMs = null,
            ),
        )

        val focusHeld = audioController.acquireCommunicationFocus(AudioOutputRoute.SPEAKERPHONE)
        val status = rtcEngine.connectRoom(roomName, mode, serverMintedRoomToken = null)
            .getOrElse { RtcEngineStatus.FAILED }
        _localMediaState.value = LocalMediaState(
            activeMeetingId = meetingId,
            rtcStatus = status,
            audioRoute = AudioOutputRoute.SPEAKERPHONE,
            cameraFacing = CameraFacing.FRONT,
            audioFocusHeld = focusHeld,
        )

        recordMeetingEvent(meetingId, "MEETING_STARTED", hostUserId, "Started ${mode.wireName} meeting")
        recordAudit("MEETING_STARTED", "Started ${mode.wireName} meeting (recording=false)")
        Result.success(entity.toDomain())
    }

    suspend fun scheduleMeeting(
        workspaceId: String,
        hostUserId: String,
        title: String,
        mode: MeetingMode,
        scheduledStartMs: Long,
        waitingRoomEnabled: Boolean = true,
    ): Result<Meeting> = mutex.withLock {
        val role = resolveWorkspaceRole(workspaceId, hostUserId)
        if (!WorkspaceRbacPolicy.canPerform(role, WorkspaceAction.SEND_MESSAGE)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val now = clockMs()
        val meetingId = "mtg_${UUID.randomUUID().toString().replace("-", "").take(14)}"
        val roomName = "od_room_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val entity = MeetingEntity(
            id = meetingId,
            workspaceId = workspaceId,
            title = title.trim().ifEmpty { "Scheduled Meeting" },
            hostUserId = hostUserId,
            roomName = roomName,
            mode = mode.wireName,
            state = MeetingState.SCHEDULED.wireName,
            scheduledStartMs = scheduledStartMs,
            startedAtMs = null,
            endedAtMs = null,
            isLocked = false,
            waitingRoomEnabled = waitingRoomEnabled,
            recordingEnabled = false,
            transcriptionEnabled = false,
            createdAtMs = now,
            updatedAtMs = now,
        )
        meetingDao.upsertMeeting(entity)
        recordMeetingEvent(meetingId, "MEETING_SCHEDULED", hostUserId, "Scheduled ${mode.wireName} meeting")
        Result.success(entity.toDomain())
    }

    suspend fun createExternalInvitationLink(
        meetingId: String,
        actorUserId: String,
        inviteeLabel: String,
        ttlMs: Long = 24L * 3_600_000L,
    ): Result<CreatedMeetingInvitation> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (!isHostOrCoHost(meeting, actorUserId)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val tokenBytes = ByteArray(24).also { secureRandom.nextBytes(it) }
        val oneTimeToken = "orb_mtg_" + tokenBytes.joinToString("") { "%02x".format(it) }
        val digest = sha256Hex(oneTimeToken)
        val now = clockMs()
        val expiresAt = now + ttlMs.coerceIn(60_000L, 14L * 86_400_000L)
        val invId = "minv_${UUID.randomUUID().toString().replace("-", "").take(12)}"

        meetingDao.upsertInvitation(
            MeetingInvitationEntity(
                id = invId,
                meetingId = meetingId,
                inviteeLabel = inviteeLabel.trim().ifEmpty { "External Guest" },
                inviteDigestSha256 = digest,
                allowExternalGuest = true,
                status = "active",
                expiresAtMs = expiresAt,
                createdAtMs = now,
            ),
        )
        recordMeetingEvent(meetingId, "INVITE_CREATED", actorUserId, "Issued expiring meeting invite link")
        Result.success(
            CreatedMeetingInvitation(
                invitationId = invId,
                meetingId = meetingId,
                inviteeLabel = inviteeLabel.trim().ifEmpty { "External Guest" },
                oneTimeInviteToken = oneTimeToken,
                expiresAtMs = expiresAt,
            ),
        )
    }

    suspend fun joinMeeting(
        meetingId: String,
        userId: String,
        displayName: String,
        externalInviteToken: String? = null,
        permissions: MediaPermissionSnapshot = MediaPermissionSnapshot(),
    ): Result<MeetingParticipant> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (meeting.state == MeetingState.ENDED.wireName) {
            return@withLock Result.failure(IllegalStateException("ERR_MEETING_ALREADY_ENDED"))
        }
        val existing = meetingDao.findParticipant(meetingId, userId)
        if (existing?.role == ParticipantRole.REMOVED.wireName) {
            return@withLock Result.failure(SecurityException("ERR_PARTICIPANT_REMOVED_BY_HOST"))
        }
        val isHost = meeting.hostUserId == userId
        if (meeting.isLocked && !isHost && existing == null) {
            return@withLock Result.failure(SecurityException("ERR_MEETING_LOCKED"))
        }

        val now = clockMs()
        // Authorization: workspace member OR valid non-expired external invite link
        val isWorkspaceMember = resolveWorkspaceRole(meeting.workspaceId, userId) != null
        val validExternalInvite = if (!isWorkspaceMember && !externalInviteToken.isNullOrBlank()) {
            val inv = meetingDao.findInvitationByDigest(sha256Hex(externalInviteToken.trim()))
            inv != null && inv.meetingId == meetingId && inv.status == "active" && inv.expiresAtMs > now
        } else {
            false
        }
        if (!isWorkspaceMember && !validExternalInvite) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }

        val assignedRole = when {
            isHost -> ParticipantRole.HOST
            meeting.waitingRoomEnabled && existing?.role != ParticipantRole.PARTICIPANT.wireName -> ParticipantRole.WAITING
            else -> ParticipantRole.PARTICIPANT
        }

        if (meeting.state == MeetingState.SCHEDULED.wireName && isHost) {
            meetingDao.upsertMeeting(
                meeting.copy(
                    state = MeetingState.ACTIVE.wireName,
                    startedAtMs = now,
                    updatedAtMs = now,
                ),
            )
        }

        val participant = MeetingParticipantEntity(
            id = existing?.id ?: "mp_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            meetingId = meetingId,
            userId = userId,
            displayName = displayName.trim().ifEmpty { "Participant" },
            role = assignedRole.wireName,
            isMuted = !permissions.microphoneGranted,
            isCameraOn = meeting.mode == MeetingMode.VIDEO.wireName && permissions.cameraGranted && assignedRole != ParticipantRole.WAITING,
            isScreenSharing = false,
            handRaised = false,
            networkQuality = NetworkQuality.GOOD.wireName,
            recordingConsentGranted = false,
            joinedAtMs = now,
            leftAtMs = null,
        )
        meetingDao.upsertParticipant(participant)
        recordMeetingEvent(
            meetingId,
            if (assignedRole == ParticipantRole.WAITING) "WAITING_ROOM_ENTERED" else "PARTICIPANT_JOINED",
            userId,
            "${participant.displayName} (${assignedRole.wireName})",
        )
        Result.success(participant.toDomain())
    }

    suspend fun admitWaitingParticipant(
        meetingId: String,
        hostUserId: String,
        targetUserId: String,
    ): Result<MeetingParticipant> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (!isHostOrCoHost(meeting, hostUserId)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val target = meetingDao.findParticipant(meetingId, targetUserId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_PARTICIPANT_NOT_FOUND"))
        val updated = target.copy(role = ParticipantRole.PARTICIPANT.wireName)
        meetingDao.upsertParticipant(updated)
        recordMeetingEvent(meetingId, "PARTICIPANT_ADMITTED", hostUserId, "Admitted ${target.displayName}")
        Result.success(updated.toDomain())
    }

    suspend fun setMeetingLocked(
        meetingId: String,
        hostUserId: String,
        locked: Boolean,
    ): Result<Meeting> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (!isHostOrCoHost(meeting, hostUserId)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val updated = meeting.copy(isLocked = locked, updatedAtMs = clockMs())
        meetingDao.upsertMeeting(updated)
        recordMeetingEvent(meetingId, if (locked) "MEETING_LOCKED" else "MEETING_UNLOCKED", hostUserId, "Locked=$locked")
        Result.success(updated.toDomain())
    }

    suspend fun removeParticipant(
        meetingId: String,
        hostUserId: String,
        targetUserId: String,
    ): Result<Unit> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (!isHostOrCoHost(meeting, hostUserId)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        if (targetUserId == meeting.hostUserId) {
            return@withLock Result.failure(SecurityException("ERR_CANNOT_REMOVE_HOST"))
        }
        val target = meetingDao.findParticipant(meetingId, targetUserId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_PARTICIPANT_NOT_FOUND"))
        meetingDao.upsertParticipant(
            target.copy(
                role = ParticipantRole.REMOVED.wireName,
                isMuted = true,
                isCameraOn = false,
                isScreenSharing = false,
                leftAtMs = clockMs(),
            ),
        )
        recordMeetingEvent(meetingId, "PARTICIPANT_REMOVED", hostUserId, "Removed ${target.displayName}")
        Result.success(Unit)
    }

    suspend fun setMicrophoneMuted(
        meetingId: String,
        userId: String,
        muted: Boolean,
        microphonePermissionGranted: Boolean,
    ): Result<MeetingParticipant> = mutex.withLock {
        if (!muted && !microphonePermissionGranted) {
            return@withLock Result.failure(SecurityException("ERR_MICROPHONE_PERMISSION_DENIED"))
        }
        val participant = meetingDao.findParticipant(meetingId, userId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_PARTICIPANT_NOT_FOUND"))
        rtcEngine.setMicrophoneEnabled(!muted)
        val updated = participant.copy(isMuted = muted)
        meetingDao.upsertParticipant(updated)
        Result.success(updated.toDomain())
    }

    suspend fun setCameraEnabled(
        meetingId: String,
        userId: String,
        enabled: Boolean,
        cameraPermissionGranted: Boolean,
    ): Result<MeetingParticipant> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (enabled && meeting.mode == MeetingMode.AUDIO_ONLY.wireName) {
            return@withLock Result.failure(IllegalStateException("ERR_AUDIO_ONLY_MEETING"))
        }
        if (enabled && !cameraPermissionGranted) {
            return@withLock Result.failure(SecurityException("ERR_CAMERA_PERMISSION_DENIED"))
        }
        val participant = meetingDao.findParticipant(meetingId, userId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_PARTICIPANT_NOT_FOUND"))
        rtcEngine.setCameraEnabled(enabled, _localMediaState.value.cameraFacing)
        val updated = participant.copy(isCameraOn = enabled)
        meetingDao.upsertParticipant(updated)
        Result.success(updated.toDomain())
    }

    suspend fun toggleScreenShare(
        meetingId: String,
        userId: String,
        enabled: Boolean,
        screenSharePermissionGranted: Boolean,
    ): Result<MeetingParticipant> = mutex.withLock {
        if (enabled && !screenSharePermissionGranted) {
            return@withLock Result.failure(SecurityException("ERR_SCREEN_SHARE_PERMISSION_DENIED"))
        }
        val participant = meetingDao.findParticipant(meetingId, userId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_PARTICIPANT_NOT_FOUND"))
        rtcEngine.setScreenShareEnabled(enabled)
        val updated = participant.copy(isScreenSharing = enabled)
        meetingDao.upsertParticipant(updated)
        recordMeetingEvent(meetingId, "SCREEN_SHARE_TOGGLED", userId, "ScreenShare=$enabled")
        Result.success(updated.toDomain())
    }

    suspend fun switchCamera(): CameraFacing = mutex.withLock {
        val next = if (_localMediaState.value.cameraFacing == CameraFacing.FRONT) {
            CameraFacing.BACK
        } else {
            CameraFacing.FRONT
        }
        _localMediaState.value = _localMediaState.value.copy(cameraFacing = next)
        next
    }

    suspend fun selectAudioRoute(route: AudioOutputRoute) = mutex.withLock {
        audioController.selectRoute(route)
        _localMediaState.value = _localMediaState.value.copy(audioRoute = route)
    }

    suspend fun toggleRaiseHand(meetingId: String, userId: String): Result<MeetingParticipant> = mutex.withLock {
        val participant = meetingDao.findParticipant(meetingId, userId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_PARTICIPANT_NOT_FOUND"))
        val updated = participant.copy(handRaised = !participant.handRaised)
        meetingDao.upsertParticipant(updated)
        Result.success(updated.toDomain())
    }

    suspend fun sendMeetingChat(
        meetingId: String,
        senderUserId: String,
        senderName: String,
        messageText: String,
    ): Result<MeetingEvent> = mutex.withLock {
        val participant = meetingDao.findParticipant(meetingId, senderUserId)
            ?: return@withLock Result.failure(SecurityException("ERR_NOT_IN_MEETING"))
        if (participant.role == ParticipantRole.WAITING.wireName || participant.role == ParticipantRole.REMOVED.wireName) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val clean = messageText.trim()
        if (clean.isEmpty()) return@withLock Result.failure(IllegalArgumentException("ERR_EMPTY_MESSAGE"))
        val ev = recordMeetingEvent(meetingId, "MEETING_CHAT", senderUserId, "$senderName: $clean")
        Result.success(ev)
    }

    suspend fun onNetworkInterrupted(meetingId: String, userId: String): Result<Meeting> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        val updated = meeting.copy(state = MeetingState.RECONNECTING.wireName, updatedAtMs = clockMs())
        meetingDao.upsertMeeting(updated)
        meetingDao.findParticipant(meetingId, userId)?.let { p ->
            meetingDao.upsertParticipant(p.copy(networkQuality = NetworkQuality.RECONNECTING.wireName))
        }
        _localMediaState.value = _localMediaState.value.copy(rtcStatus = RtcEngineStatus.RECONNECTING)
        recordMeetingEvent(meetingId, "NETWORK_INTERRUPTED", userId, "Connection interrupted; attempting ICE reconnect")
        Result.success(updated.toDomain())
    }

    suspend fun attemptReconnect(meetingId: String, userId: String): Result<Meeting> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (meeting.state == MeetingState.ENDED.wireName) {
            return@withLock Result.failure(IllegalStateException("ERR_MEETING_ALREADY_ENDED"))
        }
        val status = rtcEngine.triggerReconnect().getOrElse { return@withLock Result.failure(it) }
        val updated = meeting.copy(state = MeetingState.ACTIVE.wireName, updatedAtMs = clockMs())
        meetingDao.upsertMeeting(updated)
        meetingDao.findParticipant(meetingId, userId)?.let { p ->
            meetingDao.upsertParticipant(p.copy(networkQuality = NetworkQuality.GOOD.wireName))
        }
        _localMediaState.value = _localMediaState.value.copy(rtcStatus = status)
        recordMeetingEvent(meetingId, "RECONNECTED", userId, "Participant reconnected to room")
        Result.success(updated.toDomain())
    }

    suspend fun leaveMeeting(meetingId: String, userId: String): Result<Unit> = mutex.withLock {
        val participant = meetingDao.findParticipant(meetingId, userId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_PARTICIPANT_NOT_FOUND"))
        meetingDao.upsertParticipant(
            participant.copy(
                isMuted = true,
                isCameraOn = false,
                isScreenSharing = false,
                leftAtMs = clockMs(),
            ),
        )
        if (_localMediaState.value.activeMeetingId == meetingId) {
            rtcEngine.disconnect()
            audioController.release()
            _localMediaState.value = LocalMediaState(rtcStatus = RtcEngineStatus.DISCONNECTED)
        }
        recordMeetingEvent(meetingId, "PARTICIPANT_LEFT", userId, "${participant.displayName} left")
        Result.success(Unit)
    }

    suspend fun endMeeting(meetingId: String, hostUserId: String): Result<Meeting> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (!isHostOrCoHost(meeting, hostUserId)) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val now = clockMs()
        val ended = meeting.copy(
            state = MeetingState.ENDED.wireName,
            endedAtMs = now,
            recordingEnabled = false,
            transcriptionEnabled = false,
            updatedAtMs = now,
        )
        meetingDao.upsertMeeting(ended)
        meetingDao.findParticipants(meetingId).forEach { p ->
            if (p.leftAtMs == null) {
                meetingDao.upsertParticipant(
                    p.copy(isMuted = true, isCameraOn = false, isScreenSharing = false, leftAtMs = now),
                )
            }
        }
        rtcEngine.disconnect()
        audioController.release()
        _localMediaState.value = LocalMediaState(rtcStatus = RtcEngineStatus.DISCONNECTED)
        recordMeetingEvent(meetingId, "MEETING_ENDED", hostUserId, "Host ended meeting")
        recordAudit("MEETING_ENDED", "Ended meeting cleanly and released audio/RTC resources")
        Result.success(ended.toDomain())
    }

    private suspend fun isHostOrCoHost(meeting: MeetingEntity, userId: String): Boolean {
        if (meeting.hostUserId == userId) return true
        val p = meetingDao.findParticipant(meeting.id, userId)
        return p?.role == ParticipantRole.HOST.wireName || p?.role == ParticipantRole.CO_HOST.wireName
    }

    private suspend fun resolveWorkspaceRole(workspaceId: String, userId: String): WorkspaceRole? {
        val raw = collaborationDao.findMember(workspaceId, userId)?.role ?: return null
        return WorkspaceRole.entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) } ?: WorkspaceRole.GUEST
    }

    private suspend fun recordMeetingEvent(
        meetingId: String,
        eventType: String,
        actorUserId: String,
        summary: String,
    ): MeetingEvent {
        val entity = MeetingEventEntity(
            id = "mev_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            meetingId = meetingId,
            eventType = eventType,
            actorUserId = actorUserId,
            summary = summary,
            createdAtMs = clockMs(),
        )
        meetingDao.insertEvent(entity)
        return entity.toDomain()
    }

    private suspend fun recordAudit(eventType: String, summary: String) {
        auditEventDao?.insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = eventType,
                severity = "info",
                redactedSummary = summary,
                actorScope = "feature.meetings",
                createdAtMs = clockMs(),
            ),
        )
    }

    private fun MeetingEntity.toDomain() = Meeting(
        id = id,
        workspaceId = workspaceId,
        title = title,
        hostUserId = hostUserId,
        roomName = roomName,
        mode = MeetingMode.entries.firstOrNull { it.wireName == mode } ?: MeetingMode.VIDEO,
        state = MeetingState.entries.firstOrNull { it.wireName == state } ?: MeetingState.SCHEDULED,
        scheduledStartMs = scheduledStartMs,
        startedAtMs = startedAtMs,
        endedAtMs = endedAtMs,
        isLocked = isLocked,
        waitingRoomEnabled = waitingRoomEnabled,
        recordingEnabled = recordingEnabled,
        transcriptionEnabled = transcriptionEnabled,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    private fun MeetingParticipantEntity.toDomain() = MeetingParticipant(
        id = id,
        meetingId = meetingId,
        userId = userId,
        displayName = displayName,
        role = ParticipantRole.entries.firstOrNull { it.wireName == role } ?: ParticipantRole.PARTICIPANT,
        isMuted = isMuted,
        isCameraOn = isCameraOn,
        isScreenSharing = isScreenSharing,
        handRaised = handRaised,
        networkQuality = NetworkQuality.entries.firstOrNull { it.wireName == networkQuality } ?: NetworkQuality.GOOD,
        recordingConsentGranted = recordingConsentGranted,
        joinedAtMs = joinedAtMs,
        leftAtMs = leftAtMs,
    )

    private fun MeetingEventEntity.toDomain() = MeetingEvent(
        id = id,
        meetingId = meetingId,
        eventType = eventType,
        actorUserId = actorUserId,
        summary = summary,
        createdAtMs = createdAtMs,
    )

    companion object {
        fun sha256Hex(raw: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
