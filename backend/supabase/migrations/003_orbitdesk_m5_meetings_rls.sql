-- OrbitDesk 1.0 — M5.6/M5.7 Voice & Video Meetings + Consent-Gated AI Assistant RLS
-- Target: Supabase PostgreSQL 15+

-- `workspace_id` matches `public.workspaces(id)` UUID
create table if not exists public.meetings (
    id text primary key,
    workspace_id uuid not null references public.workspaces(id) on delete cascade,
    title text not null,
    host_user_id uuid not null,
    room_name text not null unique,
    mode text not null check (mode in ('audio_only','video')),
    state text not null default 'scheduled' check (state in ('scheduled','lobby','active','reconnecting','ended')),
    scheduled_start_at timestamptz,
    started_at timestamptz,
    ended_at timestamptz,
    is_locked boolean not null default false,
    waiting_room_enabled boolean not null default false,
    recording_enabled boolean not null default false,
    transcription_enabled boolean not null default false,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create table if not exists public.meeting_participants (
    id text primary key,
    meeting_id text not null references public.meetings(id) on delete cascade,
    user_id text not null,
    display_name text not null,
    role text not null check (role in ('host','co_host','participant','waiting','removed')),
    is_muted boolean not null default true,
    is_camera_on boolean not null default false,
    is_screen_sharing boolean not null default false,
    hand_raised boolean not null default false,
    network_quality text not null default 'good',
    recording_consent_granted boolean not null default false,
    joined_at timestamptz not null default now(),
    left_at timestamptz,
    unique (meeting_id, user_id)
);

create table if not exists public.meeting_invitations (
    id text primary key,
    meeting_id text not null references public.meetings(id) on delete cascade,
    invitee_label text not null,
    invite_digest_sha256 text not null unique,
    allow_external_guest boolean not null default true,
    status text not null default 'active' check (status in ('active','revoked','expired')),
    expires_at timestamptz not null,
    created_at timestamptz not null default now()
);

create table if not exists public.meeting_events (
    id text primary key,
    meeting_id text not null references public.meetings(id) on delete cascade,
    event_type text not null,
    actor_user_id text not null,
    summary text not null,
    created_at timestamptz not null default now()
);

create table if not exists public.meeting_transcripts (
    id text primary key,
    meeting_id text not null references public.meetings(id) on delete cascade,
    speaker_name text not null,
    language_code text not null,
    text_segment text not null,
    stt_provider_key text not null,
    consent_verified boolean not null check (consent_verified = true),
    created_at timestamptz not null default now()
);

create table if not exists public.meeting_summaries (
    id text primary key,
    meeting_id text not null references public.meetings(id) on delete cascade,
    assistant_mode text not null,
    summary_markdown text not null,
    action_items_json jsonb not null default '[]'::jsonb,
    decisions_json jsonb not null default '[]'::jsonb,
    provider_key text not null,
    created_at timestamptz not null default now()
);

alter table public.meetings enable row level security;
alter table public.meeting_participants enable row level security;
alter table public.meeting_invitations enable row level security;
alter table public.meeting_events enable row level security;
alter table public.meeting_transcripts enable row level security;
alter table public.meeting_summaries enable row level security;

drop policy if exists "meetings_select_workspace_member" on public.meetings;
create policy "meetings_select_workspace_member"
on public.meetings for select
using (public.orbit_has_workspace_role(workspace_id, 'guest'));

drop policy if exists "meetings_insert_member_plus" on public.meetings;
create policy "meetings_insert_member_plus"
on public.meetings for insert
with check (
    host_user_id = auth.uid()
    and recording_enabled = false
    and transcription_enabled = false
    and public.orbit_has_workspace_role(workspace_id, 'member')
);

drop policy if exists "meetings_update_host_or_admin" on public.meetings;
create policy "meetings_update_host_or_admin"
on public.meetings for update
using (
    host_user_id = auth.uid()
    or public.orbit_has_workspace_role(workspace_id, 'admin')
);

drop policy if exists "meeting_participants_select_workspace_member" on public.meeting_participants;
create policy "meeting_participants_select_workspace_member"
on public.meeting_participants for select
using (
    exists (
        select 1 from public.meetings m
        where m.id = meeting_id and public.orbit_has_workspace_role(m.workspace_id, 'guest')
    )
);

drop policy if exists "meeting_transcripts_select_workspace_member" on public.meeting_transcripts;
create policy "meeting_transcripts_select_workspace_member"
on public.meeting_transcripts for select
using (
    exists (
        select 1 from public.meetings m
        where m.id = meeting_id and public.orbit_has_workspace_role(m.workspace_id, 'member')
    )
);

drop policy if exists "meeting_summaries_select_workspace_member" on public.meeting_summaries;
create policy "meeting_summaries_select_workspace_member"
on public.meeting_summaries for select
using (
    exists (
        select 1 from public.meetings m
        where m.id = meeting_id and public.orbit_has_workspace_role(m.workspace_id, 'member')
    )
);
