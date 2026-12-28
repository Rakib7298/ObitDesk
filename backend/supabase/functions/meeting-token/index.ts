// OrbitDesk 1.0 — M5.6 Server-Side LiveKit SFU Room Token Edge Function (Deno / Supabase)
// Security:
//  - LIVEKIT_API_KEY and LIVEKIT_API_SECRET live EXCLUSIVELY on the server — NEVER in Android APK.
//  - Enforces meeting lock, host removal ban, workspace membership or expiring SHA-256 invite.
//  - Mints a short-lived HS256 LiveKit room grant JWT (TTL = 15 minutes).

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

function base64UrlEncode(input: Uint8Array): string {
  let bin = "";
  for (const b of input) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function signHs256Jwt(payload: Record<string, unknown>, secret: string): Promise<string> {
  const enc = new TextEncoder();
  const headerB64 = base64UrlEncode(enc.encode(JSON.stringify({ alg: "HS256", typ: "JWT" })));
  const payloadB64 = base64UrlEncode(enc.encode(JSON.stringify(payload)));
  const signingInput = `${headerB64}.${payloadB64}`;
  const key = await crypto.subtle.importKey(
    "raw",
    enc.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const sig = new Uint8Array(await crypto.subtle.sign("HMAC", key, enc.encode(signingInput)));
  return `${signingInput}.${base64UrlEncode(sig)}`;
}

async function sha256Hex(raw: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(raw));
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return new Response(JSON.stringify({ error: "METHOD_NOT_ALLOWED" }), { status: 405 });
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
  const livekitUrl = Deno.env.get("LIVEKIT_WS_URL") ?? "";
  const livekitKey = Deno.env.get("LIVEKIT_API_KEY") ?? "";
  const livekitSecret = Deno.env.get("LIVEKIT_API_SECRET") ?? "";

  if (!livekitUrl || !livekitKey || !livekitSecret) {
    return new Response(JSON.stringify({ error: "ERR_LIVEKIT_SFU_NOT_CONFIGURED" }), { status: 503 });
  }

  const admin = createClient(supabaseUrl, serviceKey);
  const body = await req.json().catch(() => ({}));
  const meetingId = typeof body?.meeting_id === "string" ? body.meeting_id.trim() : "";
  const inviteToken = typeof body?.invite_token === "string" ? body.invite_token.trim() : "";
  const displayName = typeof body?.display_name === "string" ? body.display_name.trim().slice(0, 64) : "Participant";

  const { data: meeting } = await admin.from("meetings").select("*").eq("id", meetingId).single();
  if (!meeting) return new Response(JSON.stringify({ error: "ERR_MEETING_NOT_FOUND" }), { status: 404 });
  if (meeting.state === "ended") {
    return new Response(JSON.stringify({ error: "ERR_MEETING_ALREADY_ENDED" }), { status: 410 });
  }

  let identity = "";
  let isHost = false;
  let authorized = false;

  const authHeader = req.headers.get("Authorization") ?? "";
  const jwt = authHeader.replace(/^Bearer\s+/i, "").trim();
  if (jwt) {
    const { data: userData } = await admin.auth.getUser(jwt);
    if (userData?.user?.id) {
      identity = userData.user.id;
      isHost = meeting.host_user_id === identity;
      const { data: member } = await admin
        .from("workspace_members")
        .select("role")
        .eq("workspace_id", meeting.workspace_id)
        .eq("user_id", identity)
        .single();
      authorized = Boolean(member);
    }
  }

  if (!authorized && inviteToken) {
    const digest = await sha256Hex(inviteToken);
    const { data: inv } = await admin
      .from("meeting_invitations")
      .select("*")
      .eq("meeting_id", meetingId)
      .eq("invite_digest_sha256", digest)
      .single();
    if (inv && inv.status === "active" && new Date(inv.expires_at).getTime() > Date.now()) {
      identity = `guest_${crypto.randomUUID().replace(/-/g, "").slice(0, 12)}`;
      authorized = true;
    }
  }

  if (!authorized) {
    return new Response(JSON.stringify({ error: "ERR_PERMISSION_DENIED" }), { status: 403 });
  }
  if (meeting.is_locked && !isHost) {
    return new Response(JSON.stringify({ error: "ERR_MEETING_LOCKED" }), { status: 403 });
  }

  const { data: existingPart } = await admin
    .from("meeting_participants")
    .select("role")
    .eq("meeting_id", meetingId)
    .eq("user_id", identity)
    .single();
  if (existingPart?.role === "removed") {
    return new Response(JSON.stringify({ error: "ERR_PARTICIPANT_REMOVED_BY_HOST" }), { status: 403 });
  }

  const nowSec = Math.floor(Date.now() / 1000);
  const roomJwt = await signHs256Jwt(
    {
      iss: livekitKey,
      sub: identity,
      name: displayName,
      nbf: nowSec - 5,
      exp: nowSec + 900, // 15-minute short-lived room grant
      video: {
        room: meeting.room_name,
        roomJoin: true,
        roomAdmin: isHost,
        canPublish: true,
        canSubscribe: true,
        canPublishData: true,
      },
    },
    livekitSecret,
  );

  return new Response(
    JSON.stringify({
      ws_url: livekitUrl,
      room_name: meeting.room_name,
      token: roomJwt,
      expires_in_seconds: 900,
    }),
    { status: 200, headers: { "Content-Type": "application/json" } },
  );
});
