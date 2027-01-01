import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import { migrationFiles } from '@mymada/db/migrations';
import {
  applyLocal,
  prepareIngestion as prepareSelected,
  reconcile,
} from '../scripts/prepare-ingestion.ts';

const prepareIngestion = (
  users: unknown,
  codes: unknown,
  auth: unknown,
  project: string,
  now: number,
) =>
  prepareSelected(
    users,
    codes,
    auth,
    project,
    [
      'codes:view',
      'codes:approve',
      'admin_permissions:view',
      'admin_permissions:add',
      'admin_permissions:delete',
    ],
    now,
  );

await test('ingestion preserves rejected history, verifies admin identities and is repeatable without side effects', () => {
  const now = Date.now();
  const users = Object.fromEntries(
    ['one', 'two', 'three'].map((uid) => [
      uid,
      {
        firstName: 'Example',
        familyName: uid,
        email: `${uid}@example.test`,
        isAdmin: true,
        fcmReg: 'old-token',
      },
    ]),
  );
  const auth = {
    project: 'demo-ingestion',
    verifiedAt: new Date(now).toISOString(),
    users: Object.entries(users).map(([localId, row]) => ({
      localId,
      email: row.email,
      disabled: false,
    })),
  };
  const original = {
    name: "O'Brian",
    email: 'old@example.test',
    reason: 'Volunteer',
    allowed: true,
    used: true,
    code: '1234',
    token: 'private-token',
    Pnum: 'extra',
    nested: { keep: true },
  };
  const codes = {
    unknown: original,
    seconds: { ...original, time: '1600000000' },
    milliseconds: { ...original, time: 1600000000001 },
  };
  const plan = prepareIngestion(users, codes, auth, auth.project, now);
  assert.throws(() => prepareSelected(users, codes, auth, auth.project, ['alert:view'], now));
  assert.throws(() => prepareSelected(users, codes, auth, auth.project, ['alert:resolve'], now));
  assert.deepEqual(
    plan.legacy.map((r) => r.createdAt),
    [null, 1600000000000, 1600000000001],
  );
  assert.deepEqual(JSON.parse(plan.legacy[0]!.original), original);
  assert.throws(() =>
    prepareIngestion(users, codes, { ...auth, project: 'wrong' }, auth.project, now),
  );
  assert.throws(() =>
    prepareIngestion(users, codes, { ...auth, users: auth.users.slice(1) }, auth.project, now),
  );
  assert.throws(() =>
    prepareIngestion(
      users,
      codes,
      { ...auth, users: auth.users.map((r) => ({ ...r, disabled: true })) },
      auth.project,
      now,
    ),
  );
  assert.throws(() =>
    prepareIngestion(
      users,
      codes,
      { ...auth, verifiedAt: new Date(0).toISOString() },
      auth.project,
      now,
    ),
  );
  assert.throws(() =>
    prepareIngestion(
      users,
      { invalid: { ...original, time: 'yesterday' } },
      auth,
      auth.project,
      now,
    ),
  );
  const db = new DatabaseSync(':memory:');
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of migrationFiles()) {
      db.exec(readFileSync(file, 'utf8'));
    }
    const statements = JSON.parse(
      JSON.stringify([...plan.adminStatements, ...plan.codeStatements]),
    );
    applyLocal(db, statements);
    reconcile(db, plan);
    const before = db.prepare('SELECT total_changes() AS n').get()!.n;
    applyLocal(db, statements);
    reconcile(db, plan);
    assert.equal(db.prepare('SELECT total_changes() AS n').get()!.n, before);
    assert.equal(db.prepare('SELECT count(*) AS n FROM user_devices').get()!.n, 0);
    const changed = prepareIngestion(
      users,
      { ...codes, unknown: { ...original, used: false } },
      auth,
      auth.project,
      now,
    );
    assert.throws(() => applyLocal(db, changed.codeStatements), /immutable/);
    reconcile(db, plan);
    db.prepare("UPDATE users SET name='Existing user edit' WHERE firebase_uid='one'").run();
    applyLocal(db, plan.adminStatements);
    assert.throws(() => reconcile(db, plan), /Admin profile mismatch/);
    assert.equal(
      db.prepare("SELECT name FROM users WHERE firebase_uid='one'").get()!.name,
      'Existing user edit',
    );
    // The same email and an obsolete imported key cannot prevent a new installation request.
    db.prepare(`INSERT INTO access_requests (id,installation_uid,name,email,reason,status,created_at)
      VALUES ('new-request','new-installation',?,?,?,'pending',?)`).run(
      original.name,
      original.email,
      original.reason,
      now,
    );
    assert.equal(
      db.prepare("SELECT status FROM access_requests WHERE id='new-request'").get()!.status,
      'pending',
    );
  } finally {
    db.close();
  }
});
