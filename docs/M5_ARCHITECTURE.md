# OrbitDesk 1.0 — M5 System & Modular Architecture Proposal

- **Date:** 2026-12-28
- **Status:** Proposed (`M5.1` — awaiting user approval prior to M5.2 implementation)
- **Preserved Architecture:** Kotlin + Jetpack Compose + Material 3 + Rust (`UniFFI 0.28.3`) + Room/SQLite + Android Keystore AES-256-GCM + M4 Multi-Profile WebView Isolation (`GPL-3.0-or-later`; `sing-box` strictly deferred).

---

## 1. High-Level Connected Platform Architecture

```mermaid
flowchart TB
    subgraph UI["Jetpack Compose + Material 3 Crystal Glass UI (:app)"]
        DASH["Dashboard"]
        ACCS["AI Accounts & Providers"]
        COMP["AI Compare & Parallel Monitor"]
        COLLAB["Collaboration Workspaces & Chat"]
        MEET["Voice/Video Meetings & AI Assistant"]
        FILES["Secure Files & AI File Analysis"]
        SET["Settings / Privacy / Diagnostics"]
    end

    subgraph FEAT["Modular Kotlin Domain & Feature Layer"]
        REG[":feature:providers\nRegistry + 9 Adapters\n(Meta, Muse, OpenAI, Gemini,\nClaude, DeepSeek, Mistral, Qwen, Custom)"]
        EXEC[":feature:execution\nParallelAiExecutionEngine\nPer-Account Queues + SSE + File Analysis"]
        WSP[":feature:collaboration\nWorkspaces, RBAC, Channels,\nShared AI Sessions, Realtime Messaging"]
        MTG[":feature:meetings\nLiveKit SFU Engine, Consent Gate,\nSTT & AI Meeting Assistant"]
        FLS[":feature:files\nMIME/Size Validator, Signed URLs,\nResumable Upload, Local Extractors"]
    end

    subgraph CORE["Preserved M1-M4 Core & Platform Modules"]
        RUST[":core:rustbridge + rust/\norbit-execution (policy/backoff/diff)\norbit-vault-crypto + orbit-diagnostics"]
        DB[":core:database\nRoom v3 (SQLite, FK=ON,\nNon-Destructive MIGRATION_2_3)"]
        SEC[":core:security\nAndroid Keystore AES-256-GCM Vault\n+ Salted Argon2id PIN"]
        WV[":platform:webview\nM4 Verified MULTI_PROFILE\nIsolatedWebViewHost (Gate Passed)"]
    end

    subgraph EXT["External Services (User-Provisioned for Live Multi-User M5.4-M5.7)"]
        AIAPI["Official AI REST/SSE APIs\n(HTTPS, User Keystore Keys)"]
        SUPA["Supabase Backend\nAuth + Postgres RLS + Realtime\n+ Private Storage + Edge Functions"]
        LK["LiveKit SFU + STUN/TURN\n(Tokens Minted Server-Side ONLY)"]
    end

    UI --> FEAT
    REG --> SEC
    REG --> DB
    REG --> WV
    REG --> AIAPI
    EXEC --> REG
    EXEC --> RUST
    EXEC --> DB
    WSP --> DB
    WSP --> SUPA
    FLS --> DB
    FLS --> SUPA
    MTG --> LK
    MTG --> SUPA
    MTG --> EXEC
```

---

## 2. Clean Gradle & Rust Module Mapping

To map all 19 suggested M5 capabilities cleanly onto OrbitDesk's established multi-module layout (without slowing Gradle on ARM64/CI with 20+ tiny modules), we organize M5 into **5 cohesive Android library modules + 1 new Rust crate + 1 deployable backend directory**:

