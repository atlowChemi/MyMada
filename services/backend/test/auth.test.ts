import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { Auth, UserRecord } from 'firebase-admin/auth';
import { accountStillValid } from '../src/auth.ts';

await test('compact verified context expires and follows live Firebase account state', async () => {
  const now = Math.floor(Date.now() / 1000);
  const context = JSON.stringify([now - 60, now + 3600]);
  assert.ok(new TextEncoder().encode(context).length <= 256);
  let user = { uid: 'alice', disabled: false, tokensValidAfterTime: new Date(0).toUTCString() };
  let outage = false;
  const auth: Pick<Auth, 'getUser'> = {
    getUser: async () => {
      if (outage) throw new Error('Firebase unavailable');
      return user as UserRecord;
    },
  };
  assert.equal(await accountStillValid(auth, 'alice', context), true);
  for (const invalid of [
    undefined,
    '',
    '{}',
    'null',
    '[0]',
    '[0,1,2]',
    '[0,1]',
    JSON.stringify([now + 1, now + 3600]),
    JSON.stringify([-1, now + 3600]),
    JSON.stringify(['0', now + 3600]),
  ]) {
    assert.equal(await accountStillValid(auth, 'alice', invalid), false);
  }
  assert.equal(await accountStillValid(auth, '*', context), false);
  assert.equal(await accountStillValid(auth, 'bob', context), false);
  user.disabled = true;
  assert.equal(await accountStillValid(auth, 'alice', context), false);
  user.disabled = false;
  user.tokensValidAfterTime = new Date(now * 1000).toUTCString();
  assert.equal(await accountStillValid(auth, 'alice', context), false);
  assert.equal(await accountStillValid(auth, 'alice', JSON.stringify([now, now + 3600])), true);
  user.tokensValidAfterTime = 'invalid';
  assert.equal(await accountStillValid(auth, 'alice', context), false);
  user = { uid: 'alice', disabled: false } as typeof user;
  assert.equal(await accountStillValid(auth, 'alice', context), true);
  outage = true;
  assert.equal(await accountStillValid(auth, 'alice', context), false);
});
