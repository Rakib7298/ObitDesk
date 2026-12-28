package com.orbitdesk.feature.meetings

import com.orbitdesk.core.database.dao.CollaborationDao
import com.orbitdesk.core.database.dao.MeetingDao
import com.orbitdesk.core.database.entity.ChannelEntity
import com.orbitdesk.core.database.entity.ChatMessageEntity
import com.orbitdesk.core.database.entity.MeetingEntity
import com.orbitdesk.core.database.entity.MeetingEventEntity
import com.orbitdesk.core.database.entity.MeetingInvitationEntity
import com.orbitdesk.core.database.entity.MeetingParticipantEntity
import com.orbitdesk.core.database.entity.MeetingSummaryEntity
import com.orbitdesk.core.database.entity.MeetingTranscriptEntity
import com.orbitdesk.core.database.entity.SharedAiConversationEntity
import com.orbitdesk.core.database.entity.WorkspaceEntity
import com.orbitdesk.core.database.entity.WorkspaceInvitationEntity
import com.orbitdesk.core.database.entity.WorkspaceMemberEntity
import com.orbitdesk.feature.meetings.engine.MeetingManager
import com.orbitdesk.feature.meetings.model.CameraFacing
import com.orbitdesk.feature.meetings.model.MediaPermissionSnapshot
import com.orbitdesk.feature.meetings.model.MeetingMode
import com.orbitdesk.feature.meetings.model.MeetingState
import com.orbitdesk.feature.meetings.model.ParticipantRole
import com.orbitdesk.feature.meetings.model.RtcEngineStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingLifecycleAndSecurityTest {

    @Test
    fun groupMeetingWaitingRoomLockExternalHashedInviteAndHostControlsWorkSecurely() = runTest {
        val meetingDao = InMemoryMeetingDao()
        val collabDao = InMemoryCollabDao().apply {
            seedMember("ws-1", "host", "owner")
            seedMember("ws-1", "bob", "member")
            seedMember("ws-1", "carol", "member")
        }
        val manager = MeetingManager(meetingDao = meetingDao, collaborationDao = collabDao)

        // Start instant video meeting with waiting room enabled; recording & transcription MUST default to false
        val mtg = manager.startInstantMeeting(
            workspaceId = "ws-1",
            hostUserId = "host",
            hostDisplayName = "Host",
            title = "Architecture Sync",
            mode = MeetingMode.VIDEO,
            waitingRoomEnabled = true,
            permissions = MediaPermissionSnapshot(microphoneGranted = true, cameraGranted = true),
        ).getOrThrow()

        assertFalse("Recording MUST default OFF", mtg.recordingEnabled)
        assertFalse("Transcription MUST default OFF", mtg.transcriptionEnabled)
        assertEquals(MeetingState.ACTIVE, mtg.state)

        // External invitation link stores ONLY SHA-256 digest
        val inv = manager.createExternalInvitationLink(mtg.id, "host", "External Advisor").getOrThrow()
        assertFalse(meetingDao.invitations.values.any { it.inviteDigestSha256 == inv.oneTimeInviteToken })

        // Bob (member) & External Guest enter waiting room; non-host CANNOT admit
        val bobWaiting = manager.joinMeeting(mtg.id, "bob", "Bob").getOrThrow()
        assertEquals(ParticipantRole.WAITING, bobWaiting.role)
        val guestWaiting = manager.joinMeeting(mtg.id, "ext-1", "Advisor", externalInviteToken = inv.oneTimeInviteToken).getOrThrow()
        assertEquals(ParticipantRole.WAITING, guestWaiting.role)
        assertTrue(manager.admitWaitingParticipant(mtg.id, "bob", "ext-1").isFailure)

        // Host admits both -> 3-person group meeting active
        assertEquals(ParticipantRole.PARTICIPANT, manager.admitWaitingParticipant(mtg.id, "host", "bob").getOrThrow().role)
        assertEquals(ParticipantRole.PARTICIPANT, manager.admitWaitingParticipant(mtg.id, "host", "ext-1").getOrThrow().role)
        assertEquals(3, meetingDao.findParticipants(mtg.id).size)

        // Host locks meeting -> Carol cannot join while locked
        assertTrue(manager.setMeetingLocked(mtg.id, "host", locked = true).getOrThrow().isLocked)
        val carolBlocked = manager.joinMeeting(mtg.id, "carol", "Carol")
        assertTrue(carolBlocked.isFailure)
        assertEquals("ERR_MEETING_LOCKED", carolBlocked.exceptionOrNull()?.message)

        // Host removes external guest -> guest cannot rejoin
        assertTrue(manager.removeParticipant(mtg.id, "host", "ext-1").isSuccess)
        assertTrue(manager.setMeetingLocked(mtg.id, "host", locked = false).isSuccess)
        val rejoinBlocked = manager.joinMeeting(mtg.id, "ext-1", "Advisor", externalInviteToken = inv.oneTimeInviteToken)
        assertEquals("ERR_PARTICIPANT_REMOVED_BY_HOST", rejoinBlocked.exceptionOrNull()?.message)

        // Meeting chat, raise hand, switch camera, reconnect & termination
        assertTrue(manager.sendMeetingChat(mtg.id, "bob", "Bob", "Audio is crystal clear!").isSuccess)
        assertTrue(manager.toggleRaiseHand(mtg.id, "bob").getOrThrow().handRaised)
        assertEquals(CameraFacing.BACK, manager.switchCamera())

        // Network interruption -> RECONNECTING -> reconnect -> ACTIVE
        assertEquals(MeetingState.RECONNECTING, manager.onNetworkInterrupted(mtg.id, "host").getOrThrow().state)
        assertEquals(MeetingState.ACTIVE, manager.attemptReconnect(mtg.id, "host").getOrThrow().state)

        // Non-host cannot end meeting; host ends meeting cleanly
        assertTrue(manager.endMeeting(mtg.id, "bob").isFailure)
        val ended = manager.endMeeting(mtg.id, "host").getOrThrow()
        assertEquals(MeetingState.ENDED, ended.state)
        assertEquals(RtcEngineStatus.DISCONNECTED, manager.localMediaState.value.rtcStatus)
    }

    @Test
    fun audioOnlyAndPermissionDenialsFailClosedWithoutLeakingAccess() = runTest {
        val meetingDao = InMemoryMeetingDao()
        val collabDao = InMemoryCollabDao().apply { seedMember("ws-1", "alice", "owner") }
        val manager = MeetingManager(meetingDao = meetingDao, collaborationDao = collabDao)

        // 1. Audio-only meeting strictly blocks enabling camera
        val audioMtg = manager.startInstantMeeting(
            workspaceId = "ws-1",
            hostUserId = "alice",
            hostDisplayName = "Alice",
            title = "Standup Audio",
            mode = MeetingMode.AUDIO_ONLY,
            permissions = MediaPermissionSnapshot(microphoneGranted = false, cameraGranted = true),
        ).getOrThrow()

        assertEquals(
            "ERR_AUDIO_ONLY_MEETING",
            manager.setCameraEnabled(audioMtg.id, "alice", enabled = true, cameraPermissionGranted = true).exceptionOrNull()?.message,
        )

        // 2. Denied microphone permission blocks unmute
        assertEquals(
            "ERR_MICROPHONE_PERMISSION_DENIED",
            manager.setMicrophoneMuted(audioMtg.id, "alice", muted = false, microphonePermissionGranted = false).exceptionOrNull()?.message,
        )

        // 3. Video meeting blocks camera if CAMERA permission denied & screen share if projection denied
        val videoMtg = manager.startInstantMeeting(
            workspaceId = "ws-1",
            hostUserId = "alice",
            hostDisplayName = "Alice",
            title = "Design Review",
            mode = MeetingMode.VIDEO,
            permissions = MediaPermissionSnapshot(microphoneGranted = true, cameraGranted = false),
        ).getOrThrow()

        assertEquals(
            "ERR_CAMERA_PERMISSION_DENIED",
            manager.setCameraEnabled(videoMtg.id, "alice", enabled = true, cameraPermissionGranted = false).exceptionOrNull()?.message,
        )
        assertEquals(
            "ERR_SCREEN_SHARE_PERMISSION_DENIED",
            manager.toggleScreenShare(videoMtg.id, "alice", enabled = true, screenSharePermissionGranted = false).exceptionOrNull()?.message,
        )
    }

    private class InMemoryMeetingDao : MeetingDao {
        val meetings = MutableStateFlow<Map<String, MeetingEntity>>(emptyMap())
        val participants = MutableStateFlow<List<MeetingParticipantEntity>>(emptyList())
        val invitations = LinkedHashMap<String, MeetingInvitationEntity>()
        val events = MutableStateFlow<List<MeetingEventEntity>>(emptyList())
        val transcripts = MutableStateFlow<List<MeetingTranscriptEntity>>(emptyList())
        val summaries = MutableStateFlow<List<MeetingSummaryEntity>>(emptyList())

        override fun observeWorkspaceMeetings(workspaceId: String): Flow<List<MeetingEntity>> =
            meetings.map { m -> m.values.filter { it.workspaceId == workspaceId } }
        override suspend fun findMeetingById(meetingId: String): MeetingEntity? = meetings.value[meetingId]
        override suspend fun upsertMeeting(meeting: MeetingEntity) { meetings.value = meetings.value + (meeting.id to meeting) }
        override suspend fun deleteMeetingById(meetingId: String) { meetings.value = meetings.value - meetingId }

        override fun observeParticipants(meetingId: String): Flow<List<MeetingParticipantEntity>> =
            participants.map { list -> list.filter { it.meetingId == meetingId } }
        override suspend fun findParticipants(meetingId: String): List<MeetingParticipantEntity> =
            participants.value.filter { it.meetingId == meetingId }
        override suspend fun findParticipant(meetingId: String, userId: String): MeetingParticipantEntity? =
            participants.value.firstOrNull { it.meetingId == meetingId && it.userId == userId }
        override suspend fun upsertParticipant(participant: MeetingParticipantEntity) {
            participants.value = participants.value.filterNot {
                it.meetingId == participant.meetingId && it.userId == participant.userId
            } + participant
        }

        override suspend fun findInvitationByDigest(digest: String): MeetingInvitationEntity? =
            invitations.values.firstOrNull { it.inviteDigestSha256 == digest }
        override suspend fun upsertInvitation(invitation: MeetingInvitationEntity) { invitations[invitation.id] = invitation }

        override fun observeEvents(meetingId: String): Flow<List<MeetingEventEntity>> =
            events.map { list -> list.filter { it.meetingId == meetingId } }
        override suspend fun findEvents(meetingId: String): List<MeetingEventEntity> =
            events.value.filter { it.meetingId == meetingId }
        override suspend fun insertEvent(event: MeetingEventEntity) { events.value = events.value + event }

        override fun observeTranscripts(meetingId: String): Flow<List<MeetingTranscriptEntity>> =
            transcripts.map { list -> list.filter { it.meetingId == meetingId } }
        override suspend fun findTranscripts(meetingId: String): List<MeetingTranscriptEntity> =
            transcripts.value.filter { it.meetingId == meetingId }
        override suspend fun deleteTranscriptsForMeeting(meetingId: String) {
            transcripts.value = transcripts.value.filterNot { it.meetingId == meetingId }
        }
        override suspend fun insertTranscript(transcript: MeetingTranscriptEntity) {
            transcripts.value = transcripts.value + transcript
        }

        override fun observeSummaries(meetingId: String): Flow<List<MeetingSummaryEntity>> =
            summaries.map { list -> list.filter { it.meetingId == meetingId } }
        override suspend fun findSummaries(meetingId: String): List<MeetingSummaryEntity> =
            summaries.value.filter { it.meetingId == meetingId }
        override suspend fun deleteSummariesForMeeting(meetingId: String) {
            summaries.value = summaries.value.filterNot { it.meetingId == meetingId }
        }
        override suspend fun upsertSummary(summary: MeetingSummaryEntity) {
            summaries.value = summaries.value.filterNot { it.id == summary.id } + summary
        }
    }

    private class InMemoryCollabDao : CollaborationDao {
        private val members = mutableListOf<WorkspaceMemberEntity>()
        fun seedMember(workspaceId: String, userId: String, role: String) {
            members += WorkspaceMemberEntity("m_${workspaceId}_$userId", workspaceId, userId, userId, role, 1L)
        }
        override fun observeWorkspaces(): Flow<List<WorkspaceEntity>> = MutableStateFlow(emptyList())
        override suspend fun findWorkspaceById(workspaceId: String): WorkspaceEntity? = null
        override suspend fun upsertWorkspace(workspace: WorkspaceEntity) {}
        override suspend fun deleteWorkspaceById(workspaceId: String) {}
        override fun observeMembers(workspaceId: String): Flow<List<WorkspaceMemberEntity>> = MutableStateFlow(members)
        override suspend fun findMembers(workspaceId: String): List<WorkspaceMemberEntity> = members
        override suspend fun findMember(workspaceId: String, userId: String): WorkspaceMemberEntity? =
            members.firstOrNull { it.workspaceId == workspaceId && it.userId == userId }
        override suspend fun upsertMember(member: WorkspaceMemberEntity) {}
        override suspend fun deleteMember(workspaceId: String, userId: String) {}
        override suspend fun findInvitations(workspaceId: String): List<WorkspaceInvitationEntity> = emptyList()
        override suspend fun findInvitationByDigest(digest: String): WorkspaceInvitationEntity? = null
        override suspend fun upsertInvitation(invitation: WorkspaceInvitationEntity) {}
        override fun observeChannels(workspaceId: String): Flow<List<ChannelEntity>> = MutableStateFlow(emptyList())
        override suspend fun findChannels(workspaceId: String): List<ChannelEntity> = emptyList()
        override suspend fun findChannelById(channelId: String): ChannelEntity? = null
        override suspend fun upsertChannel(channel: ChannelEntity) {}
        override fun observeMessages(channelId: String): Flow<List<ChatMessageEntity>> = MutableStateFlow(emptyList())
        override suspend fun findMessages(channelId: String): List<ChatMessageEntity> = emptyList()
        override suspend fun findMessagesPage(channelId: String, beforeTimestampMs: Long, limit: Int): List<ChatMessageEntity> = emptyList()
        override suspend fun findMessageById(messageId: String): ChatMessageEntity? = null
        override suspend fun findMessageByIdempotencyKey(idempotencyKey: String): ChatMessageEntity? = null
        override suspend fun findQueuedOfflineMessages(): List<ChatMessageEntity> = emptyList()
        override suspend fun searchMessages(workspaceId: String, query: String): List<ChatMessageEntity> = emptyList()
        override suspend fun upsertMessage(message: ChatMessageEntity) {}
        override fun observeWorkspaceSharedAiConversations(workspaceId: String): Flow<List<SharedAiConversationEntity>> = MutableStateFlow(emptyList())
        override suspend fun findWorkspaceSharedAiConversations(workspaceId: String): List<SharedAiConversationEntity> = emptyList()
        override suspend fun findPrivateAiConversations(ownerUserId: String): List<SharedAiConversationEntity> = emptyList()
        override suspend fun findSharedAiConversationById(conversationId: String): SharedAiConversationEntity? = null
        override suspend fun upsertSharedAiConversation(conversation: SharedAiConversationEntity) {}
    }
}
