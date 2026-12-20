import { authenticatedRoutes, fail, object, text, uuid, type ApiBindings } from './http.ts';
import { batch } from 'reylo';
import { publicRequest } from './requests.ts';
import getOwned from './queries/requests/get-owned.sql';
import countFailure from './queries/activation/count-failure.sql';
import redeem from './queries/activation/redeem.sql';
import consume from './queries/activation/consume.sql';
import resend from './queries/activation/resend.sql';
import recordResend from './queries/activation/record-resend.sql';
import getResend from './queries/activation/get-resend.sql';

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
  const attempt = { id, uid, verifier, kind: manual ? 'code' : 'link' };
  // Wrong codes consume the shared, persistent budget; valid links remain usable
  // after manual-code lockout. Every mutation rechecks ownership and SQL expiry.
  const [, activated] = await batch(c.env.DB, [
    countFailure.bindParams(attempt),
    redeem.bindParams({ ...attempt, now }),
    consume.bindParams({ id, now }),
  ]);
  const row = await getOwned.run(c.env.DB, { id, uid });
  if (!row) fail(404, 'not_found');
  if (!activated) fail(409, 'activation_unavailable');
  return c.json(publicRequest(row));
});

activation.post('/:id/resend', async (c) => {
  const body = object(await c.req.json(), ['id']);
  const retryId = text(body.id, 36).toLowerCase();
  if (!uuid.test(retryId)) fail(400, 'invalid_request_id');
  const id = c.req.param('id');
  const uid = c.get('uid');
  const now = Date.now();
  const [queued] = await batch(c.env.DB, [
    resend.bindParams({ id, uid, retryId, now, cutoff: now - 60_000 }),
    recordResend.bindParams({ id, retryId }),
  ]);
  if (!queued) {
    const own = await getOwned.run(c.env.DB, { id, uid });
    if (!own) fail(404, 'not_found');
    const retry = await getResend.run(c.env.DB, { id, retryId });
    if (!retry) fail(409, 'resend_unavailable');
  }
  return c.json({ queued: true }, 202);
});
