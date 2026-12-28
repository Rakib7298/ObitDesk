# OrbitDesk 1.0 — M5.7 Optional AI Meeting Assistant & Privacy Architecture

## 1. Non-Negotiable Privacy & Consent Principles
1. **Disabled by Default:** Both `recording_enabled` and `transcription_enabled` initialize to `false` on every instant or scheduled meeting (enforced in Room `MeetingEntity`, `MeetingManager`, and Supabase PostgreSQL RLS `003_orbitdesk_m5_meetings_rls.sql`).
2. **Unanimous Explicit Participant Consent:** `AiMeetingAssistantEngine.enableAiProcessing(...)` verifies that **every active participant** has explicitly granted `recording_consent_granted = true`. If even one active participant has not consented, activation fails closed with `ERR_PARTICIPANT_CONSENT_REQUIRED`.
3. **Zero Silent Audio Transmission:** `ingestAudioSegmentForTranscription(...)` re-validates both `meeting.transcriptionEnabled` and unanimous active participant consent **before** invoking `MeetingTranscriptionPort`. Audio is never sent to an external STT provider without active verified consent (`ERR_CONSENT_REQUIRED_BEFORE_TRANSMISSION`).
4. **Visible Indicator & Universal Instant Stop:** `MeetingsHubScreen` renders permanent `Recording OFF / REC ON` and `AI STT OFF / AI STT Active` pills. **Any** active participant can immediately halt AI processing (`stopAiProcessingImmediately`) or withdraw consent (`setParticipantConsent(..., granted = false)`), which instantly disables recording and transcription **without disrupting the underlying WebRTC meeting call**.
5. **Retention & Deletion Controls:** Hosts can purge all `meeting_transcripts` and `meeting_summaries` for a meeting (`purgeMeetingAiData`), writing only a redacted audit log entry (never logging audio or private transcript text).

## 2. Supported STT Providers & Languages
- **OpenAI Whisper (`openai_whisper`):** Explicitly selectable official STT adapter supporting English (`en-US`) and Bangla (`bn-BD`).
- **Google Gemini Audio (`gemini_audio`):** Explicitly selectable official multimodal audio adapter supporting English (`en-US`) and Bangla (`bn-BD`).
- **Local Manual Notes (`local_manual`):** Zero external audio transmission; supports offline notes, agenda creation, extractive summaries, action items, and decisions.

## 3. Supported Assistant Modes
- `Meeting Notes`, `Live Transcription`, `Action Tracker`, `Meeting Summary`, `Decision Assistant`, and `Follow-up Generator`, plus pre-meeting agenda generation, searchable transcript history, and Markdown export.

## 4. Verification
- Covered by [AiMeetingAssistantPrivacyTest.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/meetings/src/test/java/com/orbitdesk/feature/meetings/AiMeetingAssistantPrivacyTest.kt) asserting `0` external STT calls without unanimous consent, Bangla (`bn-BD`) + English (`en-US`) consent-verified transcription, immediate halt on consent withdrawal with call continuity, and full retention purge.
