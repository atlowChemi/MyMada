import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test, type TestContext } from 'node:test';
import { Miniflare } from 'miniflare';

const migration = readFileSync(
  `${import.meta.dirname}/../migrations/0001_access_requests.sql`,
  'utf8',
);
const ttl = 72 * 60 * 60 * 1000;

function activationDatabase(t: TestContext) {
  const db = new DatabaseSync(':memory:');
  t.after(() => db.close());
  db.exec('PRAGMA foreign_keys = ON');
  db.exec(migration);
  const now = Math.floor(Date.now() / 1000) * 1000;
  let clock = now;
  // Freeze the SQL clock to exercise the exact expiry boundary without sleeping.
  db.function('unixepoch', (_mode: unknown) => clock / 1000);
  const submit = (id: string, uid: string, created = now) =>
    db
      .prepare(`INSERT INTO access_requests
        (id, installation_uid, name, email, reason, status, created_at)
        VALUES (?, ?, 'Example', 'example@example.test', 'Volunteer', 'pending', ?)`)
      .run(id, uid, created);
  const approve = (id: string, issued = now) =>
    db
      .prepare(`UPDATE access_requests SET status = 'approved', reviewed_by = 'admin',
        reviewed_at = ?, issued_at = ?, expires_at = ?
        WHERE id = ? AND status = 'pending'`)
      .run(issued, issued, issued + ttl, id);
  const reject = (id: string) =>
    db
      .prepare(`UPDATE access_requests SET status = 'rejected', reviewed_by = 'admin',
        reviewed_at = ? WHERE id = ? AND status = 'pending'`)
      .run(now, id);
  const status = (id: string) =>
    db.prepare('SELECT status FROM access_requests WHERE id = ?').get(id)?.status;
  const credentials = (id: string, value = 'a') =>
    db
      .prepare(
        'INSERT INTO activation_credentials(request_id, code_verifier, link_verifier) VALUES (?, ?, ?)',
      )
      .run(id, 'b'.repeat(64), value.repeat(64));

  const activate = (id: string) =>
    db
      .prepare(
        "UPDATE access_requests SET activated_at=? WHERE id=? AND status='approved' AND activated_at IS NULL",
      )
      .run(now, id);
  return {
    db,
    now,
    submit,
    approve,
    reject,
    status,
    credentials,
    activate,
    setClock: (value: number) => {
      clock = value;
    },
  };
}

await test('activation SQL lifecycle', { concurrency: true }, async (t) => {
  await Promise.all([
    t.test('pending and unexpired approved requests block duplicate submissions', (t) => {
      const { submit, approve } = activationDatabase(t);
      submit('one', 'alice');
      assert.throws(() => submit('duplicate', 'alice'), /active_request_exists/);
      submit('other', 'bob');
      approve('one');
      assert.throws(() => submit('duplicate', 'alice'), /active_request_exists/);
    }),
    t.test('rejection permits reapplication and cannot be overwritten by another review', (t) => {
      const { db, submit, reject, approve, status } = activationDatabase(t);
      submit('one', 'alice');
      assert.equal(reject('one').changes, 1);
      assert.equal(approve('one').changes, 0);
      submit('two', 'alice');
      assert.equal(status('one'), 'rejected');
      assert.equal(status('two'), 'pending');
      assert.equal(db.prepare('SELECT count(*) AS n FROM access_requests').get()?.n, 2);
    }),
    t.test('credentials require approval and approval fixes ownership and expiry', (t) => {
      const { db, now, submit, approve, credentials } = activationDatabase(t);
      submit('one', 'alice');
      assert.throws(() => credentials('one'), /approved/);
      assert.equal(approve('one').changes, 1);
      credentials('one');
      assert.throws(
        () => db.exec("UPDATE access_requests SET status='expired' WHERE id='one'"),
        /invalid_request_transition/,
      );
      assert.throws(
        () =>
          db
            .prepare(
              "UPDATE access_requests SET activated_at=?, expires_at=expires_at+1 WHERE id='one'",
            )
            .run(now),
        /immutable/,
      );
      assert.throws(
        () =>
          db
            .prepare(
              "UPDATE access_requests SET installation_uid='mallory', activated_at=? WHERE id='one'",
            )
            .run(now),
        /immutable/,
      );
    }),
    t.test('rollback restores approval after a companion write fails during activation', (t) => {
      const { db, submit, approve, credentials, activate, status } = activationDatabase(t);
      submit('one', 'alice');
      approve('one');
      credentials('one');
      db.exec('BEGIN');
      activate('one');
      assert.throws(() => credentials('one'), /approved|UNIQUE/);
      db.exec('ROLLBACK');
      assert.equal(status('one'), 'approved');
      assert.equal(
        db.prepare("SELECT activated_at FROM access_requests WHERE id='one'").get()?.activated_at,
        null,
      );
      assert.equal(
        db.prepare("SELECT consumed_at FROM activation_credentials WHERE request_id='one'").get()
          ?.consumed_at,
        null,
      );
    }),
    t.test('activation and credential consumption commit once and reject replay', (t) => {
      const { db, now, submit, approve, credentials, activate } = activationDatabase(t);
      submit('one', 'alice');
      approve('one');
      credentials('one');
      db.exec('BEGIN');
      assert.equal(activate('one').changes, 1);
      db.prepare(
        "UPDATE activation_credentials SET consumed_at=? WHERE request_id='one' AND consumed_at IS NULL",
      ).run(now);
      db.exec('COMMIT');
      assert.equal(activate('one').changes, 0);
      assert.equal(
        db.prepare("SELECT activated_at FROM access_requests WHERE id='one'").get()?.activated_at,
        now,
      );
      assert.equal(
        db.prepare("SELECT consumed_at FROM activation_credentials WHERE request_id='one'").get()
          ?.consumed_at,
        now,
      );
      assert.throws(
        () =>
          db
            .prepare("UPDATE activation_credentials SET consumed_at=? WHERE request_id='one'")
            .run(now),
        /invalid_credential/,
      );
    }),
    t.test('activation is permanent even after the original credential expiry', (t) => {
      const { db, now, submit, approve, activate, setClock } = activationDatabase(t);
      submit('one', 'alice');
      approve('one');
      activate('one');
      assert.throws(
        () => db.exec("UPDATE access_requests SET status='rejected' WHERE id='one'"),
        /invalid_request_transition/,
      );
      assert.throws(
        () => db.exec("UPDATE access_requests SET activated_at=NULL WHERE id='one'"),
        /invalid_request_transition/,
      );
      assert.throws(() => submit('after-activation', 'alice'), /active_request_exists/);
      setClock(now + ttl + 1);
      assert.throws(() => submit('still-activated', 'alice'), /active_request_exists/);
    }),
    t.test('expired approvals permit reapplication without rewriting history', (t) => {
      const { db, now, submit, approve, status } = activationDatabase(t);
      submit('old', 'alice', now - ttl - 10000);
      approve('old', now - ttl - 10000);
      assert.throws(
        () =>
          db.prepare("UPDATE access_requests SET activated_at=? WHERE id='old'").run(now - 20000),
        /request_expired/,
      );
      submit('retry', 'alice');
      assert.equal(status('old'), 'approved');
      assert.equal(status('retry'), 'pending');
      assert.equal(db.prepare('SELECT count(*) AS n FROM access_requests').get()?.n, 2);
      assert.throws(
        () => db.exec("UPDATE access_requests SET status='pending' WHERE id='old'"),
        /invalid_request_transition/,
      );
    }),
    t.test('expiry permits reapplication exactly at 72 hours, not one millisecond earlier', (t) => {
      const { now, submit, approve, activate } = activationDatabase(t);
      submit('boundary', 'alice', now - ttl);
      approve('boundary', now - ttl);
      assert.throws(() => activate('boundary'), /request_expired/);
      submit('boundary-retry', 'alice');
      submit('not-yet', 'bob', now - ttl + 1);
      approve('not-yet', now - ttl + 1);
      assert.throws(() => submit('too-early', 'bob'), /active_request_exists/);
    }),
  ]);
});

