import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import { migrationFiles, migrationStatements } from '../scripts/migrations.ts';
import { Miniflare } from 'miniflare';

const files = migrationFiles();
const migrationFile = files.find((file) => file.endsWith('/20261219205438_dictionary.sql'))!;
const preceding = files.slice(0, files.indexOf(migrationFile));
const migration = readFileSync(migrationFile, 'utf8');

await test('populated D1 dictionary upgrade preserves grants and backfills the approved admin once', async () => {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'dictionary-migration',
          compatibilityDate: '2026-12-08',
          env: { DB: { type: 'd1', name: 'dictionary-migration' } },
          manifest: {
            mainModule: 'index.js',
            modules: {
              'index.js': {
                type: 'esm',
                contents: 'export default {fetch(){return new Response("ok")}}',
              },
            },
          },
        },
      },
    ],
  });
  try {
    const db = await mf.getD1Database('DB');
    const priorStatements = [...migrationStatements(preceding)];
    for (const sql of priorStatements) await db.prepare(sql).run();
    await db.batch([
      db.prepare(
        "INSERT INTO users(firebase_uid,permissions_revision) VALUES('admin','before'),('ordinary','before')",
      ),
      db.prepare("INSERT INTO users(state,invited_email) VALUES('pending','pending@example.test')"),
      ...[
        'codes:view',
        'codes:approve',
        'admin_permissions:view',
        'admin_permissions:add',
        'admin_permissions:delete',
      ].map((permission) =>
        db.prepare('INSERT INTO user_permissions VALUES(?,?)').bind('admin', permission),
      ),
    ]);
    const changes = [...migrationStatements([...preceding, migrationFile])].slice(
      priorStatements.length,
    );
    await db.batch(changes.map((sql) => db.prepare(sql)));
    const { results: grants } = await db
      .prepare(
        "SELECT user_uid,permission FROM user_permissions WHERE permission LIKE 'dictionary:%' ORDER BY permission",
      )
      .all();
    assert.deepEqual(grants, [
      { user_uid: 'admin', permission: 'dictionary:approve' },
      { user_uid: 'admin', permission: 'dictionary:view' },
    ]);
    const audit = await db
      .prepare(
        "SELECT revision,previous_permissions,permissions FROM permission_audit WHERE actor_uid='migration:0013-dictionary' AND target_uid='admin'",
      )
      .first<{ revision: string; previous_permissions: string; permissions: string }>();
    assert.ok(audit);
    assert.equal(JSON.parse(audit.previous_permissions).length, 6);
    assert.equal(JSON.parse(audit.permissions).length, 8);
    assert.equal(
      (await db
        .prepare("SELECT permissions_revision FROM users WHERE firebase_uid='admin'")
        .first())!.permissions_revision,
      audit.revision,
    );
    assert.equal(
      (await db
        .prepare("SELECT permissions_revision FROM users WHERE firebase_uid='ordinary'")
        .first())!.permissions_revision,
      'before',
    );
    await db
      .prepare(
        "UPDATE users SET state='active',firebase_uid='accepted' WHERE invited_email='pending@example.test'",
      )
      .run();
    assert.deepEqual(
      (await db.prepare("SELECT permission FROM user_permissions WHERE user_uid='accepted'").all())
        .results,
      [{ permission: 'chat:view' }],
    );
    assert.deepEqual((await db.prepare('PRAGMA foreign_key_check').all()).results, []);
  } finally {
    await mf.dispose();
  }
});

