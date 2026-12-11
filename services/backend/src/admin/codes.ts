import { authenticatedRoutes, fail, object, text } from '../http.ts';
import { hasGrant, requireGrant } from '../access.ts';
import { columns, publicRequest } from '../requests.ts';

const ttl = 72 * 60 * 60 * 1000;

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

export const codes = authenticatedRoutes();

codes.get('/', async (c) => {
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

codes.post('/:id/review', async (c) => {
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
