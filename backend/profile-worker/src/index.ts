export interface Env {
  DB: D1Database;
  MEDIA_DB: D1Database;
}

interface ProfileRow {
  user_id: string;
  handle: string;
  display_name: string;
  bio: string;
  accent_color: number;
  avatar_key: string | null;
  avatar_external_url: string | null;
  banner_key: string | null;
  banner_poster_key: string | null;
  is_public: number;
  total_plays: number;
  level: number;
  active_days: number;
  streak_days: number;
  total_minutes: number;
  week_activity_bits: number;
  heatmap_compact: string;
  top_artist: string | null;
  google_sub_hash: string | null;
  created_at: number;
  updated_at: number;
}

type Relation = "self" | "friend" | "outgoing" | "incoming" | "none";

const HANDLE_REGEX = /^[a-z0-9._]{3,24}$/;
const RESERVED_HANDLES = new Set([
  "admin",
  "ame",
  "support",
  "official",
  "system",
  "staff",
  "help",
  "null",
  "undefined",
  "me",
  "profile",
  "profiles",
  "friends",
  "search",
  "media",
]);

const MAX_AVATAR_BYTES = 5_200_000; // ~5 MB cap (supports rich animated GIF avatars via chunked D1 blobs)
const MAX_BANNER_BYTES = 10_500_000; // ~10.5 MB cap (supports full Pinterest/Giphy GIFs & short MP4 banners)
const MEDIA_CHUNK_BYTES = 500_000; // 500 KB per D1 row (safely under D1's 1 MB SQL parameter limit)
const MAX_TOTAL_MEDIA_STORAGE_BYTES = 4_000_000_000; // 4 GB soft cap under D1's 5 GB free tier
const ALLOWED_GOOGLE_PROJECT_PREFIX = "228359446170-"; // ame-music GCP project (Ame Release + Ame Dev)

const ALLOWED_MEDIA_TYPES: Record<string, string> = {
  "image/webp": "webp",
  "image/jpeg": "jpg",
  "image/jpg": "jpg",
  "image/png": "png",
  "image/gif": "gif",
  "video/mp4": "mp4",
  "video/webm": "webm",
};

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type",
};

function jsonResponse(data: unknown, status = 200, extraHeaders?: Record<string, string>): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS_HEADERS,
      ...(extraHeaders ?? {}),
    },
  });
}

function errorResponse(code: string, message: string, status: number): Response {
  return jsonResponse({ error: code, message }, status);
}

function normalizeHandle(raw: unknown): string {
  if (typeof raw !== "string") return "";
  return raw
    .trim()
    .toLowerCase()
    .replace(/^@+/, "")
    .replace(/[^a-z0-9._]/g, "")
    .slice(0, 24);
}

function validateHandle(handle: string): string | null {
  if (!HANDLE_REGEX.test(handle)) {
    return "Username must be 3-24 characters using letters, numbers, dots, or underscores.";
  }
  if (handle.startsWith(".") || handle.endsWith(".") || handle.includes("..")) {
    return "Username cannot start, end, or repeat dots.";
  }
  if (RESERVED_HANDLES.has(handle)) {
    return "That username is reserved.";
  }
  return null;
}

function cleanString(raw: unknown, maxLen: number): string {
  if (typeof raw !== "string") return "";
  return raw.trim().slice(0, maxLen);
}

function cleanInt(raw: unknown, fallback: number, min: number, max: number): number {
  if (typeof raw !== "number" || !Number.isFinite(raw)) return fallback;
  return Math.max(min, Math.min(max, Math.trunc(raw)));
}

function cleanHeatmap(raw: unknown): string {
  if (typeof raw !== "string") return "";
  return raw.replace(/[^0-4]/g, "").slice(0, 371);
}

function cleanExternalUrl(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  const trimmed = raw.trim();
  if (!trimmed.startsWith("https://") || trimmed.length > 512) return null;
  return trimmed;
}

function randomHex(bytes: number): string {
  const arr = new Uint8Array(bytes);
  crypto.getRandomValues(arr);
  return Array.from(arr, (b) => b.toString(16).padStart(2, "0")).join("");
}

async function sha256Hex(input: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(input));
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

async function authenticate(request: Request, env: Env): Promise<string | null> {
  const header = request.headers.get("Authorization");
  if (!header || !header.startsWith("Bearer ")) return null;
  const token = header.slice(7).trim();
  if (token.length < 32 || token.length > 256) return null;
  const hash = await sha256Hex(token);
  const row = await env.DB.prepare("SELECT user_id FROM sessions WHERE token_hash = ?")
    .bind(hash)
    .first<{ user_id: string }>();
  return row?.user_id ?? null;
}

function serializeProfile(
  row: ProfileRow,
  origin: string,
  relation?: Relation,
  requestId?: string | null,
  friendCount?: number,
) {
  const avatarUrl = row.avatar_key ? `${origin}/media/${row.avatar_key}` : row.avatar_external_url;
  const bannerUrl = row.banner_key ? `${origin}/media/${row.banner_key}` : null;
  const bannerPosterUrl = row.banner_poster_key ? `${origin}/media/${row.banner_poster_key}` : null;
  return {
    userId: row.user_id,
    handle: row.handle,
    displayName: row.display_name,
    bio: row.bio,
    accentColorHex: row.accent_color,
    avatarUrl,
    bannerUrl,
    bannerPosterUrl,
    isPublic: row.is_public === 1,
    totalPlays: row.total_plays,
    level: row.level,
    activeDays: row.active_days,
    streakDays: row.streak_days,
    totalMinutes: row.total_minutes,
    weekActivityBits: row.week_activity_bits,
    heatmapCompact: row.heatmap_compact,
    topArtist: row.top_artist,
    updatedAt: row.updated_at,
    ...(friendCount !== undefined ? { friendCount } : {}),
    ...(relation !== undefined ? { relation } : {}),
    ...(requestId !== undefined ? { requestId } : {}),
    ...(relation === "self" ? { googleLinked: Boolean(row.google_sub_hash) } : {}),
  };
}

/**
 * Privacy-safe view of a profile for people who are not (yet) friends with a private user.
 * Same JSON shape as [serializeProfile] so clients keep parsing, but bio, banners and all
 * listening stats are blanked.
 */