await test('D1 accepts the migration and rolls back conflicting batched requests', async () => {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'activation-schema-test',
          compatibilityDate: '2026-12-08',
          env: { DB: { type: 'd1', name: 'activation-test' } },
          manifest: {
            mainModule: 'index.js',
            modules: {
              'index.js': {
                type: 'esm',
                contents: 'export default { fetch() { return new Response("ok"); } };',
              },
            },
          },
        },
      },
    ],
  });
  try {
    const db = await mf.getD1Database('DB');
    // Each blank-line-delimited migration block is one complete SQL statement,
    // including trigger bodies. Do not split at their internal semicolons.
    for (const statement of migration
      .replace(/^--.*$/gm, '')
      .trim()
      .split(/\n\s*\n/)) {
      await db.prepare(statement).run();
    }
    const insert = (id: string) =>
      db
        .prepare(`INSERT INTO access_requests
      (id,installation_uid,name,email,reason,status,created_at)
      VALUES (?, 'same-installation', 'Test', 'a@example.test', 'Test', 'pending', ?)`)
        .bind(id, Date.now());
    await assert.rejects(db.batch([insert('first'), insert('second')]), /active_request_exists/);
    assert.equal(await db.prepare('SELECT count(*) FROM access_requests').first('count(*)'), 0);
    const results = await Promise.allSettled([insert('first').run(), insert('second').run()]);
    assert.equal(results.filter((result) => result.status === 'fulfilled').length, 1);
    assert.equal(results.filter((result) => result.status === 'rejected').length, 1);
    const winner = await db.prepare('SELECT id FROM access_requests').first<string>('id');
    await assert.rejects(
      db.prepare('UPDATE access_requests SET activated_at=0 WHERE id=?').bind(winner).run(),
      /invalid_request_transition/,
    );
  } finally {
    await mf.dispose();
  }
});

await test('legacy rows are rejected, unowned, lossless and keyed for idempotent import', () => {
  const db = new DatabaseSync(':memory:');
  try {
    db.exec(migration);
    const insert = db.prepare(`INSERT INTO access_requests
      (id,name,email,reason,status,legacy_key,legacy_record,imported_at)
      VALUES (?, '', '', '', ?, ?, ?, ?) ON CONFLICT(legacy_key) DO NOTHING`);
    const original = JSON.stringify({ allowed: true, used: true, Pnum: '', time: undefined });
    assert.equal(
      insert.run('legacy-1', 'rejected', 'original-key', original, Date.now()).changes,
      1,
    );
    assert.equal(
      insert.run('legacy-2', 'rejected', 'original-key', original, Date.now()).changes,
      0,
    );
    const row = db.prepare('SELECT * FROM access_requests').get();
    assert.equal(row?.legacy_record, original);
    assert.equal(row?.created_at, null);
    assert.equal(row?.installation_uid, null);
    assert.throws(
      () => insert.run('legacy-3', 'approved', 'other-key', original, Date.now()),
      /CHECK/,
    );
    assert.throws(
      () => insert.run('legacy-4', 'rejected', 'bad-key', 'invalid json', Date.now()),
      /CHECK/,
    );
    assert.throws(
      () => db.exec("UPDATE access_requests SET status='pending' WHERE id='legacy-1'"),
      /invalid_request_transition/,
    );
  } finally {
    db.close();
  }
});
