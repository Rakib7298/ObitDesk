package com.orbitdesk.feature.meetings.assistant

import com.orbitdesk.core.database.dao.AuditEventDao
import com.orbitdesk.core.database.dao.MeetingDao
import com.orbitdesk.core.database.entity.AuditEventEntity
import com.orbitdesk.core.database.entity.MeetingEventEntity
import com.orbitdesk.core.database.entity.MeetingSummaryEntity
import com.orbitdesk.core.database.entity.MeetingTranscriptEntity
import com.orbitdesk.feature.meetings.model.MeetingState
import com.orbitdesk.feature.meetings.model.ParticipantRole
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class AiMeetingAssistantMode(val wireName: String, val label: String) {
    MEETING_NOTES("meeting_notes", "Meeting Notes"),
    LIVE_TRANSCRIPTION("live_transcription", "Live Transcription"),
    ACTION_TRACKER("action_tracker", "Action Tracker"),
    MEETING_SUMMARY("meeting_summary", "Meeting Summary"),
    DECISION_ASSISTANT("decision_assistant", "Decision Assistant"),
    FOLLOW_UP_GENERATOR("follow_up_generator", "Follow-up Generator"),
}

enum class SttProviderOption(
    val key: String,
    val label: String,
    val supportedLanguages: Set<String>,
    val sendsAudioExternally: Boolean,
) {
    OPENAI_WHISPER(
        key = "openai_whisper",
        label = "OpenAI Whisper (en-US / bn-BD)",
        supportedLanguages = setOf("en-US", "bn-BD", "en", "bn"),
        sendsAudioExternally = true,
    ),
    GEMINI_AUDIO(
        key = "gemini_audio",
        label = "Google Gemini Audio (en-US / bn-BD)",
        supportedLanguages = setOf("en-US", "bn-BD", "en", "bn"),
        sendsAudioExternally = true,
    ),
    LOCAL_MANUAL_NOTES(
        key = "local_manual",
        label = "Local Manual Notes (Zero External Audio)",
        supportedLanguages = setOf("en-US", "bn-BD", "en", "bn"),
        sendsAudioExternally = false,
    ),
}

data class MeetingTranscriptSegment(
    val id: String,
    val meetingId: String,
    val speakerName: String,
    val languageCode: String,
    val textSegment: String,
    val sttProviderKey: String,
    val consentVerified: Boolean,
    val createdAtMs: Long,
)

data class MeetingSummaryArtifact(
    val id: String,
    val meetingId: String,
    val mode: AiMeetingAssistantMode,
    val summaryMarkdown: String,
    val actionItems: List<String>,
    val decisions: List<String>,
    val providerKey: String,
    val createdAtMs: Long,
)

data class MeetingAiPrivacyState(
    val recordingEnabled: Boolean,
    val transcriptionEnabled: Boolean,
    val activeParticipantCount: Int,
    val consentedParticipantCount: Int,
    val unanimousConsentGranted: Boolean,
)

/**
 * Speech-to-text provider port. Called ONLY after unanimous active participant consent is verified.
 */
interface MeetingTranscriptionPort {
    suspend fun transcribeSegment(
        provider: SttProviderOption,
        languageCode: String,
        audioPayload: ByteArray,
    ): Result<String>
}

class UnconfiguredSttTranscriptionPort : MeetingTranscriptionPort {
    override suspend fun transcribeSegment(
        provider: SttProviderOption,
        languageCode: String,
        audioPayload: ByteArray,
    ): Result<String> {
        if (!provider.sendsAudioExternally) {
            return Result.success(audioPayload.toString(Charsets.UTF_8).trim())
        }
        return Result.failure(IllegalStateException("ERR_STT_PROVIDER_API_KEY_NOT_CONFIGURED"))
    }
}

