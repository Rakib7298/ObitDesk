-- OrbitDesk 1.0 — M5.5 Secure File Sharing & Private Storage RLS Migration
-- Target: Supabase PostgreSQL 15+ & Supabase Storage
-- Security Invariants:
--   1. Private bucket ONLY (`public = false`) — permanent public URLs are strictly prohibited.
--   2. Every table enforces PostgreSQL Row Level Security via `orbit_has_workspace_role(uuid, text)`.
--   3. Expiring share links store ONLY SHA-256 digests (`share_link_digest_sha256`), never raw tokens.

-- 1. Ensure private storage bucket exists (public = false!)
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
    'orbitdesk-private-files',
    'orbitdesk-private-files',
    false,
    26214400, -- 25 MiB
    array[
        'image/png',
        'image/jpeg',
        'image/webp',
        'application/pdf',
        'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
        'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
        'application/vnd.openxmlformats-officedocument.presentationml.presentation',
        'application/zip',
        'text/plain',
        'text/csv',
        'audio/ogg',
        'audio/mpeg',
        'audio/wav',
        'audio/mp4',
        'video/mp4',
        'video/webm'
    ]
)
on conflict (id) do update
set public = false,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

-- 2. Shared files metadata (`workspace_id` matches `public.workspaces(id)` UUID)
create table if not exists public.shared_files (
    id text primary key,
    workspace_id uuid not null references public.workspaces(id) on delete cascade,
    folder_path text not null default '/',
    sanitized_name text not null,
    file_category text not null,
    mime_type text not null,
    byte_size bigint not null check (byte_size > 0 and byte_size <= 26214400),
    sha256_hex text not null,
    storage_path text not null unique,
    upload_state text not null default 'uploaded' check (upload_state in ('pending','uploading','interrupted','uploaded','failed')),
    uploaded_bytes bigint not null default 0,
    owner_user_id uuid not null,
    is_private boolean not null default true check (is_private = true),
    malware_scan_status text not null default 'not_scanned' check (malware_scan_status in ('not_scanned','clean','quarantined')),
    retention_expires_at timestamptz,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create table if not exists public.file_versions (
    id text primary key,
    file_id text not null references public.shared_files(id) on delete cascade,
    version_number int not null check (version_number >= 1),
    byte_size bigint not null check (byte_size > 0),
    sha256_hex text not null,
    storage_path text not null,
    uploaded_by_user_id uuid not null,
    created_at timestamptz not null default now(),
    unique (file_id, version_number)
);

create table if not exists public.file_permissions (
    id text primary key,
    file_id text not null references public.shared_files(id) on delete cascade,
    grantee_user_id uuid,
    grantee_role text check (grantee_role is null or grantee_role in ('owner','admin','moderator','member','guest')),
    can_view boolean not null default true,
    can_download boolean not null default false,
    can_share boolean not null default false,
    can_delete boolean not null default false,
    share_link_digest_sha256 text unique,
    share_link_expires_at timestamptz,
    created_at timestamptz not null default now()
);

-- `message_id` matches `public.chat_messages(id)` UUID
create table if not exists public.chat_attachments (
    id text primary key,
    message_id uuid not null references public.chat_messages(id) on delete cascade,
    file_id text references public.shared_files(id) on delete set null,
    attachment_kind text not null check (attachment_kind in ('image','document','voice','video','archive')),
    display_name text not null,
    mime_type text not null,
    byte_size bigint not null check (byte_size >= 0),
    duration_ms bigint,
    created_at timestamptz not null default now()
);

create table if not exists public.file_access_audit (
    id uuid primary key default gen_random_uuid(),
    file_id text references public.shared_files(id) on delete set null,
    workspace_id uuid not null,
    actor_user_id uuid,
    action text not null,
    outcome text not null check (outcome in ('allowed','denied')),
    created_at timestamptz not null default now()
);

-- Safe UUID-parsing helper for storage object path prefixes (`<workspace_uuid>/<file_id>/...`)
create or replace function public.orbit_storage_path_has_role(p_object_name text, p_min_role text)
returns boolean
language plpgsql
stable
security definer
set search_path = public
as $$
declare
    v_prefix text;
    v_ws_id uuid;
begin
    v_prefix := split_part(p_object_name, '/', 1);
    if v_prefix !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' then
        return false;
    end if;
    v_ws_id := v_prefix::uuid;
    return public.orbit_has_workspace_role(v_ws_id, p_min_role);
end;
$$;

-- Enable RLS
alter table public.shared_files enable row level security;
alter table public.file_versions enable row level security;
alter table public.file_permissions enable row level security;
alter table public.chat_attachments enable row level security;
alter table public.file_access_audit enable row level security;

-- Shared files RLS
drop policy if exists "shared_files_select_workspace_member" on public.shared_files;
create policy "shared_files_select_workspace_member"
on public.shared_files for select
using (public.orbit_has_workspace_role(workspace_id, 'guest'));

drop policy if exists "shared_files_insert_member_plus" on public.shared_files;
create policy "shared_files_insert_member_plus"
on public.shared_files for insert
with check (
    owner_user_id = auth.uid()
    and public.orbit_has_workspace_role(workspace_id, 'member')
);

drop policy if exists "shared_files_delete_owner_or_moderator" on public.shared_files;
create policy "shared_files_delete_owner_or_moderator"
on public.shared_files for delete
using (
    owner_user_id = auth.uid()
    or public.orbit_has_workspace_role(workspace_id, 'moderator')
);

-- File versions RLS
drop policy if exists "file_versions_select_workspace_member" on public.file_versions;
create policy "file_versions_select_workspace_member"
on public.file_versions for select
using (
    exists (
        select 1 from public.shared_files f
        where f.id = file_id and public.orbit_has_workspace_role(f.workspace_id, 'guest')
    )
);

-- File permissions RLS
drop policy if exists "file_permissions_select_member" on public.file_permissions;
create policy "file_permissions_select_member"
on public.file_permissions for select
using (
    exists (
        select 1 from public.shared_files f
        where f.id = file_id and public.orbit_has_workspace_role(f.workspace_id, 'member')
    )
);

drop policy if exists "file_permissions_insert_member" on public.file_permissions;
create policy "file_permissions_insert_member"
on public.file_permissions for insert
with check (
    exists (
        select 1 from public.shared_files f
        where f.id = file_id and public.orbit_has_workspace_role(f.workspace_id, 'member')
    )
);

-- Chat attachments RLS
drop policy if exists "chat_attachments_select_workspace_member" on public.chat_attachments;
create policy "chat_attachments_select_workspace_member"
on public.chat_attachments for select
using (
    exists (
        select 1 from public.chat_messages m
        where m.id = message_id and public.orbit_has_workspace_role(m.workspace_id, 'guest')
    )
);

-- Storage bucket object RLS: storage path prefix is `<workspace_uuid>/<file_id>/...`
drop policy if exists "storage_private_files_select_member" on storage.objects;
create policy "storage_private_files_select_member"
on storage.objects for select
using (
    bucket_id = 'orbitdesk-private-files'
    and public.orbit_storage_path_has_role(name, 'guest')
);

drop policy if exists "storage_private_files_insert_member" on storage.objects;
create policy "storage_private_files_insert_member"
on storage.objects for insert
with check (
    bucket_id = 'orbitdesk-private-files'
    and public.orbit_storage_path_has_role(name, 'member')
);

drop policy if exists "storage_private_files_delete_moderator" on storage.objects;
create policy "storage_private_files_delete_moderator"
on storage.objects for delete
using (
    bucket_id = 'orbitdesk-private-files'
    and public.orbit_storage_path_has_role(name, 'moderator')
);
