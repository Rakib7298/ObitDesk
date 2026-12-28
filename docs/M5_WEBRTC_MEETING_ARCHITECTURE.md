# OrbitDesk 1.0 — M5.6 Voice & Video Meetings Architecture (WebRTC / LiveKit SFU)

## 1. SFU Architecture Evaluation & Selection
- **Selected SFU:** **LiveKit SFU** (`Apache-2.0`, fully compatible with OrbitDesk's `GPL-3.0-or-later` license; supports both managed LiveKit Cloud and self-hosted Docker/Kubernetes deployments).
- **Why NOT Pure P2P Mesh:** A peer-to-peer mesh requires each Android client to encode and upload $N-1$ media streams ($O(N^2)$ total links), causing rapid battery drain, CPU throttling, and uplink collapse beyond 3–4 participants on mobile networks. LiveKit SFU keeps mobile uplink at $O(1)$ with Simulcast/Dynacast adaptive bitrate downlinks, integrated STUN/TURN NAT traversal, and mandatory DTLS-SRTP media encryption.

## 2. Implemented Components (`:feature:meetings`)
- **Domain & Media Models:** [MeetingModels.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/meetings/src/main/java/com/orbitdesk/feature/meetings/model/MeetingModels.kt)
- **WebRTC SFU Port:** [MeetingRtcEnginePort.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/meetings/src/main/java/com/orbitdesk/feature/meetings/webrtc/MeetingRtcEnginePort.kt) — cleanly decouples signaling, reconnection, and media toggles from the SFU transport; ships `UnconfiguredLiveKitRtcEngine` which reports `SFU_NOT_CONFIGURED` transparently until LiveKit server URL + token endpoint are deployed.
- **Android AudioFocus & Routing:** [AndroidMeetingAudioFocusController.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/meetings/src/main/java/com/orbitdesk/feature/meetings/audio/AndroidMeetingAudioFocusController.kt) — acquires `AUDIOFOCUS_GAIN_TRANSIENT` (`USAGE_VOICE_COMMUNICATION`, `MODE_IN_COMMUNICATION`), routes Speakerphone / Earpiece / Bluetooth / Wired Headset via API 31+ `setCommunicationDevice` (with legacy fallback), and guarantees deterministic `release()` on leave/end.
- **Meeting Lifecycle Coordinator:** [MeetingManager.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/meetings/src/main/java/com/orbitdesk/feature/meetings/engine/MeetingManager.kt) — instant & scheduled meetings, audio-only & video modes, waiting room admission, host meeting lock, participant removal (blocks rejoin), SHA-256 expiring external invitation links, runtime permission enforcement (`RECORD_AUDIO`, `CAMERA`, `MediaProjection`), camera flip, raise hand, in-meeting chat, network interruption & ICE reconnection, and leak-free termination.
- **UI (`:app`):** [MeetingsScreens.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/app/src/main/java/com/orbitdesk/app/ui/screens/MeetingsScreens.kt) wired to `OrbitRoute.MEETINGS` with runtime permission request dialogs.

## 3. Deployable Server-Side Signaling & Token Minting (`backend/supabase/`)
- [003_orbitdesk_m5_meetings_rls.sql](file:///data/user/0/ai.antigem/files/home/ObitDesk/backend/supabase/migrations/003_orbitdesk_m5_meetings_rls.sql) — PostgreSQL RLS enforcing workspace authorization and `recording_enabled = false`, `transcription_enabled = false` at creation.
- [meeting-token/index.ts](file:///data/user/0/ai.antigem/files/home/ObitDesk/backend/supabase/functions/meeting-token/index.ts) — server-only LiveKit HS256 JWT token issuer (15-minute TTL). `LIVEKIT_API_KEY` and `LIVEKIT_API_SECRET` are **NEVER** embedded in the Android APK.

## 4. Known Limitations
- Live remote audio/video media transport requires provisioning a LiveKit SFU server (`LIVEKIT_WS_URL`, `LIVEKIT_API_KEY`, `LIVEKIT_API_SECRET`) and deploying `meeting-token` on Supabase. Until configured, OrbitDesk truthfully displays `SFU Local Signaling Only (LiveKit URL Not Configured)` while exercising full local room state, permissions, waiting room, lock, and host controls.
