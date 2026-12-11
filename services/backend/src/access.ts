import { Hono } from 'hono';
import { bodyLimit } from 'hono/body-limit';
import { HTTPException } from 'hono/http-exception';
import { authenticate, type AuthConfig } from './auth.ts';

export interface AccessEnv extends AuthConfig {
  DB: D1Database;
  // 32 random bytes, base64 encoded. Required for approvals; never returned.
  ACTIVATION_KEY?: string;
}

const permissions = [
  'codes:view',
  'codes:approve',
  'admin_permissions:view',
  'admin_permissions:add',
  'admin_permissions:delete',
] as const;
type Permission = (typeof permissions)[number];
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const ttl = 72 * 60 * 60 * 1000;
const columns =
  'id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at';
const hasGrant = `EXISTS (SELECT 1 FROM admin_permissions, json_each(grants)
  WHERE firebase_uid = ? AND value = ?)`;

function fail(status: 400 | 403 | 404 | 409 | 503, error: string): never {
  throw new HTTPException(status, { res: Response.json({ error }, { status }) });
}

function object(value: unknown, keys: string[]): Record<string, unknown> {
  if (
    !value ||
    typeof value !== 'object' ||
    Array.isArray(value) ||
    Object.keys(value).some((key) => !keys.includes(key))
  )
    fail(400, 'invalid_payload');
  return value as Record<string, unknown>;
}

function text(value: unknown, max: number): string {
  if (
    typeof value !== 'string' ||
    !value.trim() ||
    value.trim().length > max ||
    value.split('').some((char) => char.charCodeAt(0) < 32 || char.charCodeAt(0) === 127)
  )
    fail(400, 'invalid_payload');
  return value.trim();
}

async function requireGrant(db: D1Database, uid: string, permission: Permission) {
  if (!(await db.prepare(`SELECT 1 WHERE ${hasGrant}`).bind(uid, permission).first())) {
    fail(403, 'forbidden');
  }
}

function publicRequest(row: Record<string, unknown>) {
  return {
    ...row,
    state:
      row.activated_at !== null
        ? 'activated'
        : row.status === 'approved' && Number(row.expires_at) <= Date.now()
          ? 'expired'
          : row.status,
  };
}

async function credentials(encodedKey: string | undefined, requestId: string) {
  if (!encodedKey) fail(503, 'activation_not_configured');
  let bytes: Uint8Array;
  try {
    bytes = Uint8Array.from(atob(encodedKey), (c) => c.charCodeAt(0));
  } catch {
    fail(503, 'activation_not_configured');
  }
  if (bytes.length !== 32) fail(503, 'activation_not_configured');
  const key = await crypto.subtle.importKey('raw', bytes, 'HKDF', false, ['deriveKey']);
  const derive = (
    info: string,
    algorithm: Parameters<typeof crypto.subtle.deriveKey>[2],
    usages: Parameters<typeof crypto.subtle.deriveKey>[4],
  ) =>
    crypto.subtle.deriveKey(
      {
        name: 'HKDF',
        hash: 'SHA-256',
        salt: new Uint8Array(32),
        info: new TextEncoder().encode(info),
      },
      key,
      algorithm,
      false,
      usages,
    );
  const hmac = await derive('activation-code-v1', { name: 'HMAC', hash: 'SHA-256' }, ['sign']);
  const aes = await derive('activation-email-v1', { name: 'AES-GCM', length: 256 }, ['encrypt']);
  const random = new Uint32Array(1);
  do {
    crypto.getRandomValues(random);
  } while (random[0]! >= 4_294_960_000);
  const code = String(random[0]! % 10_000).padStart(4, '0');
  const token = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replaceAll('=', '');
  const hex = (value: ArrayBuffer) =>
    [...new Uint8Array(value)].map((v) => v.toString(16).padStart(2, '0')).join('');
  const encode = (value: string) => new TextEncoder().encode(value);
  const codeVerifier = hex(await crypto.subtle.sign('HMAC', hmac, encode(`${requestId}:${code}`)));
  const linkVerifier = hex(await crypto.subtle.digest('SHA-256', encode(token)));
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const encrypted = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, additionalData: encode(requestId) },
    aes,
    encode(JSON.stringify({ code, token })),
  );
  return {
    codeVerifier,
    linkVerifier,
    payload: JSON.stringify({
      version: 1,
      iv: btoa(String.fromCharCode(...iv)),
      ciphertext: btoa(String.fromCharCode(...new Uint8Array(encrypted))),
    }),
  };
}

