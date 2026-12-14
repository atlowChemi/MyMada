import { authenticatedRoutes, fail, object, text, uuid, type ApiBindings } from './http.ts';
import { columns, publicRequest } from './requests.ts';

const encode = (value: string) => new TextEncoder().encode(value);
const bytes = (value: string) => Uint8Array.from(atob(value), (c) => c.charCodeAt(0));
const base64 = (value: Uint8Array) => btoa(String.fromCharCode(...value));
const hex = (value: ArrayBuffer) =>
  [...new Uint8Array(value)].map((v) => v.toString(16).padStart(2, '0')).join('');

export async function activationKeys(encodedKey: string | undefined) {
  if (!encodedKey) fail(503, 'activation_not_configured');
  let raw: Uint8Array;
  try {
    raw = bytes(encodedKey);
  } catch {
    fail(503, 'activation_not_configured');
  }
  if (raw.length !== 32) fail(503, 'activation_not_configured');
  const key = await crypto.subtle.importKey('raw', raw, 'HKDF', false, ['deriveKey']);
  const derive = (
    info: string,
    algorithm: Parameters<typeof crypto.subtle.deriveKey>[2],
    usages: Parameters<typeof crypto.subtle.deriveKey>[4],
  ) =>
    crypto.subtle.deriveKey(
      { name: 'HKDF', hash: 'SHA-256', salt: new Uint8Array(32), info: encode(info) },
      key,
      algorithm,
      false,
      usages,
    );
  return {
    hmac: await derive('activation-code-v1', { name: 'HMAC', hash: 'SHA-256' }, ['sign']),
    aes: await derive('activation-email-v1', { name: 'AES-GCM', length: 256 }, [
      'encrypt',
      'decrypt',
    ]),
  };
}

export const codeVerifier = async (key: CryptoKey, id: string, code: string) =>
  hex(await crypto.subtle.sign('HMAC', key, encode(`${id}:${code}`)));
export const linkVerifier = async (token: string) =>
  hex(await crypto.subtle.digest('SHA-256', encode(token)));

export async function encrypt(key: CryptoKey, id: string, value: unknown) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const encrypted = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, additionalData: encode(id) },
    key,
    encode(JSON.stringify(value)),
  );
  return JSON.stringify({
    version: 1,
    iv: base64(iv),
    ciphertext: base64(new Uint8Array(encrypted)),
  });
}

export async function decrypt(key: CryptoKey, id: string, payload: string) {
  const value = JSON.parse(payload);
  if (value.version !== 1) throw new Error('Unknown activation payload');
  return JSON.parse(
    new TextDecoder().decode(
      await crypto.subtle.decrypt(
        { name: 'AES-GCM', iv: bytes(value.iv), additionalData: encode(id) },
        key,
        bytes(value.ciphertext),
      ),
    ),
  ) as { code: string; token: string; message?: string };
}

export function emailMessage(
  base: string,
  id: string,
  email: string,
  expires: number,
  code: string,
  token: string,
) {
  const link = new URL(base);
  if (link.protocol !== 'https:' || link.username || link.password || link.search || link.hash)
    fail(503, 'activation_not_configured');
  // Fragments reach Android, but are not sent to the HTTP server by scanners/browsers.
  link.hash = new URLSearchParams({ id, token }).toString();
  const expiry = new Date(expires).toISOString().replace('T', ' ').replace('Z', ' UTC');
  return JSON.stringify({
    from: 'MyMada <noreply@mymada.atlow.dev>',
    to: [email],
    subject: 'MyMada — קוד הפעלה / Activation code',
    text: `בקשתך אושרה. קוד ההפעלה שלך: ${code}
לפתיחת האפליקציה באותו מכשיר שבו הוגשה הבקשה:
${link.toString()}
בתוקף עד:
\u2066${expiry}\u2069

Your request was approved. Your activation code is: ${code}
Open the link above on the same installation that submitted the request, or enter the code in MyMada.
Expires: ${expiry}
If you did not request this, ignore this email.`,
  });
}

export async function credentials(env: ApiBindings, id: string, email: string, expires: number) {
  if (!env.RESEND_API_KEY || !env.ACTIVATION_LINK_URL) fail(503, 'activation_not_configured');
  const keys = await activationKeys(env.ACTIVATION_KEY);
  const random = new Uint32Array(1);
  do {
    crypto.getRandomValues(random);
  } while (random[0]! >= 4_294_960_000);
  const code = String(random[0]! % 10_000).padStart(4, '0');
  const token = base64(crypto.getRandomValues(new Uint8Array(32)))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replaceAll('=', '');
  return {
    codeVerifier: await codeVerifier(keys.hmac, id, code),
    linkVerifier: await linkVerifier(token),
    payload: await encrypt(keys.aes, id, {
      code,
      token,
      message: emailMessage(env.ACTIVATION_LINK_URL, id, email, expires, code, token),
    }),
  };
}