function serializeMinimalProfile(
  row: ProfileRow,
  origin: string,
  relation: Relation,
  requestId: string | null,
) {
  const avatarUrl = row.avatar_key ? `${origin}/media/${row.avatar_key}` : row.avatar_external_url;
  return {
    userId: row.user_id,
    handle: row.handle,
    displayName: row.display_name,
    bio: "",
    accentColorHex: row.accent_color,
    avatarUrl,
    bannerUrl: null,
    bannerPosterUrl: null,
    isPublic: false,
    totalPlays: 0,
    level: 1,
    activeDays: 0,
    streakDays: 0,
    totalMinutes: 0,
    weekActivityBits: 0,
    heatmapCompact: "",
    topArtist: null,
    updatedAt: row.updated_at,
    relation,
    requestId,
  };
}

function safeDecode(raw: string): string | null {
  try {
    return decodeURIComponent(raw);
  } catch {
    return null;
  }
}

/** Reads a request body but aborts as soon as it exceeds [maxBytes]. Returns null when too large. */
async function readBodyCapped(request: Request, maxBytes: number): Promise<Uint8Array | null> {
  const declared = Number(request.headers.get("Content-Length") || "0");
  if (Number.isFinite(declared) && declared > maxBytes) return null;
  if (!request.body) return new Uint8Array(0);
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > maxBytes) {
      await reader.cancel().catch(() => {});
      return null;
    }
    chunks.push(value);
  }
  const out = new Uint8Array(total);
  let offset = 0;
  for (const c of chunks) {
    out.set(c, offset);
    offset += c.byteLength;
  }
  return out;
}

function clientIp(request: Request): string {
  return (
    request.headers.get("CF-Connecting-IP") ||
    request.headers.get("X-Forwarded-For")?.split(",")[0]?.trim() ||
    "unknown"
  );
}

/**
 * Fixed-window edge rate limiter backed by D1 (works on *.workers.dev with zero custom domain).
 * Returns null if allowed, or a 429 Response if exceeded.
 */
async function enforceRateLimit(
  env: Env,
  ctx: ExecutionContext,
  scope: string,
  identity: string,
  limit: number,
  windowMs = 60_000,
): Promise<Response | null> {
  const now = Date.now();
  const bucket = Math.floor(now / windowMs);
  const idHash = (await sha256Hex(`${scope}:${identity}`)).slice(0, 16);
  const key = `${scope}:${idHash}:${bucket}`;
  const expiresAt = (bucket + 2) * windowMs;

  const row = await env.DB.prepare(
    `INSERT INTO rate_limits (bucket_key, count, expires_at)
     VALUES (?, 1, ?)
     ON CONFLICT(bucket_key) DO UPDATE SET count = count + 1
     RETURNING count`,
  )
    .bind(key, expiresAt)
    .first<{ count: number }>();

  // Opportunistic cleanup of expired buckets (~5% of calls) so the table stays tiny.
  if (Math.random() < 0.05) {
    ctx.waitUntil(
      env.DB.prepare("DELETE FROM rate_limits WHERE expires_at < ?").bind(now).run().catch(() => {}),
    );
  }

  if ((row?.count ?? 0) > limit) {
    return jsonResponse(
      { error: "rate_limited", message: "Too many requests. Please wait a minute and try again." },
      429,
      { "Retry-After": String(Math.ceil(windowMs / 1000)) },
    );
  }
  return null;
}

/**
 * Verifies a Google OAuth access token issued to this app's GCP project (228359446170-*)
 * via Google's tokeninfo endpoint and returns a salted one-way SHA-256 hash of Google's
 * permanent `sub` identifier (never storing the user's email or password).
 */
async function verifyGoogleAccessToken(accessToken: unknown): Promise<{ subHash: string } | null> {
  if (typeof accessToken !== "string") return null;
  const trimmed = accessToken.trim();
  if (trimmed.length < 20 || trimmed.length > 4096) return null;

  const resp = await fetch(
    `https://www.googleapis.com/oauth2/v3/tokeninfo?access_token=${encodeURIComponent(trimmed)}`,
    { method: "GET" },
  );
  if (!resp.ok) return null;

  const info = (await resp.json().catch(() => null)) as Record<string, unknown> | null;
  if (!info) return null;

  const sub = typeof info.sub === "string" ? info.sub.trim() : "";
  const aud = typeof info.aud === "string" ? info.aud.trim() : "";
  const azp = typeof info.azp === "string" ? info.azp.trim() : "";
  const expiresIn = Number(info.expires_in ?? 0);

  if (!sub || !Number.isFinite(expiresIn) || expiresIn <= 0) return null;
  const clientMatch =
    aud.startsWith(ALLOWED_GOOGLE_PROJECT_PREFIX) || azp.startsWith(ALLOWED_GOOGLE_PROJECT_PREFIX);
  if (!clientMatch) return null;

  const subHash = await sha256Hex(`ame-google:${sub}`);
  return { subHash };
}

async function resolveFriendCounts(
  env: Env,
  userIds: string[],
): Promise<Map<string, number>> {
  const map = new Map<string, number>();
  if (userIds.length === 0) return map;
  const placeholders = userIds.map(() => "?").join(",");
  const res = await env.DB.prepare(
    `SELECT user_id, COUNT(*) AS cnt FROM friendships WHERE user_id IN (${placeholders}) GROUP BY user_id`,
  )
    .bind(...userIds)
    .all<{ user_id: string; cnt: number }>();
  for (const r of res.results) {
    map.set(r.user_id, Number(r.cnt) || 0);
  }
  return map;
}

