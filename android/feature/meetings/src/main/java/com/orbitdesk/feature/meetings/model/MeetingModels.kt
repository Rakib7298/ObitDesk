package com.orbitdesk.feature.meetings.model

import kotlinx.serialization.Serializable

@Serializable
enum class MeetingMode(val wireName: String) {
    AUDIO_ONLY("audio_only"),
    VIDEO("video"),
}

@Serializable
enum class MeetingState(val wireName: String) {
    SCHEDULED("scheduled"),
    LOBBY("lobby"),
    ACTIVE("active"),
    RECONNECTING("reconnecting"),
    ENDED("ended"),
}

@Serializable
enum class ParticipantRole(val wireName: String) {
    HOST("host"),
    CO_HOST("co_host"),
    PARTICIPANT("participant"),
    WAITING("waiting"),
    REMOVED("removed"),
}

@Serializable
enum class NetworkQuality(val wireName: String, val label: String) {
    EXCELLENT("excellent", "HD Excellent"),
    GOOD("good", "Good"),
    POOR("poor", "Low Bandwidth"),
    RECONNECTING("reconnecting", "Reconnecting…"),
}

@Serializable
enum class AudioOutputRoute(val label: String) {
    SPEAKERPHONE("Speaker"),
    EARPIECE("Earpiece"),
    BLUETOOTH("Bluetooth"),
    WIRED_HEADSET("Headset"),
}

@Serializable
enum class CameraFacing(val label: String) {
    FRONT("Front"),
    BACK("Back"),
}

enum class RtcEngineStatus(val label: String) {
    SFU_NOT_CONFIGURED("SFU Local Signaling Only (LiveKit URL Not Configured)"),
    CONNECTING("Connecting to LiveKit SFU…"),
    CONNECTED("LiveKit SFU Connected (DTLS-SRTP)"),
    RECONNECTING("Reconnecting ICE / SFU…"),
    DISCONNECTED("Disconnected"),
    FAILED("Connection Failed"),
}

data class MediaPermissionSnapshot(
    val microphoneGranted: Boolean = false,
    val cameraGranted: Boolean = false,
    val screenShareGranted: Boolean = false,
)

data class LiveKitSfuConfig(
    val serverWsUrl: String,
    val stunUrls: List<String> = listOf("stun:stun.l.google.com:19302"),
    val turnUrls: List<String> = emptyList(),
    val simulcastEnabled: Boolean = true,
    val dynacastEnabled: Boolean = true,
)

data class Meeting(
    val id: String,
    val workspaceId: String,
    val title: String,
    val hostUserId: String,
    val roomName: String,
    val mode: MeetingMode,
    val state: MeetingState,
    val scheduledStartMs: Long?,
    val startedAtMs: Long?,
    val endedAtMs: Long?,
    val isLocked: Boolean,
    val waitingRoomEnabled: Boolean,
    val recordingEnabled: Boolean,
    val transcriptionEnabled: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

data class MeetingParticipant(
    val id: String,
    val meetingId: String,
    val userId: String,
    val displayName: String,
    val role: ParticipantRole,
    val isMuted: Boolean,
    val isCameraOn: Boolean,
    val isScreenSharing: Boolean,
    val handRaised: Boolean,
    val networkQuality: NetworkQuality,
    val recordingConsentGranted: Boolean,
    val joinedAtMs: Long,
    val leftAtMs: Long?,
)

data class CreatedMeetingInvitation(
    val invitationId: String,
    val meetingId: String,
    val inviteeLabel: String,
    /** Shown once to the host; ONLY its SHA-256 digest is persisted in Room / PostgreSQL. */
    val oneTimeInviteToken: String,
    val expiresAtMs: Long,
)

data class MeetingEvent(
    val id: String,
    val meetingId: String,
    val eventType: String,
    val actorUserId: String,
    val summary: String,
    val createdAtMs: Long,
)

data class LocalMediaState(
    val activeMeetingId: String? = null,
    val rtcStatus: RtcEngineStatus = RtcEngineStatus.SFU_NOT_CONFIGURED,
    val audioRoute: AudioOutputRoute = AudioOutputRoute.SPEAKERPHONE,
    val cameraFacing: CameraFacing = CameraFacing.FRONT,
    val audioFocusHeld: Boolean = false,
)
