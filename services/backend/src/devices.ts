import { register, unregister, registerRecovery, recoverOwner } from '@mymada/db/devices';
import { linkVerifier } from '@mymada/common/activation';
import { Hono } from 'hono';
import { firebaseAuth, recoverySignIn } from './auth.ts';
import { authenticatedRoutes, fail, object, text, uuid, type ApiBindings } from './http.ts';

export const devices = authenticatedRoutes();

const credential = /^[A-Za-z0-9_-]{43}$/;
devices.put('/:id/recovery', async (c) => {
  const installation = c.req.param('id');
  const { secret } = object(await c.req.json(), ['secret']);
  if (!uuid.test(installation) || typeof secret !== 'string' || !credential.test(secret))
    fail(400, 'invalid_payload');
  if (!c.get('recoverable')) fail(403, 'recovery_unavailable');
  const registered = await registerRecovery.run(c.env.DB, {
    uid: c.get('uid'),
    installation,
    verifier: await linkVerifier(secret),
    authTime: c.get('authTime'),
    expires: Date.now() + 365 * 86_400_000,
  });
  if (!registered) fail(403, 'recovery_unavailable');
  return c.json({ uid: registered.user_uid });
});

// A restored phone has no Firebase session. Only the high-entropy backup
// credential selects the owner; never accept a UID or device ID as proof.
export const recovery = new Hono<{ Bindings: ApiBindings }>();
recovery.post('/', async (c) => {
  c.header('Cache-Control', 'no-store');
  const denied = () => c.json({ error: 'recovery_unavailable' }, 403);
  const secret = /^Bearer (\S+)$/.exec(c.req.header('authorization') ?? '')?.[1];
  if (!secret || !credential.test(secret)) return denied();
  try {
    const row = await recoverOwner.run(c.env.DB, {
      verifier: await linkVerifier(secret),
      now: Date.now(),
    });
    if (!row) return denied();
    const user = await firebaseAuth(c.env).getUser(row.user_uid);
    const validAfter = user.tokensValidAfterTime ? Date.parse(user.tokensValidAfterTime) / 1000 : 0;
    if (
      user.uid !== row.user_uid ||
      user.disabled ||
      user.email ||
      user.phoneNumber ||
      user.providerData.length ||
      !Number.isFinite(validAfter) ||
      validAfter > row.auth_time
    )
      return denied();
    return c.json({
      uid: user.uid,
      activated: row.activated,
      token: await recoverySignIn(c.env, user.uid),
    });
  } catch (error) {
    if (error instanceof Error && 'code' in error && error.code === 'auth/user-not-found')
      return denied();
    return c.json({ error: 'recovery_unavailable' }, 503);
  }
});

devices.put('/:id', async (c) => {
  const id = c.req.param('id').toLowerCase();
  if (!uuid.test(id)) fail(400, 'invalid_installation_id');
  const { token: rawToken, app = 'mymada' } = object(await c.req.json(), ['token', 'app']);
  if (app !== 'mymada' && app !== 'admin') fail(400, 'invalid_app');
  const token = text(rawToken, 4096);
  if (/\s/.test(token)) fail(400, 'invalid_token');
  try {
    const result = await register.run(c.env.DB, {
      uid: c.get('uid'),
      id,
      token,
      app,
      now: Date.now(),
    });
    if (!result) fail(409, 'device_registration_conflict');
  } catch (error) {
    if (String(error).includes('UNIQUE constraint failed'))
      fail(409, 'device_registration_conflict');
    throw error;
  }
  return c.json({ installation_id: id });
});

devices.delete('/:id', async (c) => {
  const id = c.req.param('id').toLowerCase();
  if (!uuid.test(id)) fail(400, 'invalid_installation_id');
  await unregister.run(c.env.DB, { uid: c.get('uid'), id });
  return c.body(null, 204);
});