export const access = new Hono<{ Bindings: AccessEnv; Variables: { uid: string } }>();
access.use(
  '*',
  bodyLimit({ maxSize: 8192, onError: (c) => c.json({ error: 'payload_too_large' }, 413) }),
);
access.use('*', async (c, next) => {
  const identity = await authenticate(c.req.raw, c.env);
  if (!identity) return c.json({ error: 'auth_required' }, 401);
  c.set('uid', identity.actorId);
  await next();
});
access.onError((error, c) => {
  if (error instanceof HTTPException) return error.getResponse();
  if (error instanceof SyntaxError) return c.json({ error: 'invalid_json' }, 400);
  // Never log request payloads, SQL parameters or activation material.
  return c.json({ error: 'internal_error' }, 500);
});

access.post('/requests', async (c) => {
  const body = object(await c.req.json(), ['id', 'name', 'email', 'reason']);
  const id = text(body.id, 36).toLowerCase();
  if (!uuid.test(id)) fail(400, 'invalid_request_id');
  const name = text(body.name, 200);
  const email = text(body.email, 254);
  const reason = text(body.reason, 2000);
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) fail(400, 'invalid_email');
  const uid = c.get('uid');
  const existing = async () => {
    const row = await c.env.DB.prepare(
      `SELECT ${columns}, installation_uid FROM access_requests WHERE id=?`,
    )
      .bind(id)
      .first();
    if (!row) return null;
    if (
      row.installation_uid !== uid ||
      row.name !== name ||
      row.email !== email ||
      row.reason !== reason
    ) {
      fail(409, 'request_id_conflict');
    }
    delete row.installation_uid;
    return publicRequest(row);
  };
  const previous = await existing();
  if (previous) return c.json(previous);
  try {
    await c.env.DB.prepare(`INSERT INTO access_requests
      (id,installation_uid,name,email,reason,status,created_at) VALUES (?,?,?,?,?,'pending',?)`)
      .bind(id, uid, name, email, reason, Date.now())
      .run();
  } catch (error) {
    const retry = await existing();
    if (retry) return c.json(retry);
    if (String(error).includes('active_request_exists')) {
      const row = await c.env.DB.prepare(`SELECT ${columns} FROM access_requests
        WHERE installation_uid=? AND (status='pending' OR (status='approved' AND
          (activated_at IS NOT NULL OR expires_at > ?))) LIMIT 1`)
        .bind(uid, Date.now())
        .first();
      return c.json(
        { error: 'active_request_exists', request: row ? publicRequest(row) : null },
        409,
      );
    }
    throw error;
  }
  return c.json(await existing(), 201);
});

access.get('/requests', async (c) => {
  const cursor = c.req.query('after') ?? '';
  if (cursor && !uuid.test(cursor)) fail(400, 'invalid_cursor');
  const { results } = await c.env.DB.prepare(`SELECT ${columns} FROM access_requests
    WHERE installation_uid=? AND id>? ORDER BY id LIMIT 51`)
    .bind(c.get('uid'), cursor)
    .all();
  return c.json({
    requests: results.slice(0, 50).map(publicRequest),
    next: results.length > 50 ? results[49]!.id : null,
  });
});

access.get('/requests/:id', async (c) => {
  const row = await c.env.DB.prepare(
    `SELECT ${columns} FROM access_requests WHERE id=? AND installation_uid=?`,
  )
    .bind(c.req.param('id'), c.get('uid'))
    .first();
  if (!row) fail(404, 'not_found');
  return c.json(publicRequest(row));
});

access.get('/admin/requests', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'codes:view');
  const cursor = c.req.query('after') ?? '';
  if (cursor.length > 128) fail(400, 'invalid_cursor');
  const { results } =
    await c.env.DB.prepare(`SELECT ${columns}, installation_uid, reviewed_by, legacy_key
    FROM access_requests WHERE id>? AND ${hasGrant} ORDER BY id LIMIT 51`)
      .bind(cursor, uid, 'codes:view')
      .all();
  return c.json({
    requests: results.slice(0, 50).map(publicRequest),
    next: results.length > 50 ? results[49]!.id : null,
  });
});

