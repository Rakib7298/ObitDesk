# OrbitDesk 1.0 — M5.4 AI Collaboration Workspace Architecture

## 1. Overview
Milestone **M5.4** delivers OrbitDesk's local-first, role-authorized **AI Collaboration Workspace** (`:feature:collaboration`), backed by Room schema `v4` (`MIGRATION_3_4`) on Android and paired with deployable server-side PostgreSQL **Row Level Security (RLS)** migrations and a Deno Edge Function under `backend/supabase/`.

## 2. Implemented Architecture & Module Boundaries
- **Database (`:core:database`, `v4`):**
  - [CollaborationEntities.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/core/database/src/main/java/com/orbitdesk/core/database/entity/CollaborationEntities.kt)
  - [CollaborationDao.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/core/database/src/main/java/com/orbitdesk/core/database/dao/CollaborationDao.kt)
  - [OrbitDatabase.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/core/database/src/main/java/com/orbitdesk/core/database/OrbitDatabase.kt) (`MIGRATION_3_4`, 20 approved tables, `PRAGMA foreign_keys = ON`)
- **Domain & Engine (`:feature:collaboration`):**
  - [CollaborationModels.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/collaboration/src/main/java/com/orbitdesk/feature/collaboration/model/CollaborationModels.kt) — 5 workspace types (`personal`, `team`, `project`, `private`, `shared_ai`), 5 RBAC roles (`owner`, `admin`, `moderator`, `member`, `guest`), `WorkspaceRbacPolicy`, `CollaborationBackendPort`, `ReadReceiptPrivacySettings`.
  - [CollaborationWorkspaceManager.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/feature/collaboration/src/main/java/com/orbitdesk/feature/collaboration/engine/CollaborationWorkspaceManager.kt) — serialized (`Mutex`) workspace lifecycle, RBAC checks on every mutation, SHA-256 expiring invitations, channels/DMs/groups, idempotent offline-queued chat messages (edit/delete/pin/react/search), and strictly scoped private vs. shared AI conversations with follow-up tasks.
- **UI Integration (`:app`):**
  - [CollaborationScreens.kt](file:///data/user/0/ai.antigem/files/home/ObitDesk/android/app/src/main/java/com/orbitdesk/app/ui/screens/CollaborationScreens.kt) wired live via `OrbitDeskApplication` → `MainActivity` → `OrbitSecurityRuntime` → `OrbitNavHost` (`OrbitRoute.COLLABORATION`), reachable from both `HomeScreen` and `MoreHubScreen`.
  - Explicitly renders Loading, Empty, Error, Offline/Local-Only, and Permission-Denied states.
- **Deployable Cloud Backend (`backend/supabase/`):**
  - [001_orbitdesk_m5_collaboration_rls.sql](file:///data/user/0/ai.antigem/files/home/ObitDesk/backend/supabase/migrations/001_orbitdesk_m5_collaboration_rls.sql) — PostgreSQL schema with `orbit_has_workspace_role()`, strict RLS policies across all 6 tables, and DB `CHECK` constraint enforcing `private_owner_only` ⇒ `workspace_id IS NULL`.
  - [invite-accept/index.ts](file:///data/user/0/ai.antigem/files/home/ObitDesk/backend/supabase/functions/invite-accept/index.ts) — server-side SHA-256 invitation redemption; `SUPABASE_SERVICE_ROLE_KEY` lives **exclusively** on the server and is never shipped in the Android APK.

## 3. Role-Based Access Control (RBAC) Matrix
Enforced identically in `WorkspaceRbacPolicy` (local engine) and PostgreSQL RLS (cloud backend). UI visibility is never treated as authorization.

| Action | Owner (5) | Admin (4) | Moderator (3) | Member (2) | Guest (1) |
| :--- | :---: | :---: | :---: | :---: | :---: |
| View workspace / search messages | Yes | Yes | Yes | Yes | Yes |
| Create channels / send messages / react | Yes | Yes | Yes | Yes | **Denied** |
| Create & contribute to Shared AI sessions | Yes | Yes | Yes | Yes | **Denied** |
| Pin or moderate / delete others' messages | Yes | Yes | Yes | **Denied** | **Denied** |
| Invite members / assign lower roles / remove lower members | Yes | Yes | **Denied** | **Denied** | **Denied** |
| Delete workspace | Yes | **Denied** | **Denied** | **Denied** | **Denied** |

Additional invariants:
- Invitations cannot assign `OWNER`, and normal role changes cannot elevate to or demote an `OWNER`.
- Only the **SHA-256 hex digest** of the one-time invite token is persisted in `workspace_invitations.invite_digest_sha256`; raw invite tokens are never stored in Room or PostgreSQL.

## 4. Private vs. Shared AI Conversation Isolation
- Private AI conversations are created exclusively via `createPrivateAiConversation(...)`, which forces `workspaceId = null` and `permissionScope = PRIVATE_OWNER_ONLY`.
- Workspace queries (`observeWorkspaceSharedAiConversations(workspaceId)`) strictly exclude `PRIVATE_OWNER_ONLY` rows (`WHERE workspace_id = :workspaceId AND permission_scope != 'private_owner_only'`).
- Calling `getAiConversationAuthorized(...)` or `appendSharedAiEntry(...)` as any other workspace member — even an `OWNER` of another workspace — fails closed with `SecurityException("ERR_PERMISSION_DENIED")`.
- Shared AI sessions additionally restrict appended AI responses to the session's `allowedProviderKeys`.

## 5. Honest Backend Status & Known Limitations
- Because no live Supabase project URL or anonymous key has been provisioned yet, `OrbitDeskApplication` binds `UnconfiguredCollaborationBackendPort`, reporting `LOCAL_ONLY_BACKEND_NOT_CONFIGURED` transparently in the UI.
- All messages are assigned stable IDs and unique `idempotencyKey` values and stored as `QUEUED_OFFLINE` until a real Supabase backend is configured in M5.5 (`flushOfflineOutbox()`).