/**
 * Optional, Consent-Gated AI Meeting Assistant Engine (M5.7).
 *
 * Non-negotiable privacy guarantees:
 * 1. Recording and AI transcription are ALWAYS disabled by default.
 * 2. Enabling recording or external STT requires UNANIMOUS explicit consent from every active participant.
 * 3. ANY active participant can stop AI processing or withdraw consent at any moment; doing so
 *    immediately halts recording/transcription WITHOUT disrupting the underlying WebRTC meeting call.
 * 4. No meeting audio is EVER transmitted to an external STT provider unless active verified consent holds.
 * 5. Retention purge cleanly deletes all persisted transcripts & summaries for a meeting.
 */
class AiMeetingAssistantEngine(
    private val meetingDao: MeetingDao,
    private val transcriptionPort: MeetingTranscriptionPort = UnconfiguredSttTranscriptionPort(),
    private val auditEventDao: AuditEventDao? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun observeTranscripts(meetingId: String): Flow<List<MeetingTranscriptSegment>> =
        meetingDao.observeTranscripts(meetingId).map { list -> list.map { it.toDomain() } }

    fun observeSummaries(meetingId: String): Flow<List<MeetingSummaryArtifact>> =
        meetingDao.observeSummaries(meetingId).map { list -> list.map { it.toDomain() } }

    suspend fun getPrivacyState(meetingId: String): Result<MeetingAiPrivacyState> {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        val active = activeParticipants(meetingId)
        val consented = active.count { it.recordingConsentGranted }
        return Result.success(
            MeetingAiPrivacyState(
                recordingEnabled = meeting.recordingEnabled,
                transcriptionEnabled = meeting.transcriptionEnabled,
                activeParticipantCount = active.size,
                consentedParticipantCount = consented,
                unanimousConsentGranted = active.isNotEmpty() && consented == active.size,
            ),
        )
    }

    suspend fun setParticipantConsent(
        meetingId: String,
        userId: String,
        granted: Boolean,
    ): Result<MeetingAiPrivacyState> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        val participant = meetingDao.findParticipant(meetingId, userId)
            ?: return@withLock Result.failure(SecurityException("ERR_NOT_IN_MEETING"))

        meetingDao.upsertParticipant(participant.copy(recordingConsentGranted = granted))
        recordEvent(
            meetingId,
            if (granted) "AI_CONSENT_GRANTED" else "AI_CONSENT_WITHDRAWN",
            userId,
            "${participant.displayName} set AI/recording consent=$granted",
        )

        // If any participant withdraws consent, IMMEDIATELY halt recording & transcription!
        if (!granted && (meeting.recordingEnabled || meeting.transcriptionEnabled)) {
            meetingDao.upsertMeeting(
                meeting.copy(
                    recordingEnabled = false,
                    transcriptionEnabled = false,
                    updatedAtMs = clockMs(),
                ),
            )
            recordEvent(
                meetingId,
                "AI_PROCESSING_HALTED_ON_WITHDRAWAL",
                userId,
                "Recording & AI transcription halted immediately because consent was withdrawn",
            )
            recordAudit("MEETING_AI_HALTED", "Consent withdrawn; recording & AI transcription disabled")
        }

        getPrivacyState(meetingId)
    }

    suspend fun enableAiProcessing(
        meetingId: String,
        actorUserId: String,
        enableRecording: Boolean,
        enableTranscription: Boolean,
        sttProvider: SttProviderOption,
        languageCode: String = "en-US",
    ): Result<MeetingAiPrivacyState> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (meeting.state == MeetingState.ENDED.wireName) {
            return@withLock Result.failure(IllegalStateException("ERR_MEETING_ALREADY_ENDED"))
        }
        val actor = meetingDao.findParticipant(meetingId, actorUserId)
        val isHost = meeting.hostUserId == actorUserId ||
            actor?.role == ParticipantRole.HOST.wireName ||
            actor?.role == ParticipantRole.CO_HOST.wireName
        if (!isHost) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        if (languageCode !in sttProvider.supportedLanguages) {
            return@withLock Result.failure(IllegalArgumentException("ERR_LANGUAGE_UNSUPPORTED_BY_STT"))
        }

        val active = activeParticipants(meetingId)
        if (active.isEmpty() || active.any { !it.recordingConsentGranted }) {
            recordAudit("MEETING_AI_CONSENT_BLOCKED", "Blocked enabling recording/AI without unanimous participant consent")
            return@withLock Result.failure(SecurityException("ERR_PARTICIPANT_CONSENT_REQUIRED"))
        }

        val updated = meeting.copy(
            recordingEnabled = enableRecording,
            transcriptionEnabled = enableTranscription,
            updatedAtMs = clockMs(),
        )
        meetingDao.upsertMeeting(updated)
        recordEvent(
            meetingId,
            "AI_PROCESSING_ENABLED",
            actorUserId,
            "Recording=$enableRecording, Transcription=$enableTranscription (${sttProvider.key}, lang=$languageCode)",
        )
        recordAudit(
            "MEETING_AI_ENABLED",
            "Enabled consent-verified meeting AI (recording=$enableRecording, stt=${sttProvider.key}, lang=$languageCode)",
        )
        getPrivacyState(meetingId)
    }

    /**
     * ANY active participant can stop recording & AI transcription immediately without affecting
     * the underlying WebRTC meeting call.
     */
    suspend fun stopAiProcessingImmediately(
        meetingId: String,
        actorUserId: String,
    ): Result<MeetingAiPrivacyState> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        val actor = meetingDao.findParticipant(meetingId, actorUserId)
        if (actor == null && meeting.hostUserId != actorUserId) {
            return@withLock Result.failure(SecurityException("ERR_NOT_IN_MEETING"))
        }
        meetingDao.upsertMeeting(
            meeting.copy(
                recordingEnabled = false,
                transcriptionEnabled = false,
                updatedAtMs = clockMs(),
            ),
        )
        recordEvent(meetingId, "AI_PROCESSING_STOPPED", actorUserId, "Recording & AI processing stopped immediately")
        recordAudit("MEETING_AI_STOPPED", "Participant stopped meeting recording & AI processing")
        getPrivacyState(meetingId)
    }

    suspend fun ingestAudioSegmentForTranscription(
        meetingId: String,
        speakerName: String,
        audioPayload: ByteArray,
        sttProvider: SttProviderOption,
        languageCode: String = "en-US",
    ): Result<MeetingTranscriptSegment> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        val active = activeParticipants(meetingId)
        val unanimous = active.isNotEmpty() && active.all { it.recordingConsentGranted }

        // Fail closed BEFORE touching any external STT provider!
        if (!meeting.transcriptionEnabled || !unanimous) {
            recordAudit("MEETING_STT_BLOCKED", "Blocked audio transmission: missing active verified consent")
            return@withLock Result.failure(SecurityException("ERR_CONSENT_REQUIRED_BEFORE_TRANSMISSION"))
        }
        if (languageCode !in sttProvider.supportedLanguages) {
            return@withLock Result.failure(IllegalArgumentException("ERR_LANGUAGE_UNSUPPORTED_BY_STT"))
        }

        val text = transcriptionPort.transcribeSegment(sttProvider, languageCode, audioPayload)
            .getOrElse { return@withLock Result.failure(it) }
            .trim()
        if (text.isEmpty()) {
            return@withLock Result.failure(IllegalArgumentException("ERR_EMPTY_TRANSCRIPT"))
        }

        val entity = MeetingTranscriptEntity(
            id = "mtr_${UUID.randomUUID().toString().replace("-", "").take(14)}",
            meetingId = meetingId,
            speakerName = speakerName.trim().ifEmpty { "Speaker" },
            languageCode = languageCode,
            textSegment = text,
            sttProviderKey = sttProvider.key,
            consentVerified = true,
            createdAtMs = clockMs(),
        )
        meetingDao.insertTranscript(entity)
        Result.success(entity.toDomain())
    }

    fun generateMeetingAgenda(meetingTitle: String, topics: List<String>): String {
        val cleanTopics = topics.map { it.trim() }.filter { it.isNotEmpty() }
        val lines = buildString {
            appendLine("# Agenda: ${meetingTitle.trim().ifEmpty { "OrbitDesk Meeting" }}")
            appendLine()
            appendLine("## Privacy Notice")
            appendLine("- Recording and AI transcription are disabled by default and require unanimous participant consent.")
            appendLine()
            appendLine("## Discussion Topics")
            if (cleanTopics.isEmpty()) {
                appendLine("1. Status updates & blockers")
                appendLine("2. Key decisions & owners")
                appendLine("3. Next steps & follow-up tasks")
            } else {
                cleanTopics.forEachIndexed { idx, topic ->
                    appendLine("${idx + 1}. $topic")
                }
            }
        }
        return lines.trim()
    }

    suspend fun generateAssistantOutput(
        meetingId: String,
        actorUserId: String,
        mode: AiMeetingAssistantMode,
        providerKey: String = "local_extractive",
    ): Result<MeetingSummaryArtifact> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        val isParticipant = meeting.hostUserId == actorUserId ||
            meetingDao.findParticipant(meetingId, actorUserId) != null
        if (!isParticipant) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }

        val segments = meetingDao.findTranscripts(meetingId)
        val chatEvents = meetingDao.findEvents(meetingId).filter { it.eventType == "MEETING_CHAT" }
        val corpus = segments.map { "${it.speakerName}: ${it.textSegment}" } + chatEvents.map { it.summary }

        val actionItems = corpus.filter { line ->
            val l = line.lowercase()
            l.contains("action:") || l.contains("todo") || l.contains("will ") || l.contains("assign") || l.contains("করবে") || l.contains("কাজ")
        }.ifEmpty {
            if (corpus.isEmpty()) emptyList() else listOf("Review discussion notes and confirm owners for next milestone.")
        }

        val decisions = corpus.filter { line ->
            val l = line.lowercase()
            l.contains("decided") || l.contains("approved") || l.contains("agreed") || l.contains("সিদ্ধান্ত")
        }

        val markdown = buildString {
            appendLine("# ${mode.label}: ${meeting.title}")
            appendLine("- Mode: `${mode.wireName}` · Provider: `$providerKey` · Segments analyzed: ${segments.size}")
            appendLine()
            appendLine("## Key Points")
            if (corpus.isEmpty()) {
                appendLine("- No verified transcript segments or chat notes recorded yet.")
            } else {
                corpus.take(8).forEach { appendLine("- $it") }
            }
            if (decisions.isNotEmpty()) {
                appendLine()
                appendLine("## Decisions")
                decisions.forEach { appendLine("- $it") }
            }
            if (actionItems.isNotEmpty()) {
                appendLine()
                appendLine("## Action Items / Follow-Ups")
                actionItems.forEach { appendLine("- [ ] $it") }
            }
        }.trim()

        val entity = MeetingSummaryEntity(
            id = "msum_${UUID.randomUUID().toString().replace("-", "").take(14)}",
            meetingId = meetingId,
            assistantMode = mode.wireName,
            summaryMarkdown = markdown,
            actionItemsJson = json.encodeToString(actionItems),
            decisionsJson = json.encodeToString(decisions),
            providerKey = providerKey,
            createdAtMs = clockMs(),
        )
        meetingDao.upsertSummary(entity)
        Result.success(entity.toDomain())
    }

    suspend fun searchTranscripts(
        meetingId: String,
        actorUserId: String,
        query: String,
    ): Result<List<MeetingTranscriptSegment>> {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (meeting.hostUserId != actorUserId && meetingDao.findParticipant(meetingId, actorUserId) == null) {
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val clean = query.trim()
        if (clean.isEmpty()) return Result.success(emptyList())
        val hits = meetingDao.findTranscripts(meetingId)
            .filter {
                it.textSegment.contains(clean, ignoreCase = true) ||
                    it.speakerName.contains(clean, ignoreCase = true)
            }
            .map { it.toDomain() }
        return Result.success(hits)
    }

    suspend fun exportMeetingNotesMarkdown(
        meetingId: String,
        actorUserId: String,
    ): Result<String> {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (meeting.hostUserId != actorUserId && meetingDao.findParticipant(meetingId, actorUserId) == null) {
            return Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        val transcripts = meetingDao.findTranscripts(meetingId)
        val summaries = meetingDao.findSummaries(meetingId)
        val md = buildString {
            appendLine("# OrbitDesk Meeting Export: ${meeting.title}")
            appendLine("- Room: `${meeting.roomName}`")
            appendLine("- Mode: `${meeting.mode}`")
            appendLine("- Verified Transcripts: ${transcripts.size}")
            appendLine()
            if (summaries.isNotEmpty()) {
                appendLine(summaries.first().summaryMarkdown)
                appendLine()
            }
            if (transcripts.isNotEmpty()) {
                appendLine("## Verified Transcript")
                transcripts.forEach { t ->
                    appendLine("- **[${t.languageCode}] ${t.speakerName}:** ${t.textSegment}")
                }
            }
        }.trim()
        return Result.success(md)
    }

    suspend fun purgeMeetingAiData(meetingId: String, actorUserId: String): Result<Unit> = mutex.withLock {
        val meeting = meetingDao.findMeetingById(meetingId)
            ?: return@withLock Result.failure(IllegalArgumentException("ERR_MEETING_NOT_FOUND"))
        if (meeting.hostUserId != actorUserId) {
            return@withLock Result.failure(SecurityException("ERR_PERMISSION_DENIED"))
        }
        meetingDao.deleteTranscriptsForMeeting(meetingId)
        meetingDao.deleteSummariesForMeeting(meetingId)
        recordAudit("MEETING_AI_DATA_PURGED", "Purged meeting transcripts & AI summaries per retention policy")
        Result.success(Unit)
    }

    private suspend fun activeParticipants(meetingId: String) =
        meetingDao.findParticipants(meetingId).filter {
            it.leftAtMs == null &&
                it.role != ParticipantRole.WAITING.wireName &&
                it.role != ParticipantRole.REMOVED.wireName
        }

    private suspend fun recordEvent(meetingId: String, type: String, actorUserId: String, summary: String) {
        meetingDao.insertEvent(
            MeetingEventEntity(
                id = "mev_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                meetingId = meetingId,
                eventType = type,
                actorUserId = actorUserId,
                summary = summary,
                createdAtMs = clockMs(),
            ),
        )
    }

    private suspend fun recordAudit(eventType: String, summary: String) {
        auditEventDao?.insert(
            AuditEventEntity(
                id = UUID.randomUUID().toString(),
                eventType = eventType,
                severity = "info",
                redactedSummary = summary,
                actorScope = "feature.meetings.assistant",
                createdAtMs = clockMs(),
            ),
        )
    }

    private fun MeetingTranscriptEntity.toDomain() = MeetingTranscriptSegment(
        id = id,
        meetingId = meetingId,
        speakerName = speakerName,
        languageCode = languageCode,
        textSegment = textSegment,
        sttProviderKey = sttProviderKey,
        consentVerified = consentVerified,
        createdAtMs = createdAtMs,
    )

    private fun MeetingSummaryEntity.toDomain() = MeetingSummaryArtifact(
        id = id,
        meetingId = meetingId,
        mode = AiMeetingAssistantMode.entries.firstOrNull { it.wireName == assistantMode }
            ?: AiMeetingAssistantMode.MEETING_SUMMARY,
        summaryMarkdown = summaryMarkdown,
        actionItems = runCatching { json.decodeFromString<List<String>>(actionItemsJson) }.getOrDefault(emptyList()),
        decisions = runCatching { json.decodeFromString<List<String>>(decisionsJson) }.getOrDefault(emptyList()),
        providerKey = providerKey,
        createdAtMs = createdAtMs,
    )
}