access.post('/admin/requests/:id/review', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'codes:approve');
  const id = c.req.param('id');
  const body = object(await c.req.json(), ['decision', 'reason']);
  if (body.decision !== 'approved' && body.decision !== 'rejected') fail(400, 'invalid_decision');
  const reason = body.reason === undefined ? null : text(body.reason, 2000);
  const row = await c.env.DB.prepare(
    `SELECT ${columns}, reviewed_by FROM access_requests WHERE id=?`,
  )
    .bind(id)
    .first();
  if (!row) fail(404, 'not_found');
  if (row.status !== 'pending') {
    if (row.status === body.decision && row.reviewed_by === uid && row.decision_reason === reason)
      return c.json(publicRequest(row));
    fail(409, 'already_reviewed');
  }
  const issued = body.decision === 'approved' ? await credentials(c.env.ACTIVATION_KEY, id) : null;
  const now = Date.now();
  // Conditional UPDATE and dependent INSERTs share one D1 transaction.
  const statements = [
    c.env.DB.prepare(`UPDATE access_requests SET status=?,reviewed_at=?,reviewed_by=?,
    decision_reason=?,issued_at=?,expires_at=? WHERE id=? AND status='pending' AND ${hasGrant}`).bind(
      body.decision,
      now,
      uid,
      reason,
      issued ? now : null,
      issued ? now + ttl : null,
      id,
      uid,
      'codes:approve',
    ),
  ];
  if (issued) {
    statements.push(
      c.env.DB.prepare(`INSERT INTO activation_credentials(request_id,code_verifier,link_verifier)
        SELECT ?,?,? WHERE changes()=1`).bind(id, issued.codeVerifier, issued.linkVerifier),
      c.env.DB.prepare(`INSERT INTO activation_emails(request_id,encrypted_payload,created_at)
        SELECT ?,?,? WHERE changes()=1`).bind(id, issued.payload, now),
    );
  }
  const results = await c.env.DB.batch(statements);
  if (results[0]!.meta.changes !== 1) {
    await requireGrant(c.env.DB, uid, 'codes:approve');
    const current = await c.env.DB.prepare(
      `SELECT ${columns}, reviewed_by FROM access_requests WHERE id=?`,
    )
      .bind(id)
      .first();
    if (
      current?.status === body.decision &&
      current.reviewed_by === uid &&
      current.decision_reason === reason
    ) {
      return c.json(publicRequest(current));
    }
    fail(409, 'already_reviewed');
  }
  const updated = await c.env.DB.prepare(
    `SELECT ${columns}, reviewed_by FROM access_requests WHERE id=?`,
  )
    .bind(id)
    .first();
  return c.json(publicRequest(updated!));
});

access.get('/admin/permissions/:uid', async (c) => {
  await requireGrant(c.env.DB, c.get('uid'), 'admin_permissions:view');
  const row = await c.env.DB.prepare(
    `SELECT grants FROM admin_permissions WHERE firebase_uid=? AND ${hasGrant}`,
  )
    .bind(c.req.param('uid'), c.get('uid'), 'admin_permissions:view')
    .first<{ grants: string }>();
  return c.json({ uid: c.req.param('uid'), permissions: row ? JSON.parse(row.grants) : [] });
});

access.put('/admin/permissions/:uid', async (c) => {
  const actor = c.get('uid');
  const target = text(c.req.param('uid'), 128);
  if (target === actor) fail(403, 'self_modification_forbidden');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const body = object(await c.req.json(), ['permissions']);
  if (
    !Array.isArray(body.permissions) ||
    body.permissions.length > permissions.length ||
    body.permissions.some((p) => !permissions.includes(p)) ||
    new Set(body.permissions).size !== body.permissions.length
  )
    fail(400, 'invalid_permissions');
  const grants = body.permissions as Permission[];
  if (
    (grants.includes('codes:approve') && !grants.includes('codes:view')) ||
    (grants.some((p) => p === 'admin_permissions:add' || p === 'admin_permissions:delete') &&
      !grants.includes('admin_permissions:view'))
  )
    fail(400, 'missing_permission_prerequisite');
  const old = await c.env.DB.prepare('SELECT grants FROM admin_permissions WHERE firebase_uid=?')
    .bind(target)
    .first<{ grants: string }>();
  const previous: Permission[] = old ? JSON.parse(old.grants) : [];
  const added = grants.filter((p) => !previous.includes(p));
  const removed = previous.filter((p) => !grants.includes(p));
  if (added.length) await requireGrant(c.env.DB, actor, 'admin_permissions:add');
  if (removed.length) await requireGrant(c.env.DB, actor, 'admin_permissions:delete');
  for (const grant of added) await requireGrant(c.env.DB, actor, grant);
  const result = await c.env.DB.prepare(`INSERT INTO admin_permissions(firebase_uid,grants)
    SELECT ?,? WHERE ? <> ? AND ${hasGrant}
      AND (?=0 OR ${hasGrant}) AND (?=0 OR ${hasGrant})
      AND NOT EXISTS (SELECT 1 FROM json_each(?) AS requested WHERE NOT EXISTS
        (SELECT 1 FROM admin_permissions, json_each(grants) AS held WHERE firebase_uid=? AND held.value=requested.value))
      AND COALESCE((SELECT grants FROM admin_permissions WHERE firebase_uid=?),'[]')=?
    ON CONFLICT(firebase_uid) DO UPDATE SET grants=excluded.grants`)
    .bind(
      target,
      JSON.stringify([...grants].sort()),
      target,
      actor,
      actor,
      'admin_permissions:view',
      added.length,
      actor,
      'admin_permissions:add',
      removed.length,
      actor,
      'admin_permissions:delete',
      JSON.stringify(added),
      actor,
      target,
      old?.grants ?? '[]',
    )
    .run();
  if (result.meta.changes !== 1) fail(409, 'permissions_changed_retry');
  return c.json({ uid: target, permissions: [...grants].sort() });
});