| New Module / Path | Prompt Capabilities Covered | Dependencies |
| :--- | :--- | :--- |
| `rust/crates/orbit-execution` *(exported via `orbit-uniffi`)* | Deterministic bounded concurrency scheduler policy, exponential backoff with jitter calculation, duplicate request idempotency hashing, multi-response agreement/disagreement diffing & secret redaction | `orbit-domain`, `orbit-diagnostics`, `rand`, `serde` |
| `android/feature/providers` | `provider-registry`, `provider-meta-ai`, `provider-muse-ai`, `provider-openai`, `provider-gemini`, `provider-claude`, `provider-deepseek`, `provider-mistral`, `provider-qwen`, `account-manager`, `credential-vault` bindings | `:core:common`, `:core:database`, `:core:security`, `:core:rustbridge`, `:platform:webview`, `okhttp`, `okhttp-sse`, `kotlinx-serialization` |
| `android/feature/execution` | `ai-execution-engine`, `response-comparison`, AI-powered file analysis workflow & local text extraction | `:feature:providers`, `:core:database`, `:core:rustbridge`, `:core:common` |
| `android/feature/collaboration` | `workspace-core`, `messaging-core`, `notification-engine`, `sync-engine`, `audit-log` (offline outbox + Supabase Realtime/Postgrest/Auth adapter) | `:core:database`, `:core:security`, `:core:rustbridge`, `:feature:execution`, `supabase-kt`, `work-runtime-ktx` |
| `android/feature/files` | `file-sharing` (MIME magic-byte validation, filename sanitization, private bucket signed-URL downloads, version history, expiring share links, WorkManager upload recovery) | `:core:database`, `:core:security`, `:feature:collaboration`, `supabase-kt`, `work-runtime-ktx` |
| `android/feature/meetings` | `meeting-core`, `webrtc-engine` (`livekit-android` SFU), `ai-meeting-assistant` (consent gate, Bangla/English STT, summarization, action/decision extraction) | `:core:database`, `:core:security`, `:feature:collaboration`, `:feature:execution`, `livekit-android`, `livekit-compose-components` |
| `backend/supabase/` | Deployable PostgreSQL schema migrations, strict **Row Level Security (RLS)** policies for every workspace/channel/message/file/meeting table, and TypeScript **Edge Functions** (`invite-accept`, `file-sign-url`, `meeting-token`) | Standard Supabase CLI project (zero `service_role` keys in Android APK) |

---

## 3. Key Architectural Decisions (Proposed ADRs)

