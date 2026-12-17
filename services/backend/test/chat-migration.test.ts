import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import { prepareChatIngestion } from '../scripts/prepare-chat-ingestion.ts';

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

await test('sender migration preserves history, receipts, constraints and triggers; unexpected senders roll back', () => {
  const db = new DatabaseSync(':memory:');
  const directory = `${import.meta.dirname}/../migrations`;
  const migration = readFileSync(`${directory}/0008_chat_sender_kinds.sql`, 'utf8');
  const input = {
    retained: {
      a: { sender: 'retained', msg: 'installation', time: 123 },
      b: { sender: 'admin', msg: 'historical admin' },
      c: { sender: 'admin', msg: 'deleted history', time: 456 },
      d: { sender: 'admin', msg: 'purged history', time: 789 },
    },
  };
  const plan = prepareChatIngestion(input, 1000);
  const apply = () => {
    for (const { sql, params } of plan.statements) db.prepare(sql).run(...params);
  };
  const messages = () =>
    db
      .prepare('SELECT * FROM chat_messages ORDER BY id')
      .all()
      .map((row) => ({ ...row }));
  const schemaObjects = () =>
    db
      .prepare(
        "SELECT type,name,sql FROM sqlite_master WHERE tbl_name='chat_messages' AND type IN ('index','trigger') ORDER BY name",
      )
      .all();
  const migrate = () => {
    db.exec('BEGIN');
    try {
      db.exec(migration);
      db.exec('COMMIT');
    } catch (error) {
      db.exec('ROLLBACK');
      throw error;
    }
  };
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of readdirSync(directory)
      .filter((file) => file.endsWith('.sql') && file < '0008')
      .sort())
      db.exec(readFileSync(`${directory}/${file}`, 'utf8'));
    // Reproduce the deployed 0007 importer, including its immutable hash encoding.
    for (const { sql, params } of plan.statements) {
      const old = [...params];
      if (sql.startsWith('INSERT INTO chat_messages') && old[3] === 'admin')
        old[3] = 'legacy_unknown';
      db.prepare(sql).run(...old);
      if (sql.startsWith('INSERT INTO chat_messages')) {
        const hash = createHash('sha256')
          .update(JSON.stringify(old.slice(0, -1)))
          .digest('hex');
        const receipt = plan.statements.find(
          (s) => s.sql.startsWith('INSERT INTO chat_import_records') && s.params[0] === old[0],
        )!;
        assert.equal(receipt.params[1], hash);
      }
    }
    db.exec(`
      UPDATE chat_messages SET deleted_at=999,deleted_by='actual-admin' WHERE legacy_key='c';
      DELETE FROM chat_messages WHERE legacy_key='d';
      INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at)
        SELECT 'existing-reply',id,'authenticated reply','admin','actual-admin',1000 FROM chat_rooms;
      INSERT INTO chat_messages(id,room_id,text,sender_kind,legacy_key,legacy_sender)
        SELECT 'unexpected',id,'do not lose','legacy_unknown','unexpected','other' FROM chat_rooms;
    `);
    const beforeFailure = messages();
    const objects = schemaObjects();
    const outbox = db.prepare('SELECT * FROM chat_sync_outbox').all();
    assert.throws(migrate, /CHECK constraint failed/);
    assert.deepEqual(messages(), beforeFailure);
    assert.deepEqual(schemaObjects(), objects);
    assert.deepEqual(db.prepare('SELECT * FROM chat_sync_outbox').all(), outbox);
    assert.equal(
      db.prepare("SELECT name FROM sqlite_master WHERE name='chat_messages_next'").get(),
      undefined,
    );
    db.exec("UPDATE chat_messages SET legacy_sender=NULL WHERE id='unexpected'");
    assert.throws(migrate, /CHECK constraint failed/);
    db.exec("DELETE FROM chat_messages WHERE id='unexpected'");
    const before = messages();
    const receipts = db.prepare('SELECT * FROM chat_import_records ORDER BY id').all();
    db.exec('DELETE FROM chat_sync_outbox');
    migrate();
    assert.deepEqual(
      messages(),
      before.map((row) => ({
        ...row,
        sender_kind: row.sender_kind === 'legacy_unknown' ? 'admin' : row.sender_kind,
      })),
    );
    assert.deepEqual(schemaObjects(), objects);
    assert.deepEqual(db.prepare('SELECT * FROM chat_import_records ORDER BY id').all(), receipts);
    assert.deepEqual(
      db
        .prepare('SELECT row_id FROM chat_sync_outbox ORDER BY row_id')
        .all()
        .map((row) => row.row_id),
      before.filter((row) => row.sender_kind === 'legacy_unknown').map((row) => row.id),
    );
    assert.equal(db.prepare('SELECT count(*) n FROM chat_notifications').get()!.n, 0);
    const migrated = messages();
    apply();
    assert.deepEqual(
      messages(),
      migrated,
      'reimport neither changes history nor resurrects purged rows',
    );
    const room = String(before[0]!.room_id);
    const insert = db.prepare(
      'INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at) VALUES(?,?,?,?,?,?)',
    );
    assert.throws(() => insert.run('bad-kind', room, 'x', 'legacy_unknown', 'uid', 1), /CHECK/);
    assert.throws(() => insert.run('missing-uid', room, 'x', 'admin', null, 1), /CHECK/);
    assert.throws(() => insert.run('missing-time', room, 'x', 'admin', 'uid', null), /CHECK/);
    assert.throws(() => insert.run('bad-room', 'absent', 'x', 'admin', 'uid', 1), /FOREIGN KEY/);
    assert.throws(
      () => db.exec("UPDATE chat_messages SET deleted_by=NULL WHERE legacy_key='c'"),
      /CHECK/,
    );
    db.exec("INSERT INTO users(firebase_uid) VALUES('owner')");
    db.prepare('UPDATE chat_rooms SET owner_uid=? WHERE id=?').run('owner', room);
    db.prepare('INSERT INTO user_devices VALUES(?,?,?,?)').run(
      'owner',
      crypto.randomUUID(),
      'private-token',
      1,
    );
    db.exec('DELETE FROM chat_sync_outbox');
    insert.run('new-reply', room, 'new reply', 'admin', 'actual-admin', 1001);
    db.exec("UPDATE chat_messages SET text='updated' WHERE id='new-reply'");
    db.exec("DELETE FROM chat_messages WHERE id='new-reply'");
    assert.equal(db.prepare('SELECT count(*) n FROM chat_sync_outbox').get()!.n, 3);
    assert.equal(
      db.prepare("SELECT count(*) n FROM chat_notifications WHERE message_id='new-reply'").get()!.n,
      1,
    );
    assert.deepEqual(db.prepare('PRAGMA foreign_key_check').all(), []);
  } finally {
    db.close();
  }
});
