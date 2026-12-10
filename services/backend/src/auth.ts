import { createRemoteJWKSet, jwtVerify } from 'jose';

const keys = createRemoteJWKSet(new URL(
  'https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com',
));

// A token establishes identity only, never volunteer approval or administrator authority.
export async function authenticate(
  request: Request,
  projectId: string,
  keySet: Parameters<typeof jwtVerify>[1] = keys,
) {
  const token = /^Bearer ([^\s]+)$/i.exec(request.headers.get('authorization') ?? '')?.[1];
  if (!token) return null;
  try {
    const { payload } = await jwtVerify(token, keySet, {
      algorithms: ['RS256'],
      issuer: `https://securetoken.google.com/${projectId}`,
      audience: projectId,
      requiredClaims: ['sub', 'iat', 'exp', 'auth_time'],
    });
    const now = Math.floor(Date.now() / 1000);
    if (!payload.sub || payload.sub === '*' || payload.sub.length > 128 ||
      typeof payload.iat !== 'number' || payload.iat < 0 || payload.iat > now ||
      typeof payload.auth_time !== 'number' || payload.auth_time > now ||
      payload.auth_time < 0) return null;
    return {
      actorId: payload.sub,
      partition: 'synthetic-v1',
      context: String(payload.exp),
    };
  } catch {
    return null;
  }
}