await test('dictionary migration preserves identity/grant triggers and requires explicit moderation grants', () => {
  const db = new DatabaseSync(':memory:');
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of preceding) db.exec(readFileSync(file, 'utf8'));
    db.exec(`INSERT INTO users(firebase_uid) VALUES('admin');
      INSERT INTO user_permissions VALUES('admin','codes:view'),('admin','codes:approve');
      INSERT INTO users(state,invited_email) VALUES('pending','pending@example.test');`);
    const grants = db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission').all();
    db.exec(migration);
    assert.deepEqual(
      db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission').all(),
      grants,
    );
    db.exec("INSERT INTO users(state,invited_email) VALUES('pending','future@example.test')");
    assert.equal(
      db.prepare('SELECT count(*) n FROM user_permissions WHERE user_uid IS NULL').get()!.n,
      0,
    );
    db.exec(
      "UPDATE users SET state='active',firebase_uid='activated' WHERE invited_email='pending@example.test'",
    );
    assert.deepEqual(
      db
        .prepare("SELECT permission FROM user_permissions WHERE user_uid='activated'")
        .all()
        .map((r) => r.permission),
      ['chat:view'],
    );
    assert.throws(
      () => db.exec("INSERT INTO user_permissions VALUES('admin','dictionary:approve')"),
      /missing_permission_prerequisite/,
    );
    db.exec(
      "INSERT INTO user_permissions VALUES('admin','dictionary:view'),('admin','dictionary:approve')",
    );
    assert.throws(
      () =>
        db.exec(
          "DELETE FROM user_permissions WHERE user_uid='admin' AND permission='dictionary:view'",
        ),
      /missing_permission_prerequisite/,
    );
    assert.throws(
      () => db.exec("INSERT INTO user_permissions VALUES('absent','dictionary:view')"),
      /active_user_required/,
    );
    // Approved legacy snapshots can honestly have no known approving UID.
    db.exec(`BEGIN;
      INSERT INTO dictionary_revisions VALUES('initial','legacy','name','definition',NULL,1,NULL);
      INSERT INTO dictionary_terms VALUES('legacy','name','definition','initial');
      COMMIT;`);
    assert.throws(
      () => db.exec("UPDATE dictionary_revisions SET name='rewritten'"),
      /immutable_dictionary_revision/,
    );
    assert.throws(
      () => db.exec('DELETE FROM dictionary_revisions'),
      /immutable_dictionary_revision/,
    );
    assert.throws(
      () => db.exec("UPDATE dictionary_terms SET definition='unreviewed'"),
      /dictionary_snapshot_mismatch/,
    );
    const insert =
      db.prepare(`INSERT INTO dictionary_suggestions(id,owner_id,term_id,name,definition,version,updated_at)
      VALUES(?,'admin',?,'name','definition','version',1)`);
    insert.run('a', 'legacy');
    assert.throws(() => insert.run('b', 'legacy'), /UNIQUE/);
    insert.run('new-a', null);
    insert.run('new-b', null);
    assert.throws(
      () => db.exec("UPDATE dictionary_suggestions SET status='approved' WHERE id='a'"),
      /CHECK/,
    );
    db.exec(
      "UPDATE dictionary_suggestions SET status='rejected',decided_by='admin',decided_at=2,reason='rejected' WHERE id='a'",
    );
    assert.throws(
      () => db.exec("UPDATE dictionary_suggestions SET name='overwrite decision' WHERE id='a'"),
      /immutable_dictionary_resolution/,
    );
    insert.run('b', 'legacy');
    assert.deepEqual(db.prepare('PRAGMA foreign_key_check').all(), []);
  } finally {
    db.close();
  }
});

