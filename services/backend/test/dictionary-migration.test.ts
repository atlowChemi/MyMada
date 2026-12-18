import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';

await test('dictionary migration preserves identity/grant triggers and requires explicit moderation grants', () => {
  const db = new DatabaseSync(':memory:');
  const directory = `${import.meta.dirname}/../migrations`;
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of readdirSync(directory)
      .filter((file) => file.endsWith('.sql') && file < '0013')
      .sort())
      db.exec(readFileSync(`${directory}/${file}`, 'utf8'));
    db.exec(`INSERT INTO users(firebase_uid) VALUES('admin');
      INSERT INTO user_permissions VALUES('admin','codes:view'),('admin','codes:approve');
      INSERT INTO users(state,invited_email) VALUES('pending','pending@example.test');`);
    const grants = db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission').all();
    db.exec(readFileSync(`${directory}/0013_dictionary.sql`, 'utf8'));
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