export const activation = authenticatedRoutes();

activation.post('/:id/redeem', async (c) => {
  const id = c.req.param('id');
  const body = object(await c.req.json(), ['code', 'token']);
  const manual = body.code !== undefined;
  if (manual === (body.token !== undefined)) fail(400, 'invalid_payload');
  const value = text(manual ? body.code : body.token, manual ? 4 : 43);
  if (!(manual ? /^\d{4}$/ : /^[A-Za-z0-9_-]{43}$/).test(value)) fail(400, 'invalid_payload');
  const verifier = manual
    ? await codeVerifier((await activationKeys(c.env.ACTIVATION_KEY)).hmac, id, value)
    : await linkVerifier(value);
  const uid = c.get('uid');
  const now = Date.now();
  const field = manual ? 'code_verifier' : 'link_verifier';
  // Wrong codes consume the shared, persistent budget; valid links remain usable
  // after manual-code lockout. Every mutation rechecks ownership and SQL expiry.
  const results = await c.env.DB.batch([
    c.env.DB.prepare(`UPDATE activation_credentials SET failed_attempts=failed_attempts+1
      WHERE request_id=? AND consumed_at IS NULL AND failed_attempts<5 AND ${field}<>?
      AND EXISTS (SELECT 1 FROM access_requests WHERE id=request_id AND installation_uid=?
        AND status='approved' AND activated_at IS NULL AND expires_at>unixepoch('subsec')*1000)`).bind(
      id,
      verifier,
      uid,
    ),
    c.env.DB.prepare(`UPDATE access_requests SET activated_at=?
      WHERE id=? AND installation_uid=? AND status='approved' AND activated_at IS NULL
      AND expires_at>unixepoch('subsec')*1000 AND EXISTS (
        SELECT 1 FROM activation_credentials WHERE request_id=id AND consumed_at IS NULL
        AND ${field}=? ${manual ? 'AND failed_attempts<5' : ''}) RETURNING id`).bind(
      now,
      id,
      uid,
      verifier,
    ),
    c.env.DB.prepare(`UPDATE activation_credentials SET consumed_at=?
      WHERE request_id=? AND consumed_at IS NULL AND changes()=1`).bind(now, id),
  ]);
  if (results[1]!.results.length !== 1) {
    const own = await c.env.DB.prepare(
      'SELECT id FROM access_requests WHERE id=? AND installation_uid=?',
    )
      .bind(id, uid)
      .first();
    if (!own) fail(404, 'not_found');
    fail(409, 'activation_unavailable');
  }
  const row = await c.env.DB.prepare(`SELECT ${columns} FROM access_requests WHERE id=?`)
    .bind(id)
    .first();
  return c.json(publicRequest(row!));
});

activation.post('/:id/resend', async (c) => {
  const body = object(await c.req.json(), ['id']);
  const retryId = text(body.id, 36).toLowerCase();
  if (!uuid.test(retryId)) fail(400, 'invalid_request_id');
  const id = c.req.param('id');
  const uid = c.get('uid');
  const now = Date.now();
  const result = c.env.DB.prepare(`UPDATE activation_emails SET
    resend_count=resend_count+1, queued_at=?, attempts=0,
    first_attempt_at=NULL, next_attempt_at=0, sent_at=NULL, provider_id=NULL, last_error=NULL
    WHERE request_id=? AND resend_count<3 AND lease_until<=?
    AND queued_at<=? AND (sent_at IS NOT NULL OR last_error='retry_window_elapsed')
    AND EXISTS (SELECT 1 FROM access_requests WHERE id=request_id AND installation_uid=?
      AND status='approved' AND activated_at IS NULL AND expires_at>unixepoch('subsec')*1000)
    AND NOT EXISTS (SELECT 1 FROM activation_resends WHERE request_id=? AND id=?)`).bind(
    now,
    id,
    now,
    now - 60_000,
    uid,
    id,
    retryId,
  );
  const results = await c.env.DB.batch([
    result,
    c.env.DB.prepare(`INSERT INTO activation_resends(request_id,id)
      SELECT ?,? WHERE changes()=1`).bind(id, retryId),
  ]);
  if (results[0]!.meta.changes !== 1) {
    const own = await c.env.DB.prepare(
      'SELECT id FROM access_requests WHERE id=? AND installation_uid=?',
    )
      .bind(id, uid)
      .first();
    if (!own) fail(404, 'not_found');
    const retry = await c.env.DB.prepare(
      'SELECT id FROM activation_resends WHERE request_id=? AND id=?',
    )
      .bind(id, retryId)
      .first();
    if (!retry) fail(409, 'resend_unavailable');
  }
  return c.json({ queued: true }, 202);
});
