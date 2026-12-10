import assert from 'node:assert/strict';
import { test } from 'node:test';
import { generateKeyPair, SignJWT } from 'jose';
import { authenticate } from '../src/auth.ts';
import { resolveScopes } from '../src/schema.ts';

test('Firebase identity is signature-, issuer-, audience- and time-checked', async () => {
  const { publicKey, privateKey } = await generateKeyPair('RS256');
  const now = Math.floor(Date.now() / 1000);
  const claims = {
    sub: 'alice', aud: 'test-project', iss: 'https://securetoken.google.com/test-project',
    iat: now, exp: now + 3600, auth_time: now,
  };
  const verify = async (payload: Record<string, unknown>, key = privateKey) => {
    const token = await new SignJWT(payload).setProtectedHeader({ alg: 'RS256' }).sign(key);
    return authenticate(new Request('https://backend/sync', {
      headers: { authorization: `Bearer ${token}` },
    }), 'test-project', publicKey);
  };
  assert.deepEqual(await verify(claims), {
    actorId: 'alice', partition: 'synthetic-v1', context: String(claims.exp),
  });
  for (const changes of [
    { aud: 'other' }, { iss: 'https://attacker' }, { exp: now - 1 },
    { iat: now + 60 }, { auth_time: now + 60 }, { auth_time: -1 },
    { sub: '' }, { sub: '*' }, { sub: 'a'.repeat(129) }, { iat: -1 },
  ]) assert.equal(await verify({ ...claims, ...changes }), null);
  for (const field of ['sub', 'exp', 'iat', 'auth_time']) {
    const missing: Record<string, unknown> = { ...claims };
    delete missing[field];
    assert.equal(await verify(missing), null);
  }
  const foreign = await generateKeyPair('RS256');
  assert.equal(await verify(claims, foreign.privateKey), null);
  for (const authorization of ['', 'Bearer synthetic-poc', 'Basic token']) {
    assert.equal(await authenticate(new Request('https://backend', {
      headers: { authorization },
    }), 'test-project', publicKey), null);
  }
});

test('scopes ignore client requests and expire with the authenticated token', () => {
  const args = {
    actorId: 'alice', partition: 'synthetic-v1', context: String(Date.now() / 1000 + 3600),
    requested: { owner_id: ['bob', '*'] },
  };
  assert.deepEqual(resolveScopes(args), { owner_id: ['alice'] });
  for (const changes of [
    { context: undefined }, { context: 'Infinity' }, { context: '0' },
    { partition: 'production' }, { actorId: '' }, { actorId: '*' },
  ]) assert.throws(() => resolveScopes({ ...args, ...changes }));
});
