# OrbitDesk 1.0 — M5.1 Repository Audit & Phased Implementation Plan

- **Date:** 2026-12-28
- **Phase:** `M5.1 — Repository Audit and Architecture Design` (Approval Gate — zero application code modified yet)
- **Project License:** `GPL-3.0-or-later` ([ADR-0002](adr/ADR-0002-license-gpl3-singbox-compliance.md))
- **Authoritative Version:** `1.0.0` (`versionCode=10000`, `UNIFFI_CONTRACT_VERSION=1`, `compileSdk=35`, `minSdk=24`)

---

## 1. M0–M4 Repository Compatibility Audit

### 1.1 Existing Modules & Verified Build Status
All M0–M4 foundations are intact, passing, and MUST be preserved without destructive rewrites:

| Layer / Module | Current Purpose | Verified Status (2026-12-28) |
| :--- | :--- | :--- |
| `rust/crates/orbit-domain` | Authoritative version, `UNIFFI_CONTRACT_VERSION=1`, `ProviderAvailability` enum, `OrbitError` | **2/2 tests PASS, 0 warnings** |
| `rust/crates/orbit-diagnostics` | Secret redaction (URL creds, headers, Bearer, `sk-*`/`AIza*`/`xai-*`/`pplx-*`, `?query`, `#fragment`, inline KV) | **4/4 tests PASS, 0 warnings** |
| `rust/crates/orbit-vault-crypto` | AES-256-GCM with AAD + salted Argon2id PIN + 5-strike exponential lockout | **4/4 tests PASS, 0 warnings** |
| `rust/crates/orbit-uniffi` | Panic-guarded UniFFI `0.28.3` FFI bridge compiled to `arm64-v8a` `liborbit_uniffi.so` (16KB page-aligned) | **6/6 tests PASS, 0 warnings** |
| `:core:common` | Shared `OrbitVersionMetadata` | **1/1 test PASS** |
| `:core:design` | Carbon Dark + Creamy Blue Light crystal glass tokens, 23 components, `OrbitAdaptiveScaffold`, `LocalReducedMotion` | **2/2 tests PASS** |
| `:core:database` | Room `v2` (`14` approved tables, `PRAGMA foreign_keys = ON`, exported schemas `1.json` & `2.json`, non-destructive `MIGRATION_1_2`) | **2/2 JVM contract tests PASS** |
| `:core:rustbridge` | `UniFfiRustBridgeClient` wrapping generated Kotlin UniFFI bindings | **2/2 tests PASS** |
| `:core:security` | `OrbitKeystoreCipher` (Android Keystore AES-256-GCM), `OrbitSecretVault` (encrypted vault files + Room `secret_metadata`), `OrbitPinLockManager` | **3/3 tests PASS** |
| `:platform:biometrics` | Class 3 Strong `BiometricPrompt` authenticator | **Compiled & wired in `MainActivity`** |
| `:platform:webview` | M4 Multi-Profile WebView Session Isolation (`WebSessionManager`, `IsolatedWebViewHost`, `WebProfileManager`, `WebSessionLifecycleReconciler`, `WebNavigationGuard`, `HardenedWebChromeClient`) | **16/16 JVM + 5/5 Physical Device HTTPS & Real Process-Death PASS; 0 Lint issues** |
| `:app` | 20 navigable screens (`OrbitNavHost`), `OrbitDeskApplication`, `MainActivity : FragmentActivity`, `allowBackup="false"`, `data_extraction_rules.xml`, `network_security_config.xml` | **3/3 tests PASS, signed ARM64 debug APK (`760b752c...`)** |
| `.github/workflows/ci.yml` | Reproducible Rust (`fmt`, `clippy -D warnings`, `test`) + Android ARM64 (`test`, `lint`, `assembleDebug`) | **Configured & compatible** |

