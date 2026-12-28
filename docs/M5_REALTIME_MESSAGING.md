# OrbitDesk 1.0 — M5.5 Real-Time Messaging Architecture

## 1. Backend Selection & Rationale
OrbitDesk uses **Supabase (Auth + PostgreSQL RLS + Realtime + Edge Functions)** as its optional cloud collaboration backend while keeping **Room (`v5`)** as the local-first source of truth:
- **Zero privileged keys in Android:** Only user-configured HTTPS project URL + publishable `anon` key + authenticated user JWT ever exist on device; `SUPABASE_SERVICE_ROLE_KEY` lives strictly inside server-side Deno Edge Functions (`backend/supabase/functions/`).
- **Honest unconfigured mode:** When no cloud project is provisioned, `UnconfiguredCollaborationBackendPort` reports `LOCAL_ONLY_BACKEND_NOT_CONFIGURED`, queues messages safely with unique `idempotency_key` values, and syncs cleanly via `flushOfflineOutbox()` once a backend is attached.

## 2. Implemented Messaging Features (`:feature:collaboration`)
- **Message types & scopes:** 1:1 Direct Messages (`direct`), Group Chats (`group`), Workspace Channels (`channel`), and Shared AI channels (`shared_ai`), all scoped strictly to a workspace with RBAC + PostgreSQL RLS.
- **Idempotency & Conflict-Safe Ordering:**
  - Stable message IDs (`m_<uuid>`), unique `idempotency_key` (`UNIQUE` index in Room & PostgreSQL), and server-authoritative `server_timestamp_ms` assigned on sync.
  - Duplicate retries with the same `idempotency_key` return the existing message without creating duplicate rows.
- **Cursor Pagination:** `CollaborationDao.findMessagesPage(channelId, beforeTimestampMs, limit)` + `CollaborationWorkspaceManager.loadMessagesPage(...)` return chronologically ordered pages without loading unbounded chat history.
- **Rich Interactions & Attachments:**
  - Reply threads (`reply_to_message_id`), emoji reactions, message editing (`is_edited`), soft-delete with content clearing (`[Message deleted]`), moderator+ pinning, full workspace message search.
  - Linked attachments (`chat_attachments` table with FK to `chat_messages` and optional FK to `shared_files`), supporting `image`, `document`, `voice` (with `duration_ms`), `video`, and `archive` metadata.
- **Privacy Controls:** `ReadReceiptPrivacySettings` disables read receipts by default (`sendReadReceipts = false`) and lets users independently toggle typing indicators and online presence.
- **Future E2EE Upgrade Path:** Messages carry stable IDs, `sync_state`, and normalized attachment metadata separated from message body so an MLS/Double-Ratchet ciphertext envelope can wrap `body_text` without breaking schema keys.

## 3. Verified Tests
- `CollaborationWorkspaceSecurityTest.offlineOutboxReconnectSyncAndCursorPaginationPreserveOrderingAndIdempotency`: verifies offline queueing, reconnect flush with server-authoritative timestamps, idempotency preservation, and chronological cursor pagination.
