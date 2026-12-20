import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import { createHash } from 'node:crypto';

await test('invite catalog upgrade preserves grants and default chat access without granting invitation authority broadly', () => {
  const db = new DatabaseSync(':memory:');
  const directory = `${import.meta.dirname}/../../../packages/db/migrations`;
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of readdirSync(directory)
      .filter((file) => file.endsWith('.sql') && file < '0011')
      .sort())
      db.exec(readFileSync(`${directory}/${file}`, 'utf8'));
    db.exec(`INSERT INTO users(firebase_uid) VALUES ('existing'),('limited');
      INSERT INTO user_permissions VALUES ('existing','admin_permissions:view'),('existing','admin_permissions:add'),
        ('existing','codes:view'),('existing','codes:approve'),('limited','dispatch:read');`);
    const before = db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission').all();
    db.exec(readFileSync(`${directory}/0011_admin_invitations.sql`, 'utf8'));
    assert.deepEqual(
      db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission').all(),
      before,
    );
    db.exec("INSERT INTO users(firebase_uid) VALUES ('future')");
    assert.deepEqual(
      db
        .prepare("SELECT permission FROM user_permissions WHERE user_uid='future'")
        .all()
        .map((r) => r.permission),
      ['chat:view'],
    );
    assert.throws(
      () => db.exec("INSERT INTO user_permissions VALUES ('future','admin_permissions:invite')"),
      /missing_permission_prerequisite/,
    );
    db.exec("INSERT INTO user_permissions VALUES ('existing','admin_permissions:invite')");
    assert.throws(
      () =>
        db.exec(
          "DELETE FROM user_permissions WHERE user_uid='existing' AND permission='admin_permissions:view'",
        ),
      /missing_permission_prerequisite/,
    );
    assert.throws(
      () =>
        db.exec(
          "UPDATE user_permissions SET permission='chat:delete' WHERE user_uid='existing' AND permission='admin_permissions:invite'",
        ),
      /replace_permission/,
    );
    assert.throws(
      () => db.exec("INSERT INTO user_permissions VALUES ('future','invented:grant')"),
      /CHECK constraint/,
    );
    assert.ok(
      db
        .prepare(
          "SELECT 1 FROM sqlite_master WHERE type='trigger' AND name='activated_dispatch_permission'",
        )
        .get(),
    );
    assert.equal(db.prepare('PRAGMA foreign_key_check').all().length, 0);
  } finally {
    db.close();
  }
});

await test('bootstrap seeds exactly the verified three, audits changes and never restores a later revocation', () => {
  const db = new DatabaseSync(':memory:');
  const directory = `${import.meta.dirname}/../../../packages/db/migrations`;
  const migration = readFileSync(`${directory}/0011_admin_invitations.sql`, 'utf8');
  // Replay only the bootstrap DML/temporary table, not the one-time schema creation.
  const seed = migration.slice(migration.indexOf('-- Exact legacy bootstrap identities'));
  const identities = [...seed.matchAll(/\('([A-Za-z0-9]{28})','00110000/g)].map((m) => m[1]!);
  assert.equal(identities.length, 3);
  // Independent read-only containment/Auth verification receipt, not an inferred role cohort.
  assert.deepEqual(
    identities.map((uid) => createHash('sha256').update(uid).digest('hex')),
    [
      '20699e81c377b72f9816cb141f7d0bb76fe9d88af19253fdb08eee91da0feb53',
      'dbeeba0409f0665ff05d8864416e602e8ce8af42c1bdb25450387641797fc55e',
      '2724d2dea25036dda7c2eefd1dd73e66b5ff032e7c3893ed62380e7de2c57033',
    ],
  );
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of readdirSync(directory)
      .filter((file) => file.endsWith('.sql') && file < '0011')
      .sort())
      db.exec(readFileSync(`${directory}/${file}`, 'utf8'));
    const add = (uid: string) => {
      db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').run(uid);
      db.prepare("INSERT INTO user_permissions VALUES (?,'admin_permissions:view')").run(uid);
      db.prepare("INSERT INTO user_permissions VALUES (?,'admin_permissions:add')").run(uid);
      db.prepare("INSERT INTO user_permissions VALUES (?,'dispatch:read')").run(uid);
    };
    for (const uid of [...identities, 'other-existing-admin']) add(uid);
    const before = db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission').all();
    db.exec(migration);
    assert.deepEqual(
      db
        .prepare(
          "SELECT user_uid FROM user_permissions WHERE permission='admin_permissions:invite' ORDER BY user_uid",
        )
        .all()
        .map((r) => r.user_uid),
      identities.toSorted(),
    );
    assert.deepEqual(
      db
        .prepare(
          "SELECT * FROM user_permissions WHERE permission<>'admin_permissions:invite' ORDER BY user_uid,permission",
        )
        .all(),
      before,
    );
    const audits = db
      .prepare("SELECT * FROM permission_audit WHERE actor_uid='migration:0011-admin-invite'")
      .all();
    assert.equal(audits.length, 3);
    for (const audit of audits) {
      const previous = JSON.parse(audit.previous_permissions as string) as string[];
      const after = JSON.parse(audit.permissions as string) as string[];
      assert.deepEqual(after.toSorted(), [...previous, 'admin_permissions:invite'].toSorted());
    }
    add('future-admin');
    db.exec(seed);
    assert.equal(db.prepare('SELECT count(*) AS count FROM permission_audit').get()!.count, 3);
    db.prepare(
      "DELETE FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:invite'",
    ).run(identities[0]!);
    db.prepare("UPDATE users SET permissions_revision='later-edit' WHERE firebase_uid=?").run(
      identities[0]!,
    );
    db.exec(seed);
    assert.equal(
      db
        .prepare(
          "SELECT 1 FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:invite'",
        )
        .get(identities[0]!),
      undefined,
    );
    assert.equal(
      db.prepare('SELECT permissions_revision FROM users WHERE firebase_uid=?').get(identities[0]!)!
        .permissions_revision,
      'later-edit',
    );
    assert.equal(
      db
        .prepare(
          "SELECT 1 FROM user_permissions WHERE user_uid='future-admin' AND permission='admin_permissions:invite'",
        )
        .get(),
      undefined,
    );
  } finally {
    db.close();
  }
});
