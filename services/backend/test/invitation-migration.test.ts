import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';

await test('invite catalog upgrade preserves grants and default chat access without granting invitation authority broadly', () => {
  const db = new DatabaseSync(':memory:');
  const directory = `${import.meta.dirname}/../migrations`;
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of readdirSync(directory)
      .filter((file) => file.endsWith('.sql') && file < '0012')
      .sort())
      db.exec(readFileSync(`${directory}/${file}`, 'utf8'));
    db.exec(`INSERT INTO users(firebase_uid) VALUES ('existing'),('limited');
      INSERT INTO user_permissions VALUES ('existing','admin_permissions:view'),('existing','admin_permissions:add'),
        ('existing','codes:view'),('existing','codes:approve'),('limited','dispatch:read');`);
    const before = db.prepare('SELECT * FROM user_permissions ORDER BY user_uid,permission').all();
    db.exec(readFileSync(`${directory}/0012_admin_invite_permission.sql`, 'utf8'));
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
