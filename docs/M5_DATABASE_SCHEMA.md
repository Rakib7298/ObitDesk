# OrbitDesk 1.0 — M5 Database Schema Evolution

- **Current Schema Version:** `v6` (`exportSchema = true`, exported JSONs: `1.json` through `6.json`)
- **Total Approved Tables:** `30` (14 base M1–M4 + 6 M5.4 Collaboration + 4 M5.5 Files + 6 M5.6/M5.7 Meetings)
- **Migration Policy:** Forward-only, strictly non-destructive (`MIGRATION_1_2` → `MIGRATION_5_6`). `PRAGMA foreign_keys = ON` enforced on every open. Zero raw secret/token columns anywhere in Room.

## Summary of Non-Destructive M5 Migrations
- **`MIGRATION_2_3` (M5.2):** Adds 12 non-secret account metadata columns to `accounts` (including opaque `credential_secret_id` referencing Android Keystore `OrbitSecretVault`).
- **`MIGRATION_3_4` (M5.4):** Adds `workspaces`, `workspace_members`, `workspace_invitations` (SHA-256 digest only), `channels`, `chat_messages` (unique `idempotency_key`), `shared_ai_conversations` (strict private isolation).
- **`MIGRATION_4_5` (M5.5):** Adds `shared_files`, `file_versions`, `file_permissions` (SHA-256 share link digest only), `chat_attachments`.
- **`MIGRATION_5_6` (M5.6 / M5.7):** Adds `meetings` (`recording_enabled`/`transcription_enabled` default `0`), `meeting_participants`, `meeting_invitations` (SHA-256 digest only), `meeting_events`, `meeting_transcripts` (`consent_verified`), and `meeting_summaries`.
