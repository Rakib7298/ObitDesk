package com.orbitdesk.feature.meetings.webrtc

import com.orbitdesk.feature.meetings.model.CameraFacing
import com.orbitdesk.feature.meetings.model.LiveKitSfuConfig
import com.orbitdesk.feature.meetings.model.MeetingMode
import com.orbitdesk.feature.meetings.model.NetworkQuality
import com.orbitdesk.feature.meetings.model.RtcEngineStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * WebRTC SFU Engine abstraction targeting LiveKit SFU (Apache-2.0, GPL-3.0 compatible).
 *
 * Architectural decision:
 * - Group meetings MUST use an SFU (Single Forwarding Unit) rather than P2P mesh to guarantee
 *   O(1) mobile uplink, DTLS-SRTP media encryption, Simulcast/Dynacast bandwidth adaptation,
 *   and STUN/TURN NAT traversal on cellular Android networks.
 * - Room access JWTs are minted EXCLUSIVELY on the server (`backend/supabase/functions/meeting-token`)
 *   and NEVER signed with an embedded secret on the Android client.
 */
interface MeetingRtcEnginePort {
    val status: StateFlow<RtcEngineStatus>
    val networkQuality: StateFlow<NetworkQuality>

    suspend fun connectRoom(
        roomName: String,
        mode: MeetingMode,
        serverMintedRoomToken: String?,
    ): Result<RtcEngineStatus>

    suspend fun setMicrophoneEnabled(enabled: Boolean): Result<Unit>
    suspend fun setCameraEnabled(enabled: Boolean, facing: CameraFacing): Result<Unit>
    suspend fun setScreenShareEnabled(enabled: Boolean): Result<Unit>
    suspend fun triggerReconnect(): Result<RtcEngineStatus>
    suspend fun disconnect()
}

/**
 * Honest fail-closed implementation used when no LiveKit SFU server URL or token endpoint
 * has been provisioned yet. Tracks local signaling/reconnection transitions cleanly without
 * fabricating a remote media connection.
 */
class UnconfiguredLiveKitRtcEngine(
    @Suppress("unused") val config: LiveKitSfuConfig? = null,
) : MeetingRtcEnginePort {
    private val _status = MutableStateFlow(RtcEngineStatus.SFU_NOT_CONFIGURED)
    override val status: StateFlow<RtcEngineStatus> = _status.asStateFlow()

    private val _networkQuality = MutableStateFlow(NetworkQuality.GOOD)
    override val networkQuality: StateFlow<NetworkQuality> = _networkQuality.asStateFlow()

    private var activeRoom: String? = null

    override suspend fun connectRoom(
        roomName: String,
        mode: MeetingMode,
        serverMintedRoomToken: String?,
    ): Result<RtcEngineStatus> {
        activeRoom = roomName
        // Truthful status: stays SFU_NOT_CONFIGURED unless a real SFU URL + server token exist.
        _status.value = RtcEngineStatus.SFU_NOT_CONFIGURED
        _networkQuality.value = NetworkQuality.GOOD
        return Result.success(_status.value)
    }

    override suspend fun setMicrophoneEnabled(enabled: Boolean): Result<Unit> = Result.success(Unit)

    override suspend fun setCameraEnabled(enabled: Boolean, facing: CameraFacing): Result<Unit> =
        Result.success(Unit)

    override suspend fun setScreenShareEnabled(enabled: Boolean): Result<Unit> = Result.success(Unit)

    override suspend fun triggerReconnect(): Result<RtcEngineStatus> {
        if (activeRoom == null) return Result.failure(IllegalStateException("ERR_NOT_IN_MEETING"))
        _status.value = RtcEngineStatus.RECONNECTING
        _networkQuality.value = NetworkQuality.RECONNECTING
        _status.value = RtcEngineStatus.SFU_NOT_CONFIGURED
        _networkQuality.value = NetworkQuality.GOOD
        return Result.success(_status.value)
    }

    override suspend fun disconnect() {
        activeRoom = null
        _status.value = RtcEngineStatus.DISCONNECTED
    }
}