await test('dictionary backfills existing five-scope admins once, audits only additions and never grants future provisioning', () => {
  const db = new DatabaseSync(':memory:');
  const bootstrap = migration.slice(
    migration.indexOf('CREATE TABLE dictionary_admin_bootstrap'),
    migration.indexOf('DROP TABLE dictionary_admin_bootstrap;') +
      'DROP TABLE dictionary_admin_bootstrap;'.length,
  );
  const legacy = [
    'codes:view',
    'codes:approve',
    'admin_permissions:view',
    'admin_permissions:add',
    'admin_permissions:delete',
  ];
  const add = (uid: string, grants: string[]) => {
    db.prepare("INSERT INTO users(firebase_uid,permissions_revision) VALUES(?,'unchanged')").run(
      uid,
    );
    for (const grant of grants)
      db.prepare('INSERT INTO user_permissions VALUES(?,?)').run(uid, grant);
  };
  const grants = (uid: string) =>
    db
      .prepare('SELECT permission FROM user_permissions WHERE user_uid=? ORDER BY permission')
      .all(uid)
      .map((row) => String(row.permission));
  const revision = (uid: string) =>
    db.prepare('SELECT permissions_revision FROM users WHERE firebase_uid=?').get(uid)!
      .permissions_revision;
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of preceding) db.exec(readFileSync(file, 'utf8'));
    add('existing-admin-a', legacy);
    add('existing-admin-b', [...legacy, 'chat:view_all', 'chat:reply', 'dispatch:read']);
    add('installation', []);
    add('volunteer', ['dispatch:read']);
    add('reviewer', ['codes:view', 'codes:approve']);
    add('permission-viewer', ['admin_permissions:view']);
    db.exec("INSERT INTO users(state,invited_email) VALUES('pending','pending@example.test')");
    const before = new Map(
      [
        'existing-admin-a',
        'existing-admin-b',
        'installation',
        'volunteer',
        'reviewer',
        'permission-viewer',
      ].map((uid) => [uid, grants(uid)]),
    );
    db.exec(migration);
    for (const uid of ['existing-admin-a', 'existing-admin-b']) {
      assert.deepEqual(
        grants(uid),
        [...before.get(uid)!, 'dictionary:view', 'dictionary:approve'].sort(),
      );
      assert.notEqual(revision(uid), 'unchanged');
      const audit = db
        .prepare(
          "SELECT * FROM permission_audit WHERE actor_uid='migration:0013-dictionary' AND target_uid=?",
        )
        .get(uid)!;
      assert.equal(audit.revision, revision(uid));
      assert.deepEqual(JSON.parse(String(audit.previous_permissions)).sort(), before.get(uid));
      assert.deepEqual(JSON.parse(String(audit.permissions)).sort(), grants(uid));
      assert.ok(Number(audit.changed_at) > Date.now() - 60_000);
    }
    for (const uid of ['installation', 'volunteer', 'reviewer', 'permission-viewer']) {
      assert.deepEqual(grants(uid), before.get(uid));
      assert.equal(revision(uid), 'unchanged');
    }
    assert.equal(
      db
        .prepare(
          "SELECT count(*) n FROM permission_audit WHERE actor_uid='migration:0013-dictionary'",
        )
        .get()!.n,
      2,
    );
    const audits = db.prepare('SELECT * FROM permission_audit ORDER BY revision').all();
    const revisions = db.prepare('SELECT id,permissions_revision FROM users ORDER BY id').all();
    db.exec(bootstrap);
    assert.deepEqual(db.prepare('SELECT * FROM permission_audit ORDER BY revision').all(), audits);
    assert.deepEqual(
      db.prepare('SELECT id,permissions_revision FROM users ORDER BY id').all(),
      revisions,
    );
    db.exec(`DELETE FROM user_permissions WHERE user_uid='existing-admin-a' AND permission='dictionary:approve';
      DELETE FROM user_permissions WHERE user_uid='existing-admin-a' AND permission='dictionary:view';
      UPDATE users SET permissions_revision='later-edit' WHERE firebase_uid='existing-admin-a';`);
    db.exec(bootstrap);
    assert.deepEqual(grants('existing-admin-a'), before.get('existing-admin-a'));
    assert.equal(revision('existing-admin-a'), 'later-edit');
    assert.deepEqual(db.prepare('SELECT * FROM permission_audit ORDER BY revision').all(), audits);
    add('future-installation', []);
    add('future-admin', legacy);
    assert.deepEqual(grants('future-installation'), ['chat:view']);
    assert.deepEqual(grants('future-admin'), ['chat:view', ...legacy].sort());
    db.exec(
      "UPDATE users SET state='active',firebase_uid='accepted-invitation' WHERE invited_email='pending@example.test'",
    );
    for (const grant of legacy)
      db.prepare('INSERT INTO user_permissions VALUES(?,?)').run('accepted-invitation', grant);
    assert.deepEqual(grants('accepted-invitation'), ['chat:view', ...legacy].sort());
    // Explicit selection still works after the one-time migration.
    db.exec(
      "INSERT INTO user_permissions VALUES('future-admin','dictionary:view'),('future-admin','dictionary:approve')",
    );
    assert.ok(grants('future-admin').includes('dictionary:approve'));
    assert.deepEqual(db.prepare('PRAGMA foreign_key_check').all(), []);
  } finally {
    db.close();
  }
});
