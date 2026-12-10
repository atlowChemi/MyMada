import { createRemoteJWKSet, jwtVerify } from 'jose';

const keys = createRemoteJWKSet(
  new URL(
    'https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com',
  ),
);

export interface AuthConfig {
  FIREBASE_PROJECT_ID: string;
  FIREBASE_API_KEY: string;
}

// A token establishes identity only, never volunteer approval or administrator authority.
export async function authenticate(request: Request, config: AuthConfig & { DB: D1Database }) {
  const token = /^Bearer ([^\s]+)$/i.exec(request.headers.get('authorization') ?? '')?.[1];
  if (!token) return null;
  const identity = await verifyIdentity(token, config);
  if (!identity) return null;
  // Syncular contexts are limited to 256 bytes; store the bearer privately under
  // its digest instead of forwarding the token in context headers/attachments.
  await config.DB.batch([
    config.DB.prepare('DELETE FROM auth_sessions WHERE expires_at <= ?').bind(
      Math.floor(Date.now() / 1000),
    ),
    config.DB.prepare(
      'INSERT INTO auth_sessions (id, token, expires_at) VALUES (?, ?, ?) ON CONFLICT(id) DO NOTHING',
    ).bind(identity.context, token, identity.expiresAt),
  ]);
  return identity;
}

export async function verifyIdentity(
  token: string,
  config: AuthConfig,
  keySet: Parameters<typeof jwtVerify>[1] = keys,
  fetchAccount: typeof fetch = fetch,
) {
  try {
    const { payload } = await jwtVerify(token, keySet, {
      algorithms: ['RS256'],
      issuer: `https://securetoken.google.com/${config.FIREBASE_PROJECT_ID}`,
      audience: config.FIREBASE_PROJECT_ID,
      requiredClaims: ['sub', 'iat', 'exp', 'auth_time'],
    });
    const now = Math.floor(Date.now() / 1000);
    if (
      !payload.sub ||
      payload.sub === '*' ||
      payload.sub.length > 128 ||
      typeof payload.iat !== 'number' ||
      payload.iat < 0 ||
      payload.iat > now ||
      typeof payload.auth_time !== 'number' ||
      payload.auth_time > now ||
      payload.auth_time < 0
    )
      return null;
    // No account-state cache: disablement/revocation must affect the next check.
    const response = await fetchAccount(
      `https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=${encodeURIComponent(config.FIREBASE_API_KEY)}`,
      {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ idToken: token }),
        signal: AbortSignal.timeout(5_000),
      },
    );
    if (!response.ok) return null;
    const result = (await response.json()) as {
      users?: { localId?: unknown; disabled?: unknown; validSince?: unknown }[];
    };
    const user = result.users?.length === 1 ? result.users[0] : undefined;
    // Firebase omits validSince for a new anonymous account with no revocation.
    const validSince = user?.validSince === undefined ? '0' : user.validSince;
    if (
      !user ||
      user.localId !== payload.sub ||
      (user.disabled !== undefined && user.disabled !== false) ||
      typeof validSince !== 'string' ||
      !/^\d+$/.test(validSince) ||
      !Number.isSafeInteger(Number(validSince)) ||
      payload.auth_time < Number(validSince)
    )
      return null;
    return {
      actorId: payload.sub,
      partition: 'synthetic-v1',
      expiresAt: payload.exp!,
      context: Array.from(
        new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(token))),
      )
        .map((byte) => byte.toString(16).padStart(2, '0'))
        .join(''),
    };
  } catch {
    return null;
  }
}