### ADR-0003: Hybrid AI Execution Transport (Android OkHttp SSE + Rust Execution/Crypto Core)
- **Decision:** Use **OkHttp + `okhttp-sse`** in `:feature:providers` for official AI HTTPS/SSE transport on Android (automatically honoring Android's `network_security_config.xml`, system TLS trust store, cancellation, and coroutine `Flow` streaming), while placing **bounded concurrency policy, jittered backoff math, idempotency hashing, response agreement/disagreement analysis, vault AES-256-GCM crypto, and secret redaction** inside **Rust (`orbit-execution`, `orbit-vault-crypto`, `orbit-diagnostics`)** via UniFFI.
- **Why:** Avoids doubling ARM64 `.so` binary size with duplicate TLS/HTTP stacks in M5, guarantees immediate compatibility with Android's network security policy and local HTTPS test CAs, and defines a clean `AiHttpTransport` interface so M9 can plug in Rust per-account SOCKS5/HTTP proxy transport cleanly without changing any provider adapter.

### ADR-0004: Collaboration Backend — Supabase (Auth + PostgreSQL RLS + Realtime + Private Storage + Edge Functions)
- **Decision:** Select **Supabase** with official **`supabase-kt` (MIT)** client.
- **Why:**
  1. **True Server-Side Authorization:** PostgreSQL **Row Level Security (RLS)** enforces `Owner`/`Admin`/`Moderator`/`Member`/`Guest` and private-conversation isolation at the database engine level — hiding a UI button is NEVER treated as authorization.
  2. **Unified Real-Time + Private Storage:** Realtime WebSockets (Postgres Changes + Presence + Broadcast) + Private Storage buckets with short-lived signed URLs + Edge Functions avoid stitching together 4 separate backend services.
  3. **Client Safety:** Android APK receives ONLY `SUPABASE_URL` + `SUPABASE_ANON_KEY` (loaded from local config/runtime setup, never hardcoded secrets) and per-user JWTs stored in Android Keystore Vault. `SUPABASE_SERVICE_ROLE_KEY` lives exclusively inside server-side Edge Functions.
  4. **Offline-First Resilience:** Local Room `v3` mirrors workspace/channel/message/file caches and an idempotent `outbox` queue so offline writes sync conflict-safely on reconnect using server-authoritative timestamps and UUIDv7/client idempotency keys.

### ADR-0005: Voice & Video Meetings — LiveKit SFU (`livekit-android`, Apache-2.0)
- **Decision:** Select **LiveKit SFU** (`livekit-android` + `livekit-compose-components`, Apache-2.0, GPL-3.0 compatible) over P2P mesh WebRTC.
- **Why:**
  1. P2P full-mesh WebRTC degrades rapidly past 3–4 mobile participants (`N*(N-1)` upstream video encodes kill mobile battery & bandwidth).
  2. LiveKit SFU supports 1:1 AND group calls with **simulcast**, adaptive bitrate, DTLS-SRTP encryption, built-in STUN/TURN relay, automatic ICE reconnection, Android `AudioFocus`/Bluetooth routing, and official Jetpack Compose video renderers.
  3. **Zero Client Token Secrets:** Room join JWTs (encoding participant identity, room lock, waiting room, publish permissions, and host privileges) are minted exclusively by a server-side Supabase Edge Function (`meeting-token`) after verifying workspace membership and role.

### ADR-0006: AI Meeting Assistant Consent & Privacy Architecture
- **Decision:** Recording and transcription are strictly **OFF by default**. Starting transcription or AI processing requires an explicit multi-step consent state machine (`IDLE → CONSENT_REQUESTED → ACTIVE_RECORDING_VISIBLE → STOPPED`), broadcasts a mandatory visible indicator (`AI_PROCESSING_ACTIVE`) to ALL meeting participants over the LiveKit data channel + Supabase meeting event log, provides a one-tap stop button for any host/authorized user, and never transmits audio frames to any STT provider (OpenAI Whisper / Gemini Audio) unless `consentGranted == true`.

---

## 4. Database Evolution Strategy (`Room v2 → v3`, Non-Destructive)

Preserves all **14 existing M3/M4 tables** cleanly via explicit `MIGRATION_2_3` (`exportSchema = true`, `3.json`) while adding M5 columns and normalized entities:
- **Extend `accounts` (additive columns):** `description`, `color_hex`, `labels_csv`, `is_enabled`, `is_paused`, `is_preferred`, `priority`, `auth_expires_at_ms`, `credential_secret_id` (FK → `secret_metadata.id`, NEVER plaintext!), `custom_endpoint_url`, `last_error_code`, `quota_summary_json`.
- **Add M5 Local Entities (all with explicit FKs, indexes, and ownership scope):**
  - `ai_conversations`, `ai_messages` (scoped by `account_id` and optional `workspace_id`; private conversations strictly have `workspace_id = NULL`)
  - `ai_execution_runs`, `ai_execution_results` (extends/links with `tasks`/`task_targets` for bounded concurrency, retry count, queue position, latency, partial failure, and pinned/consolidated outputs)
  - `workspaces`, `workspace_members`, `channels`, `chat_messages` (with `idempotency_key`, `server_timestamp_ms`, `sync_state`, `reply_to_message_id`, `reactions_json`, `is_pinned`, `is_deleted`), `chat_attachments`
  - `meetings`, `meeting_participants`, `meeting_invitations`, `meeting_events`, `meeting_transcripts`, `meeting_summaries`
  - `shared_files`, `file_versions`, `file_permissions`
  - `notifications`
- **Zero Duplicate Sources of Truth:** Secrets stay ONLY in `OrbitSecretVault` (`secret_metadata` holds opaque references only). WebView profile mappings stay ONLY in `session_profiles`.

---

## 5. Responsive Navigation & Premium Crystal Glass UI Integration

Preserving Carbon Dark default + Creamy Blue Light + crystal glass tokens from M2:
- **Primary M5 Destinations (7):**
  1. `Dashboard` (`HOME`)
  2. `AI Accounts` (`ACCOUNTS` / `PROVIDERS` / `ADD_ACCOUNT` / `ACCOUNT_DETAIL`)
  3. `AI Compare` (`COMPARE` / `BROADCAST` / `WORKSPACE` / Execution Monitor / History)
  4. `Collaboration` (`COLLABORATION` / Workspaces / Members / Channels / DMs / Shared AI)
  5. `Meetings` (`MEETINGS` / Schedule / Lobby / Active Call / Chat / Summary)
  6. `Files` (`FILES` / Upload Manager / Preview / Share Permissions / Activity)
  7. `Settings` (`SETTINGS` + More Hub retaining `Notes`, `Prompts`, `Network`, `Privacy Vault`, `Backup`, `Diagnostics`)
- **Responsive Chrome:**
  - **Expanded / Tablet (`>= 600dp`):** Navigation Rail displaying all 7 primary destinations directly.
  - **Compact Phone (`< 600dp`):** Clean 5-item bottom bar (`Dashboard`, `AI`, `Collab`, `Meetings`, `More/Files`) with quick top-bar/hub pills so every destination is 1 tap away without cramped Material 3 labels.
- **Universal Screen States:** Every M5 screen implements deterministic `Loading`, `Empty`, `Error`, `Offline`, and `PermissionDenied` UI states.