### 1.2 M4 Session Isolation Release Gate Verification
- **M4 Status:** **`M4 SUCCESSFUL`** (`docs/M4_RELEASE_GATE.md`)
- **Independent Red-Team Re-Audit Verdict:** **`PASS WITH NON-BLOCKING FINDINGS`** (`docs/M4_REMEDIATION_TRACKER.md`)
- **Live Hardware Proof:** Verified on physical **Xiaomi `25053RT47C` (Android 17 / SDK 37, `arm64-v8a`, `com.google.android.webview 159.0.8154.107`)** across `MultiProfileWebViewInstrumentationTest` (`3/3`) and true 2-process `am force-stop` `RealProcessDeathIsolationTest` (`2/2`): zero cross-account leakage across Cookies, `HttpOnly`, `Secure; SameSite=Strict`, `localStorage`, `sessionStorage`, `IndexedDB`, `Cache Storage`, HTTP Cache, and Service Workers; latency `create=21ms`, `switch=46ms`, `load=5ms`, `PSS=98.2 MB`.
- **M5 Enforcement Rule:** Any web-session provider in M5 (`Meta AI` consumer web, `Muse` web) MUST route exclusively through `:platform:webview`'s `WebSessionManager` + `IsolatedWebViewHost` and MUST fail closed (`unsupported`) on devices where `WebSessionCapability.webSessionsAllowed == false`.

### 1.3 Existing Gaps & Unfinished Items Identified Before M5
1. **Preferences Storage (`DataStore`):** Currently `OrbitSettingsRepository` persists non-secret preferences (`darkTheme`, `reducedMotion`, `onboardingCompleted`) in Room `app_settings`. If M5 adds `androidx.datastore:datastore-preferences` (Apache-2.0) for lightweight UI/workspace preferences (e.g., default concurrency, read-receipt privacy toggles, preferred account ID), we MUST keep a single source of truth (never duplicating the same key in both Room and DataStore).
2. **Provider Architecture Today:** Currently only static UI seed entries (`OrbitSeedCatalogProviders` in `OrbitRoute.kt`) exist; `providers`, `accounts`, `tasks`, and `task_targets` Room tables exist in schema `v2` with DAOs (`ProviderDao`, `AccountDao`, `TaskDao`), ready to back real M5 repositories.
3. **Zero Cloud/Collaboration/WebRTC Infrastructure Provisioned Yet:** There is currently no Supabase project, no PostgreSQL/RLS schema deployed, no LiveKit SFU server, no TURN credentials, and no speech-to-text API credentials configured in this repo.
4. **Deferred Scope Preserved:** `sing-box` / full-device VPN remains strictly **DEFERRED** (do NOT introduce in M5).
5. **M4 Non-Blocking Item:** `database-debug-androidTest.apk` awaits HyperOS USB-install approval for live Room migration check (will be re-tested alongside Room `v2 → v3` migration tests).

---

## 2. External Accounts, API Keys, Infrastructure & License Requirements

### 2.1 License Compatibility Audit (Project License: `GPL-3.0-or-later`)
All proposed M5 dependencies are verified permissive and **one-way compatible with `GPL-3.0-or-later`**:

| Dependency / Platform | Purpose | License | GPL-3.0 Compatible? | Notes |
| :--- | :--- | :--- | :---: | :--- |
| `com.squareup.okhttp3:okhttp` + `okhttp-sse` | Official AI REST/SSE HTTP transport on Android (honors `network_security_config.xml` & Android CA store) | Apache-2.0 | **YES** | Mature, lightweight, deterministic cancellation & timeouts |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | Type-safe JSON parsing for provider APIs, SSE chunks, and collaboration payloads | Apache-2.0 | **YES** | Native Kotlin 2.1.0 compiler plugin |
| `androidx.datastore:datastore-preferences` | Non-secret reactive UI/concurrency/privacy preferences | Apache-2.0 | **YES** | Secrets NEVER stored in DataStore |
| `io.github.jan-tennert.supabase` (`supabase-kt`: `auth-kt`, `postgrest-kt`, `realtime-kt`, `storage-kt`, `functions-kt`) + Ktor Android engine | Collaboration Auth, PostgreSQL+RLS, Realtime messaging, Private Storage signed URLs, Edge Functions | MIT / Apache-2.0 | **YES** | Official Kotlin SDK; zero `service_role` keys in client |
| `io.livekit:livekit-android` + `livekit-android-compose-components` | WebRTC SFU voice/video meetings, simulcast, audio focus, screen sharing, Compose video renderers | Apache-2.0 | **YES** | Avoids unscalable P2P mesh; requires server-minted room tokens |
| `androidx.work:work-runtime-ktx` | Lifecycle-aware background sync/upload/task recovery | Apache-2.0 | **YES** | Resilient across app backgrounding & network reconnect |
| `com.tom-roush:pdfbox-android` (or Android native `PdfRenderer` + lightweight text extractor) | Local PDF text extraction for AI file analysis fallback on providers without native PDF upload | Apache-2.0 | **YES** | Keeps confidential files local until user confirms upload |

