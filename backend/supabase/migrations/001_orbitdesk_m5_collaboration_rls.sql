-- OrbitDesk 1.0 — M5.4/M5.5 Supabase PostgreSQL Schema & Strict Server-Side RLS
-- Deploy via `supabase db push`. Never embed `service_role` keys in the Android APK.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. Workspaces
CREATE TABLE IF NOT EXISTS public.workspaces (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name TEXT NOT NULL CHECK (char_length(trim(name)) BETWEEN 1 AND 120),
    workspace_type TEXT NOT NULL CHECK (workspace_type IN ('personal', 'team', 'project', 'private', 'shared_ai')),
    description TEXT NOT NULL DEFAULT '',
    owner_user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 2. Workspace Members (authoritative RBAC source of truth)
CREATE TABLE IF NOT EXISTS public.workspace_members (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES public.workspaces(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    display_name TEXT NOT NULL DEFAULT '',
    role TEXT NOT NULL CHECK (role IN ('owner', 'admin', 'moderator', 'member', 'guest')),
    joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (workspace_id, user_id)
);

-- 3. Workspace Invitations (SHA-256 token digest ONLY; single-use + expiring)
CREATE TABLE IF NOT EXISTS public.workspace_invitations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES public.workspaces(id) ON DELETE CASCADE,
    invitee_identifier TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('admin', 'moderator', 'member', 'guest')),
    invite_digest_sha256 TEXT NOT NULL UNIQUE,
    status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'accepted', 'rejected', 'revoked', 'expired')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_by_user_id UUID NOT NULL REFERENCES auth.users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 4. Channels (channels, DMs, groups, shared AI)