function escapeHtml(input: string): string {
  return input
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

async function resolveRelations(
  env: Env,
  viewerId: string | null,
  targetIds: string[],
): Promise<Map<string, { relation: Relation; requestId: string | null }>> {
  const map = new Map<string, { relation: Relation; requestId: string | null }>();
  if (!viewerId || targetIds.length === 0) return map;

  for (const id of targetIds) {
    map.set(id, { relation: id === viewerId ? "self" : "none", requestId: null });
  }

  const others = targetIds.filter((id) => id !== viewerId);
  if (others.length === 0) return map;

  const placeholders = others.map(() => "?").join(",");

  const friendsRes = await env.DB.prepare(
    `SELECT friend_id FROM friendships WHERE user_id = ? AND friend_id IN (${placeholders})`,
  )
    .bind(viewerId, ...others)
    .all<{ friend_id: string }>();
  for (const r of friendsRes.results) {
    map.set(r.friend_id, { relation: "friend", requestId: null });
  }

  const outgoingRes = await env.DB.prepare(
    `SELECT id, to_user_id FROM friend_requests WHERE from_user_id = ? AND status = 'pending' AND to_user_id IN (${placeholders})`,
  )
    .bind(viewerId, ...others)
    .all<{ id: string; to_user_id: string }>();
  for (const r of outgoingRes.results) {
    if (map.get(r.to_user_id)?.relation === "none") {
      map.set(r.to_user_id, { relation: "outgoing", requestId: r.id });
    }
  }

  const incomingRes = await env.DB.prepare(
    `SELECT id, from_user_id FROM friend_requests WHERE to_user_id = ? AND status = 'pending' AND from_user_id IN (${placeholders})`,
  )
    .bind(viewerId, ...others)
    .all<{ id: string; from_user_id: string }>();
  for (const r of incomingRes.results) {
    if (map.get(r.from_user_id)?.relation === "none") {
      map.set(r.from_user_id, { relation: "incoming", requestId: r.id });
    }
  }

  return map;
}

async function handleMediaGet(
  request: Request,
  env: Env,
  ctx: ExecutionContext,
  mediaKey: string,
): Promise<Response> {
  if (!/^[abp]_[a-f0-9]+_[a-f0-9]+\.[a-z0-9]{2,4}$/.test(mediaKey)) {
    return errorResponse("invalid_media_key", "Invalid media key.", 400);
  }

  // Canonical cache key: ignore query strings so `?cb=N` cannot bypass the edge cache.
  const cache = caches.default;
  const cacheKey = new Request(`${new URL(request.url).origin}/media/${mediaKey}`, { method: "GET" });
  const cached = await cache.match(cacheKey);
  if (cached) return cached;

  // Read chunk keys first (tiny metadata query), then fetch each 500 KB BLOB cleanly
  // so even 10 MB animated GIFs never hit D1's single-query result size limit.
  const metaRes = await env.MEDIA_DB.prepare(
    "SELECT media_key, content_type, size_bytes FROM media_blobs WHERE media_key = ? OR media_key LIKE ? ORDER BY media_key ASC",
  )
    .bind(mediaKey, `${mediaKey}#%`)
    .all<{ media_key: string; content_type: string; size_bytes: number }>();

  const metas = metaRes.results;
  if (!metas || metas.length === 0) {
    return errorResponse("not_found", "Media not found.", 404);
  }

  const contentType = metas[0].content_type;
  const totalLen = metas.reduce((acc, m) => acc + Number(m.size_bytes || 0), 0);
  const body = new Uint8Array(totalLen);
  let offset = 0;

  for (const m of metas) {
    const chunkRow = await env.MEDIA_DB.prepare(
      "SELECT data FROM media_blobs WHERE media_key = ?",
    )
      .bind(m.media_key)
      .first<{ data: ArrayBuffer | number[] }>();
    if (!chunkRow) {
      return errorResponse("not_found", "Media chunk missing.", 404);
    }
    const part =
      chunkRow.data instanceof ArrayBuffer
        ? new Uint8Array(chunkRow.data)
        : new Uint8Array(chunkRow.data as number[]);
    body.set(part, offset);
    offset += part.byteLength;
  }

  const response = new Response(body.subarray(0, offset), {
    status: 200,
    headers: {
      "Content-Type": contentType,
      "Content-Length": String(offset),
      "Cache-Control": "public, max-age=86400",
      "X-Content-Type-Options": "nosniff",
      ETag: `"${mediaKey}"`,
      ...CORS_HEADERS,
    },
  });

  ctx.waitUntil(cache.put(cacheKey, response.clone()));
  return response;
}

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";
    const origin = url.origin;

    try {
      // Health check
      if (request.method === "GET" && path === "/health") {
        return jsonResponse({ ok: true, service: "ame-profiles", ts: Date.now() });
      }

      // Edge-cached media delivery
      if (request.method === "GET" && path.startsWith("/media/")) {
        const key = path.slice("/media/".length);
        return handleMediaGet(request, env, ctx, key);
      }

      // Check handle availability
      if (request.method === "GET" && path === "/v1/handles/check") {
        const normalized = normalizeHandle(url.searchParams.get("handle"));
        const err = validateHandle(normalized);
        if (err) {
          return jsonResponse({ available: false, normalized, reason: err });
        }
        const viewerId = await authenticate(request, env);
        const existing = await env.DB.prepare("SELECT user_id FROM profiles WHERE handle = ?")
          .bind(normalized)
          .first<{ user_id: string }>();
        const available = !existing || (viewerId !== null && existing.user_id === viewerId);
        return jsonResponse({
          available,
          normalized,
          reason: available ? null : "Username is already taken.",
        });
      }

      // Sign in / reclaim an existing profile via 1-tap Google Identity
      if (request.method === "POST" && path === "/v1/auth/google") {
        const limited = await enforceRateLimit(env, ctx, "auth_google", clientIp(request), 15);
        if (limited) return limited;

        const body = (await request.json().catch(() => null)) as Record<string, unknown> | null;
        if (!body) return errorResponse("bad_json", "Invalid JSON body.", 400);

        const verified = await verifyGoogleAccessToken(body.googleAccessToken);
        if (!verified) {
          return errorResponse("invalid_google_token", "Could not verify Google account. Please try again.", 401);
        }

        const existing = await env.DB.prepare("SELECT * FROM profiles WHERE google_sub_hash = ?")
          .bind(verified.subHash)
          .first<ProfileRow>();
        if (!existing) {
          return jsonResponse({ found: false });
        }

        const token = randomHex(32);
        const tokenHash = await sha256Hex(token);
        const now = Date.now();
        await env.DB.prepare(
          `INSERT INTO sessions (user_id, token_hash, created_at) VALUES (?, ?, ?)
           ON CONFLICT(user_id) DO UPDATE SET token_hash = excluded.token_hash, created_at = excluded.created_at`,
        )
          .bind(existing.user_id, tokenHash, now)
          .run();

        const counts = await resolveFriendCounts(env, [existing.user_id]);
        return jsonResponse({
          found: true,
          userId: existing.user_id,
          token,
          profile: serializeProfile(
            existing,
            origin,
            "self",
            null,
            counts.get(existing.user_id) ?? 0,
          ),
        });
      }

      // Link a Google account to the currently signed-in profile for future uninstall/reinstall recovery
      if (request.method === "POST" && path === "/v1/me/link-google") {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);

        const limited = await enforceRateLimit(env, ctx, "link_google", userId, 10);
        if (limited) return limited;

        const body = (await request.json().catch(() => null)) as Record<string, unknown> | null;
        if (!body) return errorResponse("bad_json", "Invalid JSON body.", 400);

        const verified = await verifyGoogleAccessToken(body.googleAccessToken);
        if (!verified) {
          return errorResponse("invalid_google_token", "Could not verify Google account. Please try again.", 401);
        }

        const clash = await env.DB.prepare(
          "SELECT user_id, handle FROM profiles WHERE google_sub_hash = ? AND user_id != ?",
        )
          .bind(verified.subHash, userId)
          .first<{ user_id: string; handle: string }>();
        if (clash) {
          return errorResponse(
            "google_already_linked",
            `That Google account is already linked to @${clash.handle}.`,
            409,
          );
        }

        await env.DB.prepare("UPDATE profiles SET google_sub_hash = ?, updated_at = ? WHERE user_id = ?")
          .bind(verified.subHash, Date.now(), userId)
          .run();

        const updated = await env.DB.prepare("SELECT * FROM profiles WHERE user_id = ?")
          .bind(userId)
          .first<ProfileRow>();
        return jsonResponse({
          ok: true,
          googleLinked: true,
          profile: updated ? serializeProfile(updated, origin, "self") : null,
        });
      }

      // Register a new cloud profile (optionally bound to a verified Google account)
      if (request.method === "POST" && path === "/v1/auth/register") {
        const limited = await enforceRateLimit(env, ctx, "register", clientIp(request), 5);
        if (limited) return limited;

        const body = (await request.json().catch(() => null)) as Record<string, unknown> | null;
        if (!body) return errorResponse("bad_json", "Invalid JSON body.", 400);

        let googleSubHash: string | null = null;
        if (typeof body.googleAccessToken === "string" && body.googleAccessToken.trim().length > 0) {
          const verified = await verifyGoogleAccessToken(body.googleAccessToken);
          if (!verified) {
            return errorResponse("invalid_google_token", "Could not verify Google account. Please try again.", 401);
          }
          googleSubHash = verified.subHash;
          // Idempotent reclaim: if this Google account already owns a profile, restore it instead of duplicating.
          const owned = await env.DB.prepare("SELECT * FROM profiles WHERE google_sub_hash = ?")
            .bind(googleSubHash)
            .first<ProfileRow>();
          if (owned) {
            const token = randomHex(32);
            const tokenHash = await sha256Hex(token);
            await env.DB.prepare(
              `INSERT INTO sessions (user_id, token_hash, created_at) VALUES (?, ?, ?)
               ON CONFLICT(user_id) DO UPDATE SET token_hash = excluded.token_hash, created_at = excluded.created_at`,
            )
              .bind(owned.user_id, tokenHash, Date.now())
              .run();
            const counts = await resolveFriendCounts(env, [owned.user_id]);
            return jsonResponse({
              userId: owned.user_id,
              token,
              restored: true,
              profile: serializeProfile(
                owned,
                origin,
                "self",
                null,
                counts.get(owned.user_id) ?? 0,
              ),
            });
          }
        }

        const handle = normalizeHandle(body.handle);
        const handleErr = validateHandle(handle);
        if (handleErr) return errorResponse("invalid_handle", handleErr, 400);

        const existing = await env.DB.prepare("SELECT user_id FROM profiles WHERE handle = ?")
          .bind(handle)
          .first<{ user_id: string }>();
        if (existing) {
          return errorResponse("handle_taken", "That username is already taken.", 409);
        }

        const displayName = cleanString(body.displayName, 40) || handle;
        const bio = cleanString(body.bio, 120);
        const accentColor =
          typeof body.accentColorHex === "number" && Number.isFinite(body.accentColorHex)
            ? Math.trunc(body.accentColorHex)
            : -6559714;
        const avatarExternalUrl = cleanExternalUrl(body.avatarExternalUrl);
        const isPublic = body.isPublic === false ? 0 : 1;
        const totalPlays = cleanInt(body.totalPlays, 0, 0, 5_000_000);
        const level = cleanInt(body.level, 1, 1, 999);
        const activeDays = cleanInt(body.activeDays, 0, 0, 10_000);
        const streakDays = cleanInt(body.streakDays, 0, 0, 10_000);
        const totalMinutes = cleanInt(body.totalMinutes, 0, 0, 50_000_000);
        const weekActivityBits = cleanInt(body.weekActivityBits, 0, 0, 127);
        const heatmapCompact = cleanHeatmap(body.heatmapCompact);
        const topArtist = cleanString(body.topArtist, 48) || null;

        const userId = randomHex(8);
        const token = randomHex(32);
        const tokenHash = await sha256Hex(token);
        const now = Date.now();

        await env.DB.batch([
          env.DB.prepare(
            `INSERT INTO profiles (
              user_id, handle, display_name, display_name_lower, bio, accent_color,
              avatar_external_url, is_public, total_plays, level, active_days, streak_days,
              total_minutes, week_activity_bits, heatmap_compact, top_artist, google_sub_hash,
              created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
          ).bind(
            userId,
            handle,
            displayName,
            displayName.toLowerCase(),
            bio,
            accentColor,
            avatarExternalUrl,
            isPublic,
            totalPlays,
            level,
            activeDays,
            streakDays,
            totalMinutes,
            weekActivityBits,
            heatmapCompact,
            topArtist,
            googleSubHash,
            now,
            now,
          ),
          env.DB.prepare(
            "INSERT INTO sessions (user_id, token_hash, created_at) VALUES (?, ?, ?)",
          ).bind(userId, tokenHash, now),
        ]);

        const created = await env.DB.prepare("SELECT * FROM profiles WHERE user_id = ?")
          .bind(userId)
          .first<ProfileRow>();
        if (!created) return errorResponse("server_error", "Failed to create profile.", 500);

        return jsonResponse(
          {
            userId,
            token,
            profile: serializeProfile(created, origin, "self"),
          },
          201,
        );
      }

      // Get own profile
      if (request.method === "GET" && path === "/v1/me") {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);
        const row = await env.DB.prepare("SELECT * FROM profiles WHERE user_id = ?")
          .bind(userId)
          .first<ProfileRow>();
        if (!row) return errorResponse("not_found", "Profile not found.", 404);
        return jsonResponse({ profile: serializeProfile(row, origin, "self") });
      }

      // Update own profile + stats
      if (request.method === "PUT" && path === "/v1/me") {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);
        const body = (await request.json().catch(() => null)) as Record<string, unknown> | null;
        if (!body) return errorResponse("bad_json", "Invalid JSON body.", 400);

        const current = await env.DB.prepare("SELECT * FROM profiles WHERE user_id = ?")
          .bind(userId)
          .first<ProfileRow>();
        if (!current) return errorResponse("not_found", "Profile not found.", 404);

        let nextHandle = current.handle;
        if (body.handle !== undefined) {
          const candidate = normalizeHandle(body.handle);
          const err = validateHandle(candidate);
          if (err) return errorResponse("invalid_handle", err, 400);
          if (candidate !== current.handle) {
            const clash = await env.DB.prepare(
              "SELECT user_id FROM profiles WHERE handle = ? AND user_id != ?",
            )
              .bind(candidate, userId)
              .first<{ user_id: string }>();
            if (clash) return errorResponse("handle_taken", "That username is already taken.", 409);
            nextHandle = candidate;
          }
        }

        const displayName =
          body.displayName !== undefined
            ? cleanString(body.displayName, 40) || nextHandle
            : current.display_name;
        const bio = body.bio !== undefined ? cleanString(body.bio, 120) : current.bio;
        const accentColor =
          typeof body.accentColorHex === "number" && Number.isFinite(body.accentColorHex)
            ? Math.trunc(body.accentColorHex)
            : current.accent_color;
        const avatarExternalUrl =
          body.avatarExternalUrl !== undefined
            ? cleanExternalUrl(body.avatarExternalUrl)
            : current.avatar_external_url;
        const isPublic =
          body.isPublic !== undefined ? (body.isPublic ? 1 : 0) : current.is_public;
        const totalPlays = cleanInt(body.totalPlays, current.total_plays, 0, 5_000_000);
        const level = cleanInt(body.level, current.level, 1, 999);
        const activeDays = cleanInt(body.activeDays, current.active_days, 0, 10_000);
        const streakDays = cleanInt(body.streakDays, current.streak_days, 0, 10_000);
        const totalMinutes = cleanInt(body.totalMinutes, current.total_minutes, 0, 50_000_000);
        const weekActivityBits = cleanInt(body.weekActivityBits, current.week_activity_bits, 0, 127);
        const heatmapCompact =
          body.heatmapCompact !== undefined
            ? cleanHeatmap(body.heatmapCompact)
            : current.heatmap_compact;
        const topArtist =
          body.topArtist !== undefined
            ? cleanString(body.topArtist, 48) || null
            : current.top_artist;
        const now = Date.now();

        await env.DB.prepare(
          `UPDATE profiles SET
            handle = ?, display_name = ?, display_name_lower = ?, bio = ?, accent_color = ?,
            avatar_external_url = ?, is_public = ?, total_plays = ?, level = ?, active_days = ?,
            streak_days = ?, total_minutes = ?, week_activity_bits = ?, heatmap_compact = ?,
            top_artist = ?, updated_at = ?
           WHERE user_id = ?`,
        )
          .bind(
            nextHandle,
            displayName,
            displayName.toLowerCase(),
            bio,
            accentColor,
            avatarExternalUrl,
            isPublic,
            totalPlays,
            level,
            activeDays,
            streakDays,
            totalMinutes,
            weekActivityBits,
            heatmapCompact,
            topArtist,
            now,
            userId,
          )
          .run();

        const updated = await env.DB.prepare("SELECT * FROM profiles WHERE user_id = ?")
          .bind(userId)
          .first<ProfileRow>();
        return jsonResponse({ profile: serializeProfile(updated!, origin, "self") });
      }

      // Upload compressed avatar, banner, or tiny banner_poster (~20 KB WebP Frame 0)
      if (
        request.method === "PUT" &&
        (path === "/v1/me/media/avatar" ||
          path === "/v1/me/media/banner" ||
          path === "/v1/me/media/banner_poster")
      ) {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);

        const limited = await enforceRateLimit(env, ctx, "media_upload", userId, 15);
        if (limited) return limited;

        const kind = path.endsWith("/avatar")
          ? "avatar"
          : path.endsWith("/banner_poster")
            ? "banner_poster"
            : "banner";
        const rawType = (request.headers.get("Content-Type") || "").split(";")[0].trim().toLowerCase();
        const ext = ALLOWED_MEDIA_TYPES[rawType];
        if (!ext) {
          return errorResponse("unsupported_media", `Unsupported Content-Type: ${rawType}`, 415);
        }

        const maxBytes =
          kind === "avatar"
            ? MAX_AVATAR_BYTES
            : kind === "banner_poster"
              ? 250_000
              : MAX_BANNER_BYTES;
        // Stream with a hard byte cap instead of buffering an unbounded body first.
        const bytes = await readBodyCapped(request, maxBytes);
        if (!bytes || bytes.byteLength <= 0) {
          return errorResponse(
            "payload_too_large",
            `${kind} must be under ${Math.round(maxBytes / 1024)} KB.`,
            413,
          );
        }

        // Guard total MEDIA_DB usage under free-tier ceiling (4 GB soft cap).
        const usageRow = await env.MEDIA_DB.prepare(
          "SELECT COALESCE(SUM(size_bytes), 0) AS total FROM media_blobs",
        ).first<{ total: number }>();
        if (Number(usageRow?.total ?? 0) + bytes.byteLength > MAX_TOTAL_MEDIA_STORAGE_BYTES) {
          return errorResponse("storage_full", "Media storage limit temporarily reached.", 507);
        }

        const prefix = kind === "avatar" ? "a" : kind === "banner_poster" ? "p" : "b";
        // Opaque key: never embed the account's user_id in a public URL.
        const mediaKey = `${prefix}_${randomHex(8)}_${randomHex(4)}.${ext}`;
        const now = Date.now();

        // Capture previous keys so we can evict replaced blobs from edge cache (L10).
        const prevRow = await env.DB.prepare(
          "SELECT avatar_key, banner_key, banner_poster_key FROM profiles WHERE user_id = ?",
        )
          .bind(userId)
          .first<{ avatar_key: string | null; banner_key: string | null; banner_poster_key: string | null }>();
        const prevKeys: string[] = [];
        if (kind === "avatar" && prevRow?.avatar_key) prevKeys.push(prevRow.avatar_key);
        if (kind === "banner" && prevRow?.banner_key) prevKeys.push(prevRow.banner_key);
        if (kind === "banner_poster" && prevRow?.banner_poster_key) prevKeys.push(prevRow.banner_poster_key);
        if (kind === "banner" && ext !== "gif" && ext !== "mp4" && ext !== "webm" && prevRow?.banner_poster_key) {
          prevKeys.push(prevRow.banner_poster_key);
        }

        // Replace previous blob(s) for this user+kind, writing 500 KB chunks sequentially
        // so up to 10.5 MB animated GIFs/MP4s never exceed D1's 1 MB statement/batch limit.
        const fullBytes = bytes;
        await env.MEDIA_DB.prepare("DELETE FROM media_blobs WHERE owner_id = ? AND kind = ?")
          .bind(userId, kind)
          .run();
        const totalChunks = Math.max(1, Math.ceil(fullBytes.byteLength / MEDIA_CHUNK_BYTES));
        for (let i = 0; i < totalChunks; i++) {
          const start = i * MEDIA_CHUNK_BYTES;
          const end = Math.min(fullBytes.byteLength, start + MEDIA_CHUNK_BYTES);
          const slice = fullBytes.slice(start, end);
          const chunkKey = i === 0 ? mediaKey : `${mediaKey}#${String(i).padStart(3, "0")}`;
          await env.MEDIA_DB.prepare(
            "INSERT INTO media_blobs (media_key, owner_id, kind, content_type, size_bytes, data, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
          )
            .bind(chunkKey, userId, kind, rawType, slice.byteLength, slice, now)
            .run();
        }

        const column =
          kind === "avatar"
            ? "avatar_key"
            : kind === "banner_poster"
              ? "banner_poster_key"
              : "banner_key";
        if (kind === "banner" && ext !== "gif" && ext !== "mp4" && ext !== "webm") {
          // Static banner needs no separate poster — clear any stale poster from an earlier GIF.
          await env.MEDIA_DB.prepare("DELETE FROM media_blobs WHERE owner_id = ? AND kind = 'banner_poster'")
            .bind(userId)
            .run();
          await env.DB.prepare(
            "UPDATE profiles SET banner_key = ?, banner_poster_key = NULL, updated_at = ? WHERE user_id = ?",
          )
            .bind(mediaKey, now, userId)
            .run();
        } else {
          await env.DB.prepare(`UPDATE profiles SET ${column} = ?, updated_at = ? WHERE user_id = ?`)
            .bind(mediaKey, now, userId)
            .run();
        }

        for (const oldKey of prevKeys) {
          ctx.waitUntil(
            caches.default.delete(new Request(`${origin}/media/${oldKey}`, { method: "GET" })),
          );
        }

        return jsonResponse({
          key: mediaKey,
          url: `${origin}/media/${mediaKey}`,
          sizeBytes: bytes.byteLength,
        });
      }

      // Delete avatar or banner
      if (
        request.method === "DELETE" &&
        (path === "/v1/me/media/avatar" || path === "/v1/me/media/banner")
      ) {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);
        const kind = path.endsWith("/avatar") ? "avatar" : "banner";
        const prevRow = await env.DB.prepare(
          "SELECT avatar_key, banner_key, banner_poster_key FROM profiles WHERE user_id = ?",
        )
          .bind(userId)
          .first<{ avatar_key: string | null; banner_key: string | null; banner_poster_key: string | null }>();
        const keysToEvict: string[] = [];
        if (kind === "avatar" && prevRow?.avatar_key) keysToEvict.push(prevRow.avatar_key);
        if (kind === "banner") {
          if (prevRow?.banner_key) keysToEvict.push(prevRow.banner_key);
          if (prevRow?.banner_poster_key) keysToEvict.push(prevRow.banner_poster_key);
        }
        await env.MEDIA_DB.prepare("DELETE FROM media_blobs WHERE owner_id = ? AND kind = ?")
          .bind(userId, kind)
          .run();
        if (kind === "banner") {
          await env.MEDIA_DB.prepare("DELETE FROM media_blobs WHERE owner_id = ? AND kind = 'banner_poster'")
            .bind(userId)
            .run();
          await env.DB.prepare(
            "UPDATE profiles SET banner_key = NULL, banner_poster_key = NULL, updated_at = ? WHERE user_id = ?",
          )
            .bind(Date.now(), userId)
            .run();
        } else {
          await env.DB.prepare("UPDATE profiles SET avatar_key = NULL, updated_at = ? WHERE user_id = ?")
            .bind(Date.now(), userId)
            .run();
        }
        for (const oldKey of keysToEvict) {
          ctx.waitUntil(
            caches.default.delete(new Request(`${origin}/media/${oldKey}`, { method: "GET" })),
          );
        }
        return jsonResponse({ ok: true });
      }

      // Search public profiles by @handle or display name
      if (request.method === "GET" && path === "/v1/profiles/search") {
        const limited = await enforceRateLimit(env, ctx, "search", clientIp(request), 40);
        if (limited) return limited;

        const rawQ = (url.searchParams.get("q") || "")
          .trim()
          .toLowerCase()
          .replace(/^@+/, "")
          .slice(0, 32);
        const likeQ = rawQ.replace(/[\\%_]/g, (c) => `\\${c}`);
        const limit = cleanInt(Number(url.searchParams.get("limit") || 20), 20, 1, 30);
        const viewerId = await authenticate(request, env);

        let rows: ProfileRow[];
        if (!rawQ) {
          // Discover recently active public profiles when query is blank.
          const res = await env.DB.prepare(
            `SELECT * FROM profiles
             WHERE is_public = 1 AND (? IS NULL OR user_id != ?)
             ORDER BY updated_at DESC
             LIMIT ?`,
          )
            .bind(viewerId, viewerId, limit)
            .all<ProfileRow>();
          rows = res.results;
        } else {
          const prefix = `${likeQ}%`;
          const contains = `%${likeQ}%`;
          const res = await env.DB.prepare(
            `SELECT * FROM profiles
             WHERE is_public = 1
               AND (handle LIKE ? ESCAPE '\\' OR display_name_lower LIKE ? ESCAPE '\\' OR handle LIKE ? ESCAPE '\\' OR display_name_lower LIKE ? ESCAPE '\\')
             ORDER BY
               CASE
                 WHEN handle = ? THEN 0
                 WHEN handle LIKE ? ESCAPE '\\' THEN 1
                 WHEN display_name_lower LIKE ? ESCAPE '\\' THEN 2
                 ELSE 3
               END,
               streak_days DESC,
               updated_at DESC
             LIMIT ?`,
          )
            .bind(prefix, prefix, contains, contains, rawQ, prefix, prefix, limit)
            .all<ProfileRow>();
          rows = res.results;
        }

        const [rels, counts] = await Promise.all([
          resolveRelations(
            env,
            viewerId,
            rows.map((r) => r.user_id),
          ),
          resolveFriendCounts(
            env,
            rows.map((r) => r.user_id),
          ),
        ]);
        return jsonResponse({
          results: rows.map((row) => {
            const rel = rels.get(row.user_id);
            return serializeProfile(
              row,
              origin,
              rel?.relation ?? "none",
              rel?.requestId ?? null,
              counts.get(row.user_id) ?? 0,
            );
          }),
        });
      }

      // Fetch a single profile by userId or @handle
      if (request.method === "GET" && path.startsWith("/v1/profiles/")) {
        const identifier = (safeDecode(path.slice("/v1/profiles/".length)) ?? "").trim();
        if (!identifier) return errorResponse("bad_request", "Missing profile identifier.", 400);
        const viewerId = await authenticate(request, env);

        const row = identifier.startsWith("@")
          ? await env.DB.prepare("SELECT * FROM profiles WHERE handle = ?")
              .bind(normalizeHandle(identifier))
              .first<ProfileRow>()
          : await env.DB.prepare("SELECT * FROM profiles WHERE user_id = ? OR handle = ?")
              .bind(identifier, identifier.toLowerCase())
              .first<ProfileRow>();

        if (!row) return errorResponse("not_found", "Profile not found.", 404);
        const rels = await resolveRelations(env, viewerId, [row.user_id]);
        const rel = rels.get(row.user_id) ?? { relation: "none" as Relation, requestId: null };

        if (row.is_public === 0 && rel.relation !== "self" && rel.relation !== "friend") {
          return errorResponse("private_profile", "This profile is private.", 403);
        }
        const counts = await resolveFriendCounts(env, [row.user_id]);
        return jsonResponse({
          profile: serializeProfile(
            row,
            origin,
            rel.relation,
            rel.requestId,
            counts.get(row.user_id) ?? 0,
          ),
        });
      }

      // Aesthetic shareable web card + Ame deep-link redirect (/u/@handle)
      if (request.method === "GET" && path.startsWith("/u/")) {
        const rawHandle = (safeDecode(path.slice("/u/".length)) ?? "").trim();
        const handle = normalizeHandle(rawHandle);
        if (!handle) {
          return new Response("Profile not found", { status: 404 });
        }
        const row = await env.DB.prepare("SELECT * FROM profiles WHERE handle = ?")
          .bind(handle)
          .first<ProfileRow>();
        if (!row) {
          return new Response("Profile not found", { status: 404 });
        }
        const deepLink = `ame://friend?u=${encodeURIComponent(row.handle)}`;
        // Private profiles expose only the handle on the public web card (no name/bio/avatar).
        const isPrivateCard = row.is_public === 0;
        const name = escapeHtml(isPrivateCard ? `@${row.handle}` : row.display_name || `@${row.handle}`);
        const bio = escapeHtml(isPrivateCard ? "Private profile" : row.bio || "Listening on Ame Music");
        const avatar = isPrivateCard
          ? ""
          : row.avatar_key
            ? `${origin}/media/${row.avatar_key}`
            : (row.avatar_external_url || "");
        const html = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>${name} (@${escapeHtml(row.handle)}) · Ame</title>
<style>
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0c0c10;color:#fff;font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;padding:24px;box-sizing:border-box}
.card{max-width:340px;width:100%;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.12);border-radius:28px;padding:28px 24px;text-align:center;backdrop-filter:blur(24px)}
.av{width:88px;height:88px;border-radius:50%;object-fit:cover;background:#1e1e26;margin:0 auto 14px;display:block}
h1{margin:0 0 4px;font-size:22px;font-weight:700}
.h{color:#a1a1aa;font-size:14px;margin:0 0 12px}
.b{color:#d4d4d8;font-size:13px;line-height:1.45;margin:0 0 22px}
.btn{display:inline-block;width:100%;box-sizing:border-box;padding:13px 18px;border-radius:999px;background:#fff;color:#000;text-decoration:none;font-weight:700;font-size:14px}
</style>
</head>
<body>
<div class="card">
${avatar ? `<img class="av" src="${escapeHtml(avatar)}" alt="${name}"/>` : ""}
<h1>${name}</h1>
<p class="h">@${escapeHtml(row.handle)}</p>
<p class="b">${bio}</p>
<a class="btn" href="${deepLink}">Open in Ame</a>
</div>
<script>setTimeout(function(){window.location.href=${JSON.stringify(deepLink)};},120);</script>
</body>
</html>`;
        return new Response(html, {
          status: 200,
          headers: {
            "Content-Type": "text/html; charset=utf-8",
            "Cache-Control": isPrivateCard ? "no-store" : "public, max-age=60",
          },
        });
      }

      // Fetch friends + incoming + outgoing requests in 1 call
      if (request.method === "GET" && path === "/v1/friends") {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);

        const friendsRes = await env.DB.prepare(
          `SELECT p.* FROM friendships f
           JOIN profiles p ON p.user_id = f.friend_id
           WHERE f.user_id = ?
           ORDER BY p.streak_days DESC, f.created_at DESC`,
        )
          .bind(userId)
          .all<ProfileRow>();

        const incomingRes = await env.DB.prepare(
          `SELECT r.id AS req_id, r.created_at AS req_created_at, p.*
           FROM friend_requests r
           JOIN profiles p ON p.user_id = r.from_user_id
           WHERE r.to_user_id = ? AND r.status = 'pending'
           ORDER BY r.updated_at DESC`,
        )
          .bind(userId)
          .all<ProfileRow & { req_id: string; req_created_at: number }>();

        const outgoingRes = await env.DB.prepare(
          `SELECT r.id AS req_id, r.created_at AS req_created_at, p.*
           FROM friend_requests r
           JOIN profiles p ON p.user_id = r.to_user_id
           WHERE r.from_user_id = ? AND r.status = 'pending'
           ORDER BY r.updated_at DESC`,
        )
          .bind(userId)
          .all<ProfileRow & { req_id: string; req_created_at: number }>();

        return jsonResponse({
          friends: friendsRes.results.map((row) => serializeProfile(row, origin, "friend", null)),
          incoming: incomingRes.results.map((row) => ({
            requestId: row.req_id,
            createdAt: row.req_created_at,
            profile:
              row.is_public === 0
                ? serializeMinimalProfile(row, origin, "incoming", row.req_id)
                : serializeProfile(row, origin, "incoming", row.req_id),
          })),
          outgoing: outgoingRes.results.map((row) => ({
            requestId: row.req_id,
            createdAt: row.req_created_at,
            profile:
              row.is_public === 0
                ? serializeMinimalProfile(row, origin, "outgoing", row.req_id)
                : serializeProfile(row, origin, "outgoing", row.req_id),
          })),
        });
      }

      // Send a friend request (auto-accepts if reciprocal request already pending!)
      if (request.method === "POST" && path === "/v1/friends/request") {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);

        const limited = await enforceRateLimit(env, ctx, "friend_req", userId, 30);
        if (limited) return limited;

        const body = (await request.json().catch(() => null)) as Record<string, unknown> | null;
        const toUserId = cleanString(body?.toUserId, 64);
        if (!toUserId || toUserId === userId) {
          return errorResponse("bad_request", "Invalid target user.", 400);
        }

        const target = await env.DB.prepare("SELECT user_id FROM profiles WHERE user_id = ?")
          .bind(toUserId)
          .first<{ user_id: string }>();
        if (!target) return errorResponse("not_found", "User not found.", 404);

        const alreadyFriend = await env.DB.prepare(
          "SELECT 1 AS ok FROM friendships WHERE user_id = ? AND friend_id = ?",
        )
          .bind(userId, toUserId)
          .first<{ ok: number }>();
        if (alreadyFriend) {
          return jsonResponse({ status: "friend" });
        }

        const now = Date.now();
        // If they already requested us, immediately become friends!
        const reciprocal = await env.DB.prepare(
          "SELECT id FROM friend_requests WHERE from_user_id = ? AND to_user_id = ? AND status = 'pending'",
        )
          .bind(toUserId, userId)
          .first<{ id: string }>();
        if (reciprocal) {
          await env.DB.batch([
            env.DB.prepare(
              "UPDATE friend_requests SET status = 'accepted', updated_at = ? WHERE id = ?",
            ).bind(now, reciprocal.id),
            env.DB.prepare(
              "INSERT OR IGNORE INTO friendships (user_id, friend_id, created_at) VALUES (?, ?, ?)",
            ).bind(userId, toUserId, now),
            env.DB.prepare(
              "INSERT OR IGNORE INTO friendships (user_id, friend_id, created_at) VALUES (?, ?, ?)",
            ).bind(toUserId, userId, now),
          ]);
          return jsonResponse({ status: "friend" });
        }

        const existingReq = await env.DB.prepare(
          "SELECT id, status FROM friend_requests WHERE from_user_id = ? AND to_user_id = ?",
        )
          .bind(userId, toUserId)
          .first<{ id: string; status: string }>();

        if (existingReq) {
          await env.DB.prepare(
            "UPDATE friend_requests SET status = 'pending', updated_at = ? WHERE id = ?",
          )
            .bind(now, existingReq.id)
            .run();
          return jsonResponse({ status: "outgoing", requestId: existingReq.id });
        }

        const reqId = randomHex(10);
        await env.DB.prepare(
          "INSERT INTO friend_requests (id, from_user_id, to_user_id, status, created_at, updated_at) VALUES (?, ?, ?, 'pending', ?, ?)",
        )
          .bind(reqId, userId, toUserId, now, now)
          .run();
        return jsonResponse({ status: "outgoing", requestId: reqId }, 201);
      }

      // Accept or decline an incoming friend request
      if (
        request.method === "POST" &&
        path.startsWith("/v1/friends/requests/") &&
        path.endsWith("/respond")
      ) {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);
        const reqId = path.slice("/v1/friends/requests/".length, -"/respond".length);
        const body = (await request.json().catch(() => null)) as Record<string, unknown> | null;
        const action = cleanString(body?.action, 16);
        if (action !== "accept" && action !== "decline") {
          return errorResponse("bad_request", "Action must be 'accept' or 'decline'.", 400);
        }

        const req = await env.DB.prepare(
          "SELECT id, from_user_id, to_user_id, status FROM friend_requests WHERE id = ?",
        )
          .bind(reqId)
          .first<{ id: string; from_user_id: string; to_user_id: string; status: string }>();

        if (!req || req.to_user_id !== userId) {
          return errorResponse("not_found", "Friend request not found.", 404);
        }
        if (req.status !== "pending") {
          return errorResponse("invalid_state", "Request is no longer pending.", 409);
        }

        const now = Date.now();
        if (action === "accept") {
          // Atomic transition: only one caller can move a request out of 'pending'.
          const claimed = await env.DB.prepare(
            "UPDATE friend_requests SET status = 'accepted', updated_at = ? WHERE id = ? AND to_user_id = ? AND status = 'pending'",
          )
            .bind(now, req.id, userId)
            .run();
          if ((claimed.meta?.changes ?? 0) !== 1) {
            return errorResponse("invalid_state", "Request is no longer pending.", 409);
          }
          await env.DB.batch([
            env.DB.prepare(
              "INSERT OR IGNORE INTO friendships (user_id, friend_id, created_at) VALUES (?, ?, ?)",
            ).bind(userId, req.from_user_id, now),
            env.DB.prepare(
              "INSERT OR IGNORE INTO friendships (user_id, friend_id, created_at) VALUES (?, ?, ?)",
            ).bind(req.from_user_id, userId, now),
          ]);
          return jsonResponse({ status: "friend" });
        } else {
          await env.DB.prepare(
            "UPDATE friend_requests SET status = 'declined', updated_at = ? WHERE id = ? AND status = 'pending'",
          )
            .bind(now, req.id)
            .run();
          return jsonResponse({ status: "declined" });
        }
      }

      // Cancel outgoing pending friend request
      if (request.method === "DELETE" && path.startsWith("/v1/friends/requests/")) {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);
        const reqId = path.slice("/v1/friends/requests/".length);
        await env.DB.prepare(
          "DELETE FROM friend_requests WHERE id = ? AND from_user_id = ? AND status = 'pending'",
        )
          .bind(reqId, userId)
          .run();
        return jsonResponse({ ok: true });
      }

      // Remove a friend
      if (request.method === "DELETE" && path.startsWith("/v1/friends/")) {
        const userId = await authenticate(request, env);
        if (!userId) return errorResponse("unauthorized", "Sign in required.", 401);
        const friendId = path.slice("/v1/friends/".length);
        await env.DB.batch([
          // Drop historical request rows too so an old request id cannot be replayed to re-friend.
          env.DB.prepare(
            "DELETE FROM friend_requests WHERE (from_user_id = ? AND to_user_id = ?) OR (from_user_id = ? AND to_user_id = ?)",
          ).bind(userId, friendId, friendId, userId),
          env.DB.prepare("DELETE FROM friendships WHERE user_id = ? AND friend_id = ?").bind(
            userId,
            friendId,
          ),
          env.DB.prepare("DELETE FROM friendships WHERE user_id = ? AND friend_id = ?").bind(
            friendId,
            userId,
          ),
        ]);
        return jsonResponse({ ok: true });
      }

      return errorResponse("not_found", "Endpoint not found.", 404);
    } catch (err) {
      // Never leak raw runtime/D1 error text to clients.
      console.error("worker_error", err);
      const raw = err instanceof Error ? err.message : "";
      if (/UNIQUE constraint failed: profiles\.handle/i.test(raw)) {
        return errorResponse("handle_taken", "That username is already taken.", 409);
      }
      return errorResponse("internal_error", "Internal server error.", 500);
    }
  },
};
