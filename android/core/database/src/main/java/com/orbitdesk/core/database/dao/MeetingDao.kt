package com.orbitdesk.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.orbitdesk.core.database.entity.MeetingEntity
import com.orbitdesk.core.database.entity.MeetingEventEntity
import com.orbitdesk.core.database.entity.MeetingInvitationEntity
import com.orbitdesk.core.database.entity.MeetingParticipantEntity
import com.orbitdesk.core.database.entity.MeetingSummaryEntity
import com.orbitdesk.core.database.entity.MeetingTranscriptEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MeetingDao {
    @Query("SELECT * FROM meetings WHERE workspace_id = :workspaceId ORDER BY updated_at_ms DESC")
    fun observeWorkspaceMeetings(workspaceId: String): Flow<List<MeetingEntity>>

    @Query("SELECT * FROM meetings WHERE id = :meetingId LIMIT 1")
    suspend fun findMeetingById(meetingId: String): MeetingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeeting(meeting: MeetingEntity)

    @Query("DELETE FROM meetings WHERE id = :meetingId")
    suspend fun deleteMeetingById(meetingId: String)

    // Participants
    @Query("SELECT * FROM meeting_participants WHERE meeting_id = :meetingId ORDER BY joined_at_ms ASC")
    fun observeParticipants(meetingId: String): Flow<List<MeetingParticipantEntity>>

    @Query("SELECT * FROM meeting_participants WHERE meeting_id = :meetingId ORDER BY joined_at_ms ASC")
    suspend fun findParticipants(meetingId: String): List<MeetingParticipantEntity>

    @Query("SELECT * FROM meeting_participants WHERE meeting_id = :meetingId AND user_id = :userId LIMIT 1")
    suspend fun findParticipant(meetingId: String, userId: String): MeetingParticipantEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertParticipant(participant: MeetingParticipantEntity)

    // Invitations
    @Query("SELECT * FROM meeting_invitations WHERE invite_digest_sha256 = :digest LIMIT 1")
    suspend fun findInvitationByDigest(digest: String): MeetingInvitationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertInvitation(invitation: MeetingInvitationEntity)

    // Events & Meeting Chat
    @Query("SELECT * FROM meeting_events WHERE meeting_id = :meetingId ORDER BY created_at_ms ASC")
    fun observeEvents(meetingId: String): Flow<List<MeetingEventEntity>>

    @Query("SELECT * FROM meeting_events WHERE meeting_id = :meetingId ORDER BY created_at_ms ASC")
    suspend fun findEvents(meetingId: String): List<MeetingEventEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: MeetingEventEntity)

    // Transcripts & Summaries (M5.7 AI Meeting Assistant)
    @Query("SELECT * FROM meeting_transcripts WHERE meeting_id = :meetingId ORDER BY created_at_ms ASC")
    fun observeTranscripts(meetingId: String): Flow<List<MeetingTranscriptEntity>>

    @Query("SELECT * FROM meeting_transcripts WHERE meeting_id = :meetingId ORDER BY created_at_ms ASC")
    suspend fun findTranscripts(meetingId: String): List<MeetingTranscriptEntity>

    @Query("DELETE FROM meeting_transcripts WHERE meeting_id = :meetingId")
    suspend fun deleteTranscriptsForMeeting(meetingId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTranscript(transcript: MeetingTranscriptEntity)

    @Query("SELECT * FROM meeting_summaries WHERE meeting_id = :meetingId ORDER BY created_at_ms DESC")
    fun observeSummaries(meetingId: String): Flow<List<MeetingSummaryEntity>>

    @Query("SELECT * FROM meeting_summaries WHERE meeting_id = :meetingId ORDER BY created_at_ms DESC")
    suspend fun findSummaries(meetingId: String): List<MeetingSummaryEntity>

    @Query("DELETE FROM meeting_summaries WHERE meeting_id = :meetingId")
    suspend fun deleteSummariesForMeeting(meetingId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSummary(summary: MeetingSummaryEntity)
}
