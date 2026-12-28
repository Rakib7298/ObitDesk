// OrbitDesk 1.0 — M5.5 Short-Lived Signed Download URL Edge Function (Deno / Supabase)
// Security:
//  - Runs EXCLUSIVELY on the server; SUPABASE_SERVICE_ROLE_KEY is NEVER shipped in Android.
//  - Verifies either caller JWT + workspace membership OR a valid non-expired SHA-256 share link.
//  - Blocks quarantined or retention-expired files.
//  - Mints a short-lived signed URL capped at <= 300 seconds and writes an access audit record.

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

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
  const admin = createClient(supabaseUrl, serviceKey);

  const body = await req.json().catch(() => ({}));
  const fileId = typeof body?.file_id === "string" ? body.file_id.trim() : "";
  const shareToken = typeof body?.share_token === "string" ? body.share_token.trim() : "";
  const requestedTtl = Number(body?.ttl_seconds ?? 120);
  const ttlSeconds = Math.max(30, Math.min(300, Number.isFinite(requestedTtl) ? requestedTtl : 120));

  if (!fileId) {
    return new Response(JSON.stringify({ error: "ERR_FILE_ID_REQUIRED" }), { status: 400 });
  }

  const { data: fileRow, error: fileErr } = await admin
    .from("shared_files")
    .select("*")
    .eq("id", fileId)
    .single();

  if (fileErr || !fileRow) {
    return new Response(JSON.stringify({ error: "ERR_FILE_NOT_FOUND" }), { status: 404 });
  }
  if (fileRow.malware_scan_status === "quarantined") {
    return new Response(JSON.stringify({ error: "ERR_FILE_QUARANTINED" }), { status: 403 });
  }
  if (fileRow.retention_expires_at && new Date(fileRow.retention_expires_at).getTime() <= Date.now()) {
    return new Response(JSON.stringify({ error: "ERR_FILE_RETENTION_EXPIRED" }), { status: 410 });
  }

  let actorUserId: string | null = null;
  let authorized = false;

  if (shareToken) {
    const digest = await sha256Hex(shareToken);
    const { data: perm } = await admin
      .from("file_permissions")
      .select("*")
      .eq("file_id", fileId)
      .eq("share_link_digest_sha256", digest)
      .single();

    if (
      perm &&
      perm.can_download === true &&
      perm.share_link_expires_at &&
      new Date(perm.share_link_expires_at).getTime() > Date.now()
    ) {
      authorized = true;
    }
  } else {
    const authHeader = req.headers.get("Authorization") ?? "";
    const jwt = authHeader.replace(/^Bearer\s+/i, "").trim();
    if (jwt) {
      const { data: userData } = await admin.auth.getUser(jwt);
      actorUserId = userData?.user?.id ?? null;
      if (actorUserId) {
        const { data: member } = await admin
          .from("workspace_members")
          .select("role")
          .eq("workspace_id", fileRow.workspace_id)
          .eq("user_id", actorUserId)
          .single();
        authorized = Boolean(member);
      }
    }
  }

  await admin.from("file_access_audit").insert({
    file_id: fileId,
    workspace_id: fileRow.workspace_id,
    actor_user_id: actorUserId,
    action: "signed_download",
    outcome: authorized ? "allowed" : "denied",
  });

  if (!authorized) {
    return new Response(JSON.stringify({ error: "ERR_PERMISSION_DENIED" }), { status: 403 });
  }

  const { data: signed, error: signErr } = await admin.storage
    .from("orbitdesk-private-files")
    .createSignedUrl(fileRow.storage_path, ttlSeconds);

  if (signErr || !signed?.signedUrl) {
    return new Response(JSON.stringify({ error: "ERR_SIGN_URL_FAILED" }), { status: 500 });
  }

  return new Response(
    JSON.stringify({
      file_id: fileId,
      signed_url: signed.signedUrl,
      expires_in_seconds: ttlSeconds,
    }),
    { status: 200, headers: { "Content-Type": "application/json" } },
  );
});
