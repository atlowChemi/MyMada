import assert from 'node:assert/strict';
import { test } from 'node:test';
import { generateKeyPair, SignJWT } from 'jose';
import { verifyIdentity } from '../src/auth.ts';

const config = { FIREBASE_PROJECT_ID: 'test-project', FIREBASE_API_KEY: 'test-key' };

await test('Firebase identity is signature-, issuer-, audience- and time-checked', async () => {
  const { publicKey, privateKey } = await generateKeyPair('RS256');
  const now = Math.floor(Date.now() / 1000);
  const claims = {
    sub: 'alice',
    aud: 'test-project',
    iss: 'https://securetoken.google.com/test-project',
    iat: now,
    exp: now + 3600,
    auth_time: now,
  };
  let account: unknown = {
    users: [{ localId: 'alice', validSince: String(now), disabled: false }],
  };
  let status = 200;
  const lookup: typeof fetch = async () => Response.json(account, { status });
  const verify = async (payload: Record<string, unknown>, key = privateKey) => {
    const token = await new SignJWT(payload).setProtectedHeader({ alg: 'RS256' }).sign(key);
    const identity = await verifyIdentity(token, config, publicKey, lookup);
    if (identity) assert.match(identity.context, /^[a-f0-9]{64}$/);
    return identity?.actorId ?? null;
  };
  assert.equal(await verify(claims), 'alice');
  for (const changes of [
    { aud: 'other' },
    { iss: 'https://attacker' },
    { exp: now - 1 },
    { iat: now + 60 },
    { auth_time: now + 60 },
    { auth_time: -1 },
    { sub: '' },
    { sub: '*' },
    { sub: 'a'.repeat(129) },
    { iat: -1 },
  ])
    assert.equal(await verify({ ...claims, ...changes }), null);
  for (const field of ['sub', 'exp', 'iat', 'auth_time']) {
    const missing: Record<string, unknown> = { ...claims };
    delete missing[field];
    assert.equal(await verify(missing), null);
  }
  const foreign = await generateKeyPair('RS256');
  assert.equal(await verify(claims, foreign.privateKey), null);
  for (const authorization of ['', 'Bearer synthetic-poc', 'Basic token']) {
    assert.equal(await verifyIdentity(authorization, config, publicKey, lookup), null);
  }
  for (const user of [
    { localId: 'alice', validSince: String(now), disabled: true },
    { localId: 'alice', validSince: String(now + 1) },
    { localId: 'bob', validSince: '0' },
    { localId: 'alice', validSince: 'NaN' },
    { localId: 'alice', validSince: '-1' },
  ]) {
    account = { users: [user] };
    assert.equal(await verify(claims), null);
  }
  for (const malformed of [{}, { users: [] }, { users: [null] }]) {
    account = malformed;
    assert.equal(await verify(claims), null);
  }
  account = { users: [{ localId: 'alice', validSince: String(now) }] };
  for (status of [400, 403, 429, 500]) assert.equal(await verify(claims), null);
  status = 200;
  assert.equal(await verify(claims), 'alice');
  account = { users: [{ localId: 'alice' }] };
  assert.equal(await verify(claims), 'alice');
});
