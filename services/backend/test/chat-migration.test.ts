import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';

await test('chat migration snapshots verified legacy admin policy once, preserving explicit future scopes', () => {
  const db = new DatabaseSync(':memory:');
  const directory = `${import.meta.dirname}/../migrations`;
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of readdirSync(directory)
      .filter((file) => file.endsWith('.sql') && file < '0007')
      .sort())
      db.exec(readFileSync(`${directory}/${file}`, 'utf8'));
    const adminScopes = [
      'codes:view',
      'codes:approve',
      'admin_permissions:view',
      'admin_permissions:add',
      'admin_permissions:delete',
    ];
    const add = (uid: string, scopes: string[]) => {
      db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').run(uid);
      for (const scope of scopes)
        db.prepare('INSERT INTO user_permissions VALUES (?,?)').run(uid, scope);
    };
    add('legacy-admin', adminScopes);
    add('limited-reviewer', ['codes:view']);
    add('volunteer', ['dispatch:read']);
    db.exec(readFileSync(`${directory}/0007_private_chat.sql`, 'utf8'));
    const scopes = (uid: string) =>
      db
        .prepare(
          "SELECT permission FROM user_permissions WHERE user_uid=? AND permission LIKE 'chat:%' ORDER BY permission",
        )
        .all(uid)
        .map((row) => row.permission);
    assert.deepEqual(scopes('legacy-admin'), [
      'chat:delete',
      'chat:reply',
      'chat:view',
      'chat:view_all',
    ]);
    assert.deepEqual(scopes('limited-reviewer'), ['chat:view']);
    assert.deepEqual(scopes('volunteer'), ['chat:view']);
    add('future-admin', adminScopes);
    assert.deepEqual(scopes('future-admin'), ['chat:view']);
    db.prepare(
      "DELETE FROM user_permissions WHERE user_uid='legacy-admin' AND permission='chat:reply'",
    ).run();
    assert.ok(!scopes('legacy-admin').includes('chat:reply'));
    db.prepare(
      "DELETE FROM user_permissions WHERE user_uid='future-admin' AND permission='chat:view'",
    ).run();
    db.prepare(
      "INSERT INTO users(firebase_uid) VALUES ('future-admin') ON CONFLICT DO NOTHING",
    ).run();
    assert.deepEqual(scopes('future-admin'), []);
  } finally {
    db.close();
  }
});
