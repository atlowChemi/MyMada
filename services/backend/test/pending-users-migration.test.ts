import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import { Miniflare } from 'miniflare';

const directory = `${import.meta.dirname}/../../../packages/db/migrations`;
const migration = readFileSync(`${directory}/0012_pending_users.sql`, 'utf8');
const fixture = `
INSERT INTO users(firebase_uid,name,email) VALUES ('owner','Original','edited@example.test'),('admin','Admin','admin@example.test');
INSERT INTO user_permissions VALUES ('admin','admin_permissions:view'),('owner','dispatch:read');
INSERT INTO user_devices VALUES ('owner','00000000-0000-4000-8000-000000000001','fcm',1);
INSERT INTO chat_rooms(id,owner_uid,created_at) VALUES ('installation:owner','owner',1);
INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at) VALUES ('message','installation:owner','History','installation','owner',1);
INSERT INTO chat_claims VALUES ('owner','legacy-hash',1);
INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
VALUES ('request','owner','Original','request@example.test','Reason','pending',1);
INSERT INTO permission_audit VALUES ('old-audit','admin','owner','[]','["dispatch:read"]',1);
INSERT INTO admin_invitations(id,email,inviter_uid,inviter_auth_time,permissions,token_verifier,created_at,expires_at,revision)
VALUES ('00000000-0000-4000-8000-000000000002','edited@example.test','admin',0,'["codes:view"]','${'a'.repeat(64)}',1,9999999999999,'r'),
('00000000-0000-4000-8000-000000000003','edited@example.test','admin',0,'["codes:view"]','${'a'.repeat(64)}',2,9999999999999,'s');
INSERT INTO invitation_emails(request_id,encrypted_payload,created_at,queued_at)
SELECT id,'encrypted',1,1 FROM admin_invitations;
UPDATE admin_invitations SET accepted_uid='owner',accepted_at=3 WHERE revision='s';
`;
const preserved = [
  'user_permissions',
  'user_devices',
  'chat_rooms',
  'chat_messages',
  'chat_claims',
  'access_requests',
  'permission_audit',
  'invitation_emails',
];

await test('pending user migration preserves all UID ownership and backfills invitation identities without trusting contact email', () => {
  const db = new DatabaseSync(':memory:');
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of readdirSync(directory)
      .filter((f) => f.endsWith('.sql') && f < '0012')
      .sort())
      db.exec(readFileSync(`${directory}/${file}`, 'utf8'));
    db.exec(fixture);
    const before = preserved.map((table) => db.prepare(`SELECT * FROM ${table}`).all());
    db.exec('BEGIN');
    db.exec(migration);
    db.exec('COMMIT');
    assert.deepEqual(db.prepare('PRAGMA foreign_key_check').all(), []);
    assert.deepEqual(
      preserved.map((table) => db.prepare(`SELECT * FROM ${table}`).all()),
      before,
    );
    const active = db.prepare("SELECT * FROM users WHERE firebase_uid='owner'").get()!;
    const pending = db.prepare("SELECT * FROM users WHERE state='pending'").get()!;
    assert.equal(active.name, 'Original');
    assert.equal(active.state, 'active');
    assert.notEqual(active.id, pending.id);
    assert.equal(pending.firebase_uid, null);
    assert.equal(
      db.prepare("SELECT user_id FROM admin_invitations WHERE revision='r'").get()!.user_id,
      pending.id,
    );
    assert.equal(
      db.prepare("SELECT user_id FROM admin_invitations WHERE revision='s'").get()!.user_id,
      active.id,
    );
    assert.throws(
      () => db.prepare("INSERT INTO user_permissions VALUES (?,'codes:view')").run(pending.id),
      /active_user_required/,
    );
    assert.throws(
      () => db.prepare("UPDATE users SET firebase_uid='other' WHERE id=?").run(active.id),
      /user_identity_immutable/,
    );
    assert.throws(
      () =>
        db.exec("INSERT INTO users(state,invited_email) VALUES ('pending','edited@example.test')"),
      /UNIQUE/,
    );
    assert.equal(db.prepare('SELECT count(*) n FROM users').get()!.n, 3);
  } finally {
    db.close();
  }
});

await test('populated D1 migration commits with foreign keys retained', async () => {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'pending-users-migration',
          compatibilityDate: '2026-12-08',
          env: { DB: { type: 'd1', name: 'pending-users' } },
          manifest: {
            mainModule: 'index.js',
            modules: {
              'index.js': {
                type: 'esm',
                contents: 'export default { fetch() { return new Response("ok") } }',
              },
            },
          },
        },
      },
    ],
  });
  try {
    const db = await mf.getD1Database('DB');
    const statements = (sql: string) =>
      sql
        .replace(/^--.*$/gm, '')
        .trim()
        .split(/\n\s*\n/)
        .map((s) => db.prepare(s));
    for (const file of readdirSync(directory)
      .filter((f) => f.endsWith('.sql') && f < '0012')
      .sort())
      await db.batch(statements(readFileSync(`${directory}/${file}`, 'utf8')));
    for (const sql of fixture
      .trim()
      .split(/;\s*\n/)
      .filter(Boolean))
      await db.prepare(sql).run();
    const before = await db
      .prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission')
      .all();
    await db.batch(statements(migration));
    assert.deepEqual((await db.prepare('PRAGMA foreign_key_check').all()).results, []);
    assert.deepEqual(
      (await db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission').all())
        .results,
      before.results,
    );
    assert.equal(
      await db.prepare("SELECT count(*) n FROM users WHERE state='pending'").first('n'),
      1,
    );
  } finally {
    await mf.dispose();
  }
});
