import { cert, getApps, initializeApp } from 'firebase-admin/app';
import { getAuth, type Auth } from 'firebase-admin/auth';
import { JWT } from 'google-auth-library';

export interface AuthConfig {
  FIREBASE_PROJECT_ID: string;
  FIREBASE_SERVICE_ACCOUNT: string;
}

// Use the service account's local signer, not the Worker OAuth transport.
export function recoverySignIn(config: AuthConfig, uid: string) {
  const name = `recovery:${config.FIREBASE_PROJECT_ID}`;
  const signer =
    getApps().find((app) => app.name === name) ??
    initializeApp({ credential: cert(JSON.parse(config.FIREBASE_SERVICE_ACCOUNT)) }, name);
  return getAuth(signer).createCustomToken(uid, { mymadaRecovery: true });
}

export function firebaseAuth(config: AuthConfig) {
  let app = getApps().find((candidate) => candidate.name === config.FIREBASE_PROJECT_ID);
  if (!app) {
    const serviceAccount = JSON.parse(config.FIREBASE_SERVICE_ACCOUNT);
    const client = new JWT({
      email: serviceAccount.client_email,
      key: serviceAccount.private_key,
      scopes: ['https://www.googleapis.com/auth/identitytoolkit'],
      // Google's default Node fetch transport fails on live Workers OAuth responses.
      transporterOptions: { fetchImplementation: fetch },
    });
    app = initializeApp(
      {
        projectId: config.FIREBASE_PROJECT_ID,
        credential: {
          getAccessToken: async () => {
            const token = await client.authorize();
            if (!token.access_token || !token.expiry_date)
              throw new Error('OAuth token unavailable');
            return {
              access_token: token.access_token,
              expires_in: Math.floor((token.expiry_date - Date.now()) / 1000),
            };
          },
        },
      },
      config.FIREBASE_PROJECT_ID,
    );
  }
  return getAuth(app);
}

// Identity does not grant volunteer approval or administrator authority.
export async function authenticate(request: Request, config: AuthConfig) {
  const token = /^Bearer ([^\s]+)$/i.exec(request.headers.get('authorization') ?? '')?.[1];
  if (!token) return null;
  try {
    const identity = await firebaseAuth(config).verifyIdToken(token, true);
    const now = Math.floor(Date.now() / 1000);
    if (
      identity.uid === '*' ||
      !Number.isSafeInteger(identity.iat) ||
      identity.iat < 0 ||
      identity.iat > now ||
      !validTimes(identity.auth_time, identity.exp, now)
    )
      return null;
    return {
      actorId: identity.uid,
      recoverable:
        identity.firebase?.sign_in_provider === 'anonymous' ||
        (identity.firebase?.sign_in_provider === 'custom' && identity.mymadaRecovery === true),
      verifiedEmail:
        identity.email_verified === true &&
        typeof identity.email === 'string' &&
        identity.firebase?.sign_in_provider === 'google.com'
          ? identity.email
          : null,
      authTime: identity.auth_time,
      displayName:
        typeof identity.name === 'string' &&
        identity.name.trim().length <= 200 &&
        !identity.name
          .split('')
          .some((char) => char.charCodeAt(0) < 32 || char.charCodeAt(0) === 127)
          ? identity.name.trim() || null
          : null,
      partition: 'synthetic-v1',
      context: JSON.stringify([identity.auth_time, identity.exp]),
    };
  } catch (error) {
    console.warn(
      'Firebase authentication failed',
      error instanceof Error && 'code' in error ? error.code : 'unknown',
    );
    return null;
  }
}

function validTimes(authTime: unknown, expiry: unknown, now: number): boolean {
  return (
    typeof authTime === 'number' &&
    Number.isSafeInteger(authTime) &&
    authTime >= 0 &&
    authTime <= now &&
    typeof expiry === 'number' &&
    Number.isSafeInteger(expiry) &&
    expiry > now &&
    authTime < expiry
  );
}

// Context is generated only after token verification, never accepted from client headers.
export async function accountStillValid(
  auth: Pick<Auth, 'getUser'>,
  actorId: string,
  context: string | undefined,
) {
  try {
    if (!actorId || actorId === '*' || actorId.length > 128 || !context) return false;
    const times: unknown = JSON.parse(context);
    if (
      !Array.isArray(times) ||
      times.length !== 2 ||
      !validTimes(times[0], times[1], Math.floor(Date.now() / 1000))
    )
      return false;
    const user = await auth.getUser(actorId);
    const validAfter =
      user.tokensValidAfterTime === undefined ? 0 : Date.parse(user.tokensValidAfterTime) / 1000;
    return (
      user.uid === actorId &&
      !user.disabled &&
      Number.isFinite(validAfter) &&
      times[0] >= validAfter
    );
  } catch {
    return false;
  }
}