CREATE TABLE IF NOT EXISTS public.channels (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES public.workspaces(id) ON DELETE CASCADE,
    name TEXT NOT NULL CHECK (char_length(trim(name)) BETWEEN 1 AND 100),
    channel_type TEXT NOT NULL CHECK (channel_type IN ('channel', 'direct', 'group', 'shared_ai')),
    is_private BOOLEAN NOT NULL DEFAULT false,
    topic TEXT NOT NULL DEFAULT '',
    created_by_user_id UUID NOT NULL REFERENCES auth.users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 5. Real-Time Chat Messages (server-authoritative timestamps + idempotency key)
CREATE TABLE IF NOT EXISTS public.chat_messages (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    channel_id UUID NOT NULL REFERENCES public.channels(id) ON DELETE CASCADE,
    workspace_id UUID NOT NULL REFERENCES public.workspaces(id) ON DELETE CASCADE,
    sender_user_id UUID NOT NULL REFERENCES auth.users(id),
    body_text TEXT NOT NULL CHECK (char_length(body_text) <= 16000),
    reply_to_message_id UUID REFERENCES public.chat_messages(id) ON DELETE SET NULL,
    reactions_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    is_pinned BOOLEAN NOT NULL DEFAULT false,
    is_edited BOOLEAN NOT NULL DEFAULT false,
    is_deleted BOOLEAN NOT NULL DEFAULT false,
    idempotency_key TEXT NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 6. Shared vs Private AI Conversations (private conversations NEVER readable by workspace members)
CREATE TABLE IF NOT EXISTS public.shared_ai_conversations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID REFERENCES public.workspaces(id) ON DELETE CASCADE,
    channel_id UUID REFERENCES public.channels(id) ON DELETE SET NULL,
    title TEXT NOT NULL,
    owner_user_id UUID NOT NULL REFERENCES auth.users(id),
    allowed_provider_keys TEXT[] NOT NULL DEFAULT '{}',
    permission_scope TEXT NOT NULL CHECK (
        permission_scope IN ('private_owner_only', 'workspace_members', 'workspace_moderators_plus', 'explicit_collaborators')
    ),
    collaborator_user_ids UUID[] NOT NULL DEFAULT '{}',
    entries_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    follow_up_tasks_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT private_scope_must_not_bind_workspace CHECK (
        (permission_scope = 'private_owner_only' AND workspace_id IS NULL)
        OR (permission_scope <> 'private_owner_only' AND workspace_id IS NOT NULL)
    )
);

-- Authoritative role rank helper (server-side RBAC enforcement)
CREATE OR REPLACE FUNCTION public.orbit_role_rank(p_role TEXT)
RETURNS INT LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE p_role
        WHEN 'owner' THEN 5
        WHEN 'admin' THEN 4
        WHEN 'moderator' THEN 3
        WHEN 'member' THEN 2
        WHEN 'guest' THEN 1
        ELSE 0
    END;
$$;

CREATE OR REPLACE FUNCTION public.orbit_has_workspace_role(p_workspace_id UUID, p_min_role TEXT)
RETURNS BOOLEAN LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public AS $$
    SELECT EXISTS (
        SELECT 1
        FROM public.workspace_members m
        WHERE m.workspace_id = p_workspace_id
          AND m.user_id = auth.uid()
          AND public.orbit_role_rank(m.role) >= public.orbit_role_rank(p_min_role)
    );
$$;

-- Enable Row Level Security on EVERY table
ALTER TABLE public.workspaces ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.workspace_members ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.workspace_invitations ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.channels ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.chat_messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.shared_ai_conversations ENABLE ROW LEVEL SECURITY;

-- RLS Policies: Workspaces
CREATE POLICY workspaces_select_member ON public.workspaces
    FOR SELECT USING (public.orbit_has_workspace_role(id, 'guest'));
CREATE POLICY workspaces_insert_owner ON public.workspaces
    FOR INSERT WITH CHECK (owner_user_id = auth.uid());
CREATE POLICY workspaces_update_admin ON public.workspaces
    FOR UPDATE USING (public.orbit_has_workspace_role(id, 'admin'));
CREATE POLICY workspaces_delete_owner_only ON public.workspaces
    FOR DELETE USING (owner_user_id = auth.uid());

-- RLS Policies: Workspace Members
CREATE POLICY members_select_member ON public.workspace_members
    FOR SELECT USING (public.orbit_has_workspace_role(workspace_id, 'guest'));
CREATE POLICY members_manage_admin ON public.workspace_members
    FOR ALL USING (public.orbit_has_workspace_role(workspace_id, 'admin'))
    WITH CHECK (public.orbit_has_workspace_role(workspace_id, 'admin') AND role <> 'owner');

-- RLS Policies: Invitations (admins+ only; acceptance runs via `invite-accept` Edge Function)
CREATE POLICY invitations_manage_admin ON public.workspace_invitations
    FOR ALL USING (public.orbit_has_workspace_role(workspace_id, 'admin'))
    WITH CHECK (public.orbit_has_workspace_role(workspace_id, 'admin'));

-- RLS Policies: Channels
CREATE POLICY channels_select_member ON public.channels
    FOR SELECT USING (public.orbit_has_workspace_role(workspace_id, 'guest'));
CREATE POLICY channels_create_member ON public.channels
    FOR INSERT WITH CHECK (public.orbit_has_workspace_role(workspace_id, 'member') AND created_by_user_id = auth.uid());
CREATE POLICY channels_manage_moderator ON public.channels
    FOR UPDATE USING (public.orbit_has_workspace_role(workspace_id, 'moderator'));

-- RLS Policies: Chat Messages (guests read-only; members post/edit own; moderators pin/delete any)
CREATE POLICY messages_select_member ON public.chat_messages
    FOR SELECT USING (public.orbit_has_workspace_role(workspace_id, 'guest'));
CREATE POLICY messages_insert_member ON public.chat_messages
    FOR INSERT WITH CHECK (
        public.orbit_has_workspace_role(workspace_id, 'member')
        AND sender_user_id = auth.uid()
    );
CREATE POLICY messages_update_sender_or_mod ON public.chat_messages
    FOR UPDATE USING (
        sender_user_id = auth.uid()
        OR public.orbit_has_workspace_role(workspace_id, 'moderator')
    );

-- RLS Policies: Shared vs Private AI Conversations (STRICT ISOLATION)
CREATE POLICY ai_conv_select_scoped ON public.shared_ai_conversations
    FOR SELECT USING (
        (permission_scope = 'private_owner_only' AND workspace_id IS NULL AND owner_user_id = auth.uid())
        OR (permission_scope = 'workspace_members' AND public.orbit_has_workspace_role(workspace_id, 'member'))
        OR (permission_scope = 'workspace_moderators_plus' AND public.orbit_has_workspace_role(workspace_id, 'moderator'))
        OR (permission_scope = 'explicit_collaborators' AND (owner_user_id = auth.uid() OR auth.uid() = ANY(collaborator_user_ids)))
    );
CREATE POLICY ai_conv_insert_scoped ON public.shared_ai_conversations
    FOR INSERT WITH CHECK (
        owner_user_id = auth.uid()
        AND (
            (permission_scope = 'private_owner_only' AND workspace_id IS NULL)
            OR (workspace_id IS NOT NULL AND public.orbit_has_workspace_role(workspace_id, 'member'))
        )
    );
CREATE POLICY ai_conv_update_authorized ON public.shared_ai_conversations
    FOR UPDATE USING (
        owner_user_id = auth.uid()
        OR (permission_scope = 'workspace_members' AND public.orbit_has_workspace_role(workspace_id, 'member'))
        OR (permission_scope = 'workspace_moderators_plus' AND public.orbit_has_workspace_role(workspace_id, 'moderator'))
        OR (permission_scope = 'explicit_collaborators' AND auth.uid() = ANY(collaborator_user_ids))
    );
