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
import com.orbitdesk.feature.meetings.assistant.AiMeetingAssistantEngine
import com.orbitdesk.feature.meetings.assistant.AiMeetingAssistantMode
import com.orbitdesk.feature.meetings.assistant.MeetingTranscriptionPort
import com.orbitdesk.feature.meetings.assistant.SttProviderOption
import com.orbitdesk.feature.meetings.engine.MeetingManager
import com.orbitdesk.feature.meetings.model.MeetingMode
import com.orbitdesk.feature.meetings.model.MeetingState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiMeetingAssistantPrivacyTest {

    @Test
    fun blocksRecordingAndExternalSttUntilUnanimousConsentAndHaltsImmediatelyOnWithdrawal() = runTest {
        val meetingDao = FakeMeetingDao()
        val collabDao = FakeCollabDao().apply {
            seedMember("ws-1", "host", "owner")
            seedMember("ws-1", "bob", "member")
        }
        var externalSttCalls = 0
        val spyStt = object : MeetingTranscriptionPort {
            override suspend fun transcribeSegment(
                provider: SttProviderOption,
                languageCode: String,
                audioPayload: ByteArray,
            ): Result<String> {
                externalSttCalls++
                return Result.success(audioPayload.toString(Charsets.UTF_8))
            }
        }

        val meetingManager = MeetingManager(meetingDao = meetingDao, collaborationDao = collabDao)
        val assistant = AiMeetingAssistantEngine(meetingDao = meetingDao, transcriptionPort = spyStt)

        val mtg = meetingManager.startInstantMeeting(
            workspaceId = "ws-1",
            hostUserId = "host",
            hostDisplayName = "Host",
            title = "Bangla + English Product Sync",
            mode = MeetingMode.VIDEO,
        ).getOrThrow()
        meetingManager.joinMeeting(mtg.id, "bob", "Bob").getOrThrow()

        // 1. Attempt to enable AI/recording BEFORE consent -> MUST FAIL CLOSED, 0 external STT calls
        val blockedEnable = assistant.enableAiProcessing(
            meetingId = mtg.id,
            actorUserId = "host",
            enableRecording = true,
            enableTranscription = true,
            sttProvider = SttProviderOption.OPENAI_WHISPER,
            languageCode = "bn-BD",
        )
        assertEquals("ERR_PARTICIPANT_CONSENT_REQUIRED", blockedEnable.exceptionOrNull()?.message)

        val blockedIngest = assistant.ingestAudioSegmentForTranscription(
            meetingId = mtg.id,
            speakerName = "Host",
            audioPayload = "Audio without consent".toByteArray(),
            sttProvider = SttProviderOption.OPENAI_WHISPER,
            languageCode = "en-US",
        )
        assertEquals("ERR_CONSENT_REQUIRED_BEFORE_TRANSMISSION", blockedIngest.exceptionOrNull()?.message)
        assertEquals("Zero audio bytes may reach external STT without consent", 0, externalSttCalls)

        // 2. Only host consents (Bob hasn't) -> STILL BLOCKED!
        assistant.setParticipantConsent(mtg.id, "host", granted = true).getOrThrow()
        assertTrue(
            assistant.enableAiProcessing(
                mtg.id, "host", enableRecording = true, enableTranscription = true,
                sttProvider = SttProviderOption.OPENAI_WHISPER, languageCode = "bn-BD",
            ).isFailure,
        )

        // 3. Bob consents -> Unanimous consent achieved -> Bangla + English transcription succeeds!
        val consentState = assistant.setParticipantConsent(mtg.id, "bob", granted = true).getOrThrow()
        assertTrue(consentState.unanimousConsentGranted)

        val enabled = assistant.enableAiProcessing(
            mtg.id, "host", enableRecording = false, enableTranscription = true,
            sttProvider = SttProviderOption.OPENAI_WHISPER, languageCode = "bn-BD",
        ).getOrThrow()
        assertTrue(enabled.transcriptionEnabled)

        val bnSeg = assistant.ingestAudioSegmentForTranscription(
            mtg.id, "Host", "আমরা আজকে M5.7 রিলিজ করার সিদ্ধান্ত নিয়েছি।".toByteArray(),
            SttProviderOption.OPENAI_WHISPER, "bn-BD",
        ).getOrThrow()
        val enSeg = assistant.ingestAudioSegmentForTranscription(
            mtg.id, "Bob", "Action: Bob will finalize the security checklist and we agreed on LiveKit SFU.".toByteArray(),
            SttProviderOption.GEMINI_AUDIO, "en-US",
        ).getOrThrow()
        assertEquals("bn-BD", bnSeg.languageCode)
        assertEquals("en-US", enSeg.languageCode)
        assertTrue(bnSeg.consentVerified && enSeg.consentVerified)
        assertEquals(2, externalSttCalls)

        // 4. Generate summary, action items, decisions, search, export
        val agenda = assistant.generateMeetingAgenda(mtg.title, listOf("Privacy Audit", "Release Gate"))
        assertTrue(agenda.contains("Recording and AI transcription are disabled by default"))

        val summary = assistant.generateAssistantOutput(mtg.id, "bob", AiMeetingAssistantMode.MEETING_SUMMARY).getOrThrow()
        assertTrue(summary.actionItems.isNotEmpty())
        assertTrue(summary.decisions.isNotEmpty())

        val searchHits = assistant.searchTranscripts(mtg.id, "bob", "LiveKit").getOrThrow()
        assertEquals(1, searchHits.size)

        val exported = assistant.exportMeetingNotesMarkdown(mtg.id, "host").getOrThrow()
        assertTrue(exported.contains("OrbitDesk Meeting Export"))
        assertTrue(exported.contains("bn-BD"))

        // 5. Bob withdraws consent -> AI immediately halts while underlying meeting stays ACTIVE!
        val afterWithdraw = assistant.setParticipantConsent(mtg.id, "bob", granted = false).getOrThrow()
        assertFalse(afterWithdraw.transcriptionEnabled)
        assertFalse(afterWithdraw.recordingEnabled)
        assertEquals(MeetingState.ACTIVE.wireName, meetingDao.findMeetingById(mtg.id)?.state)

        // Further audio ingestion MUST be blocked again
        assertTrue(
            assistant.ingestAudioSegmentForTranscription(
                mtg.id, "Host", "More audio".toByteArray(), SttProviderOption.OPENAI_WHISPER, "en-US",
            ).isFailure,
        )
        assertEquals(2, externalSttCalls)

        // 6. Retention purge deletes all transcripts & summaries cleanly
        assertTrue(assistant.purgeMeetingAiData(mtg.id, "host").isSuccess)
        assertTrue(meetingDao.findTranscripts(mtg.id).isEmpty())
        assertTrue(meetingDao.findSummaries(mtg.id).isEmpty())
    }

    private class FakeMeetingDao : MeetingDao {
        private val meetings = MutableStateFlow<Map<String, MeetingEntity>>(emptyMap())
        private val participants = MutableStateFlow<List<MeetingParticipantEntity>>(emptyList())
        private val events = MutableStateFlow<List<MeetingEventEntity>>(emptyList())
        private val transcripts = MutableStateFlow<List<MeetingTranscriptEntity>>(emptyList())
        private val summaries = MutableStateFlow<List<MeetingSummaryEntity>>(emptyList())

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
        override suspend fun findInvitationByDigest(digest: String): MeetingInvitationEntity? = null
        override suspend fun upsertInvitation(invitation: MeetingInvitationEntity) {}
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

    private class FakeCollabDao : CollaborationDao {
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
