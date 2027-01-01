import assert from 'node:assert/strict';
import { test } from 'node:test';
import { migrationStatements } from '@mymada/db/migrations';
import { emptyD1, migrationUnderTest } from './database.ts';

await test('recovery upgrade preserves viewers and enforces paired grants', async (t) => {
  const { migrationFile, preceding } = migrationUnderTest('20270101112315_alert_resolve.sql');
  const db = await emptyD1(t);
  const prior = [...migrationStatements(preceding)];
  for (const sql of prior) await db.prepare(sql).run();
  await db.prepare("INSERT INTO users(firebase_uid) VALUES('viewer'),('other')").run();
  await db.prepare("INSERT INTO user_permissions VALUES('viewer','alert:view')").run();
  const snapshot = async () =>
    (
      await db.batch([
        db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission'),
        db.prepare('SELECT * FROM users ORDER BY id'),
      ])
    ).map((r) => r.results);
  const before = await snapshot();
  await db.batch(
    [...migrationStatements([...preceding, migrationFile])]
      .slice(prior.length)
      .map((sql) => db.prepare(sql)),
  );
  assert.deepEqual(await snapshot(), before);
  await assert.rejects(
    db.prepare("INSERT INTO user_permissions VALUES('other','alert:resolve')").run(),
    /missing_permission/,
  );
  await assert.rejects(
    db.batch([
      db.prepare("INSERT INTO user_permissions VALUES('viewer','alert:resolve')"),
      db.prepare(
        "DELETE FROM user_permissions WHERE user_uid='viewer' AND permission='alert:view'",
      ),
    ]),
    /missing_permission/,
  );
  await assert.rejects(
    db
      .prepare(`INSERT INTO admin_invitations(id,email,inviter_uid,inviter_auth_time,permissions,token_verifier,created_at,expires_at,revision)
    VALUES(?,'other@example.test','viewer',1,'["alert:resolve"]',?,1,2,'rev')`)
      .bind(crypto.randomUUID(), 'a'.repeat(64))
      .run(),
    /missing_permission/,
  );
  assert.deepEqual(await snapshot(), before);
  assert.deepEqual((await db.prepare('PRAGMA foreign_key_check').all()).results, []);
});

await test('alert upgrade preserves populated permission constraints, audit and cache without granting access', async (t) => {
  const { migrationFile, preceding } = migrationUnderTest('20261227132622_alert_incidents.sql');
  const db = await emptyD1(t);
  const prior = [...migrationStatements(preceding)];
  for (const sql of prior) await db.prepare(sql).run();
  await db.batch([
    db.prepare(
      "INSERT INTO users(firebase_uid,permissions_revision) VALUES('manager','before'),('other','')",
    ),
    db.prepare("INSERT INTO users(state,invited_email) VALUES('pending','pending@example.test')"),
    db.prepare(
      "INSERT INTO user_permissions VALUES('manager','admin_permissions:view'),('manager','admin_permissions:invite'),('manager','dictionary:view'),('manager','dictionary:approve')",
    ),
    db.prepare("INSERT INTO permission_audit VALUES('before','actor','manager','[]','[]',1)"),
  ]);
  const snapshot = async () =>
    (
      await db.batch([
        db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission'),
        db.prepare('SELECT * FROM users ORDER BY id'),
        db.prepare('SELECT * FROM permission_audit'),
        db.prepare("SELECT name FROM sqlite_schema WHERE type='trigger' ORDER BY name"),
      ])
    ).map((r) => r.results);
  const before = await snapshot();
  const upgrade = [...migrationStatements([...preceding, migrationFile])]
    .slice(prior.length)
    .map((s) => db.prepare(s));
  await assert.rejects(
    db.batch([...upgrade, db.prepare("INSERT INTO user_permissions VALUES('other','invalid')")]),
    /CHECK/,
  );
  assert.deepEqual(await snapshot(), before);
  await db.batch(upgrade);
  assert.deepEqual(await snapshot(), before);
  await assert.rejects(
    db
      .prepare(
        "DELETE FROM user_permissions WHERE user_uid='manager' AND permission='dictionary:view'",
      )
      .run(),
    /missing_permission/,
  );
  await assert.rejects(
    db.prepare("INSERT INTO user_permissions VALUES('pending','alert:view')").run(),
    /active_user_required/,
  );
  await db.prepare("INSERT INTO user_permissions VALUES('other','alert:view')").run();
  const cache = () =>
    db
      .prepare("SELECT directory_permissions FROM users WHERE firebase_uid='other'")
      .first('directory_permissions');
  assert.deepEqual(JSON.parse(String(await cache())), ['alert:view', 'chat:view']);
  await db
    .prepare("DELETE FROM user_permissions WHERE user_uid='other' AND permission='alert:view'")
    .run();
  assert.equal(await cache(), null);
  assert.deepEqual((await db.prepare('PRAGMA foreign_key_check').all()).results, []);
});