### 2.2 External Accounts, API Keys & Infrastructure Required from User

| Component | Required External Resource / Secret | Required For | Status |
| :--- | :--- | :--- | :--- |
| **Official AI Providers (M5.2–M5.3)** | User-owned API keys (entered at runtime into Android Keystore Vault — NEVER hardcoded in repo): OpenAI, Gemini, Anthropic, DeepSeek, Mistral, Qwen/DashScope, or OpenAI-compatible Llama/Muse partner | Live third-party AI calls (automated tests use local controlled mock HTTPS servers & synthetic accounts) | **User-supplied at runtime (NOT a build blocker)** |
| **Supabase Project (M5.4–M5.5)** | `SUPABASE_URL` + `SUPABASE_ANON_KEY` (client-safe) + deployed PostgreSQL RLS migrations & Edge Functions (`SUPABASE_SERVICE_ROLE_KEY` stays strictly server-side in Edge Functions) | Live multi-user workspaces, server-side RBAC/RLS verification, cross-device realtime messaging, private signed-URL file storage | **EXTERNAL BLOCKER for live multi-user E2E** *(Local Room + offline queue + SQL/RLS/Edge Function source code + contract tests can be built without it)* |
| **LiveKit SFU + STUN/TURN (M5.6)** | LiveKit Cloud or self-hosted `livekit-server` WSS URL + server-side `LIVEKIT_API_KEY` & `LIVEKIT_API_SECRET` (stored ONLY in Supabase Edge Function to mint short-lived room tokens) + TURN credentials | Live multi-party WebRTC voice/video audio/video streaming & group SFU tests | **EXTERNAL BLOCKER for live remote call E2E** *(WebRTC engine, signaling client, token-exchange contract, permissions, audio focus, meeting state machine & Compose UI can be built without it)* |
| **Speech-to-Text Provider (M5.7)** | User-owned OpenAI Audio (`whisper-1`/`gpt-4o-transcribe`) or Google Gemini Audio API key (stored in Keystore Vault; supports Bangla & English) | Live meeting transcription after explicit participant consent | **User-supplied at runtime (opt-in)** |

---

## 3. Identified Blockers & Honest Mitigation Strategy

1. **Blocker B1 — Unprovisioned Cloud Collaboration & WebRTC Infrastructure (Supabase + LiveKit):**
   - *Impact:* Live cross-device multi-user realtime sync, server-side PostgreSQL RLS execution, private cloud bucket uploads, and live multi-party SFU media rooms cannot pass live integration tests until a Supabase project and LiveKit server/Cloud instance are provisioned.
   - *Mitigation:* Build M5 in strict, independently verifiable phases:
     - **M5.2 & M5.3** have **ZERO cloud blockers** and deliver a 100% production-functional Multi-Provider Registry, Multi-Account Engine, Keystore Vault credential isolation, Meta AI & Muse AI honest modules, Bounded Parallel Execution Engine, Streaming Comparison UI, and Local AI File Analysis.
     - **M5.4 – M5.7** ship with complete, production-ready client architectures, Room `v3` local-first offline queues, deployable Supabase PostgreSQL + RLS SQL migrations & Edge Functions (`backend/supabase/`), LiveKit SFU client integration, and strict fail-closed `BACKEND_NOT_CONFIGURED` UX states (never faking a live server connection or client-only RBAC!). The moment the user supplies Supabase + LiveKit project endpoints, live multi-user & SFU integration tests can execute immediately.
