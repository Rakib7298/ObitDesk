# OrbitDesk 1.0 — Cloud Backend Provisioning Guide (Supabase + LiveKit SFU)

OrbitDesk runs **local-first** by default (`LOCAL_ONLY_BACKEND_NOT_CONFIGURED` / `LOCAL_PRIVATE_ONLY` / `SFU_NOT_CONFIGURED`) until you provision your own Supabase project and LiveKit SFU instance.

> **Security Rule:** Never embed `SUPABASE_SERVICE_ROLE_KEY`, `LIVEKIT_API_KEY`, or `LIVEKIT_API_SECRET` in the Android application. They belong **exclusively** in Supabase Edge Function secrets.

## 1. Deploy PostgreSQL Schema & Row Level Security (RLS)
Run the three migrations in order against your Supabase project (via Supabase SQL Editor or `supabase db push`):

1. `migrations/001_orbitdesk_m5_collaboration_rls.sql` — Workspaces, 5-role RBAC (`orbit_has_workspace_role`), hashed invitations, channels, idempotent messages, strict private vs. shared AI isolation.
2. `migrations/002_orbitdesk_m5_files_and_storage_rls.sql` — Private `orbitdesk-private-files` bucket (`public = false`), version history, hashed expiring share permissions, chat attachments, storage RLS.
3. `migrations/003_orbitdesk_m5_meetings_rls.sql` — Meetings (`recording_enabled = false`, `transcription_enabled = false` by default), participants, hashed external invite links, events, consent-verified transcripts & summaries.

## 2. Configure Server-Only Edge Function Secrets
```bash
supabase secrets set \
  LIVEKIT_WS_URL="wss://<your-livekit-host>" \
  LIVEKIT_API_KEY="<your-livekit-api-key>" \
  LIVEKIT_API_SECRET="<your-livekit-api-secret>"
```
(`SUPABASE_URL` and `SUPABASE_SERVICE_ROLE_KEY` are injected automatically by Supabase Edge Functions runtime.)

## 3. Deploy Edge Functions
```bash
supabase functions deploy invite-accept
supabase functions deploy file-sign-url
supabase functions deploy meeting-token
```

## 4. Client Configuration
Only supply the public HTTPS `SUPABASE_URL`, publishable `anon` key, and authenticated user JWT to the Android client at runtime.
