// OrbitDesk M5.4 Supabase Edge Function: `invite-accept`
// Validates SHA-256 invitation digest, expiry, and single-use state server-side.
// Uses SUPABASE_SERVICE_ROLE_KEY strictly on the server — NEVER shipped in Android APK.

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

async function sha256Hex(raw: string): Promise<string> {
  const bytes = new TextEncoder().encode(raw.trim());
  const hash = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(hash))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return new Response(JSON.stringify({ error: "METHOD_NOT_ALLOWED" }), { status: 405 });
  }
  const authHeader = req.headers.get("Authorization");
  if (!authHeader?.startsWith("Bearer ")) {
    return new Response(JSON.stringify({ error: "UNAUTHORIZED" }), { status: 401 });
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY")!;
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;

  const userClient = createClient(supabaseUrl, anonKey, {
    global: { headers: { Authorization: authHeader } },
  });
  const { data: userData, error: userErr } = await userClient.auth.getUser();
  if (userErr || !userData?.user) {
    return new Response(JSON.stringify({ error: "INVALID_SESSION" }), { status: 401 });
  }

  const body = await req.json().catch(() => null);
  const rawToken = typeof body?.inviteToken === "string" ? body.inviteToken.trim() : "";
  const action = body?.action === "reject" ? "reject" : "accept";
  if (rawToken.length < 16) {
    return new Response(JSON.stringify({ error: "INVALID_INVITE_TOKEN" }), { status: 400 });
  }

  const digest = await sha256Hex(rawToken);
  const adminClient = createClient(supabaseUrl, serviceKey);

  const { data: invite, error: invErr } = await adminClient
    .from("workspace_invitations")
    .select("*")
    .eq("invite_digest_sha256", digest)
    .single();

  if (invErr || !invite || invite.status !== "pending") {
    return new Response(JSON.stringify({ error: "INVITATION_NOT_FOUND_OR_USED" }), { status: 404 });
  }
  if (new Date(invite.expires_at).getTime() <= Date.now()) {
    await adminClient.from("workspace_invitations").update({ status: "expired" }).eq("id", invite.id);
    return new Response(JSON.stringify({ error: "INVITATION_EXPIRED" }), { status: 410 });
  }

  if (action === "reject") {
    await adminClient.from("workspace_invitations").update({ status: "rejected" }).eq("id", invite.id);
    return new Response(JSON.stringify({ status: "rejected" }), { status: 200 });
  }

  await adminClient.from("workspace_members").upsert({
    workspace_id: invite.workspace_id,
    user_id: userData.user.id,
    display_name: userData.user.email?.split("@")[0] ?? "Member",
    role: invite.role,
  }, { onConflict: "workspace_id,user_id" });

  await adminClient.from("workspace_invitations").update({ status: "accepted" }).eq("id", invite.id);

  return new Response(
    JSON.stringify({ status: "accepted", workspaceId: invite.workspace_id, role: invite.role }),
    { status: 200, headers: { "Content-Type": "application/json" } },
  );
});