2. **Blocker B2 — Meta AI Consumer Chat & Muse AI Official API Reality:**
   - *Impact:* Neither `meta.ai` consumer web chat nor `muse.ai` (video hosting platform) offers an official general-purpose LLM chat developer API, and Meta retired `api.llama.com`.
   - *Mitigation:* Documented transparently in `docs/M5_PROVIDER_COMPATIBILITY.md`. Both modules provide truthful capability states (`web_session_supported` via M4-verified `IsolatedWebViewHost` OR user-configured `official_api_only` OpenAI-compatible partner endpoint) with zero scraping, zero cookie extraction, and zero fabricated endpoints.
3. **Blocker B3 — Android 15/17 Background Media & Foreground Service Permissions (M5.6):**
   - *Impact:* Active voice/video calls and screen sharing on Android 14+ require explicit `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `RECORD_AUDIO`, and `CAMERA` runtime permissions + `MediaProjection` user consent.
   - *Mitigation:* Dedicated foreground meeting service with persistent call notification, audio-only fallback when camera is denied, and zero silent media capture.

---

## 4. Phase-by-Phase M5 Implementation Plan (`M5.1` → `M5.8`)

| Phase | Scope & Deliverables | Modules Touched / Added | Verification Gate |
| :---: | :--- | :--- | :--- |
| **M5.1** *(Current)* | Repository audit, M4 gate audit, Meta AI / Muse AI / Official API verification, backend & WebRTC architecture, blocker & dependency plan | `docs/M5_IMPLEMENTATION_PLAN.md`, `docs/M5_PROVIDER_COMPATIBILITY.md`, `docs/M5_ARCHITECTURE.md` | **User approval before coding M5.2** |
| **M5.2** | **Provider Registry & Multi-Account Engine:** Unified `AiProviderAdapter` interface, capability matrix, 9 provider modules (OpenAI, Gemini, Claude, DeepSeek, Mistral, Qwen, Meta AI, Muse AI, Custom OpenAI-Compatible), unlimited multi-account Room `v3` (`MIGRATION_2_3`), Keystore-backed `AccountCredentialStore`, full 11-state account lifecycle, Provider Directory / Add Account / Account List / Account Detail / Health / Settings UI | `:feature:providers`, `:core:database` (v2→v3), `:core:security`, `:app`, `docs/M5_MULTI_ACCOUNT_ENGINE.md`, `docs/M5_DATABASE_SCHEMA.md` | Unit + Room migration + mocked HTTPS adapter + UI state tests; zero plaintext secrets |
| **M5.3** | **Parallel Multi-Account Execution Engine & AI File Analysis:** Rust execution policy (bounded concurrency, per-provider limits, exponential backoff + jitter, agreement/disagreement comparison helper) + Kotlin `ParallelAiExecutionEngine` (per-account queues, SSE streaming, cancellation, timeouts, idempotency, partial failure isolation), Multi-Account Composer, Execution Monitor, Side-by-Side Comparison & Consolidated Answer UI, explicit-consent AI File Analysis (local PDF/TXT/CSV extraction + capability check) | `rust/crates/orbit-execution`, `:feature:execution`, `:app`, `docs/M5_AI_EXECUTION_ENGINE.md` | Concurrent dispatch, rate-limit, partial failure, cancellation, process-restart recovery & streaming comparison tests |
| **M5.4** | **AI Collaboration Workspace:** Workspaces (Personal/Team/Project/Private/Shared AI), RBAC (`Owner`, `Admin`, `Moderator`, `Member`, `Guest`), invitations, channels, shared AI conversations with explicit permission scopes, Room offline cache + deployable Supabase PostgreSQL RLS migrations & Edge Functions (`backend/supabase/`) | `:feature:collaboration`, `backend/supabase/`, `:core:database`, `:app`, `docs/M5_COLLABORATION_ARCHITECTURE.md` | Role-enforcement unit/SQL-policy tests, private-vs-shared isolation tests, UI loading/empty/error/offline/denied states |
| **M5.5** | **Real-Time Messaging & Secure File Sharing:** 1:1/group/channel messaging (threads, reactions, edits, search, presence, typing, privacy-controlled read receipts, offline outbox queue, idempotent sync via `supabase-kt`), private file vault sharing (MIME magic-byte + size + filename validation, short-lived signed URLs, versioning, expiring links, upload resume via WorkManager, audit logs) | `:feature:messaging`, `:feature:files`, `backend/supabase/`, `:app`, `docs/M5_REALTIME_MESSAGING.md`, `docs/M5_FILE_SHARING_SECURITY.md` | Offline queue/reconnection, MIME spoofing rejection, unauthorized download denial, expired link rejection tests |
| **M5.6** | **Voice & Video Meeting System (LiveKit SFU WebRTC):** `livekit-android` SFU integration, server-minted room token client, foreground meeting service, audio focus, camera/mic/screen-share controls, waiting room, meeting lock, host controls, participant grid + floating self-view + network quality indicator + meeting chat | `:feature:meetings`, `backend/supabase/functions/meeting-token/`, `:app`, `docs/M5_WEBRTC_MEETING_ARCHITECTURE.md` | Meeting lifecycle, permission denial (camera/mic), reconnect, audio-only, host lock/removal tests |
| **M5.7** | **Optional AI Meeting Assistant:** Explicit opt-in consent workflow (recording OFF by default, visible live indicator, instant kill switch), Bangla/English STT adapter (Whisper/Gemini Audio), agenda/summary/action-item/decision extraction, searchable meeting notes & export | `:feature:meetings` (assistant subpackage), `:app`, `docs/M5_AI_MEETING_PRIVACY.md` | Consent-gating tests (zero audio sent without consent), Bangla/English transcript pipeline & retention deletion tests |
| **M5.8** | **Security Red-Team Review, QA, Device Verification & Release Gate:** Independent security audit across M5, permission/isolation/performance/device tests, GitHub Actions CI verification, final docs | `docs/M5_SECURITY_REVIEW.md`, `docs/M5_TEST_PLAN.md`, `docs/M5_TEST_RESULTS.md`, `docs/M5_RELEASE_GATE.md` | Full Rust + JVM + Lint + physical device instrumentation + CI green |

---

## 5. Questions Requiring User Confirmation Before Starting M5.2

1. **Approve the M5 Architecture & Phased Plan (`M5.1 → M5.8`)?** Specifically:
   - OkHttp/SSE + Rust execution-policy/crypto hybrid for M5.2–M5.3.
   - Supabase (`supabase-kt`, MIT) + PostgreSQL RLS + Edge Functions for M5.4–M5.5.
   - LiveKit (`livekit-android`, Apache-2.0) SFU for M5.6–M5.7.
2. **Cloud Infrastructure Timing (M5.4–M5.7):** Do you already have (or plan to provision) a **Supabase** project and **LiveKit** Cloud/self-hosted server for M5.4–M5.7, or should we proceed immediately with **M5.2 + M5.3** first (zero external blockers) and ship M5.4–M5.7 with full offline-first + deployable Supabase/LiveKit backend artifacts ready for your project keys?
3. **Navigation Structure:** Should we adopt the 7 M5 destinations (`Dashboard`, `AI Accounts`, `AI Compare`, `Collaboration`, `Meetings`, `Files`, `Settings`) using an adaptive responsive layout (5 core bottom bar tabs on compact phones + secondary hub/rail for all 7 on tablets/expanded widths so labels never overcrowd mobile screens), while preserving existing M2–M4 screens (`Notes`, `Prompts`, `Network`, `Privacy Vault`, `Diagnostics`, `Backup`)?
