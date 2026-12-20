import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import { Miniflare } from 'miniflare';
import { emailMessage } from '@mymada/delivery/activation';

await test('email expiry separates language labels and isolates the timestamp after Hebrew', () => {
  const message = JSON.parse(
    emailMessage(
      'https://activation.example.test/activate',
      'test-request',
      'test@example.test',
      Date.UTC(2026, 11, 15, 22, 36, 17, 236),
      '0012',
      'test-token',
    ),
  );
  assert.ok(message.text.includes('בתוקף עד:\n\u20662026-12-15 22:36:17.236 UTC\u2069\n'));
  assert.ok(message.text.includes('\nExpires: 2026-12-15 22:36:17.236 UTC\n'));
});

const migration = readFileSync(
  `${import.meta.dirname}/../../../packages/db/migrations/0001_access_requests.sql`,
  'utf8',
);
const ttl = 72 * 60 * 60 * 1000;

await test('activation SQL lifecycle', { concurrency: true }, async (t) => {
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
  const arr: Promise<void>[] = [];
  arr[arr.length] = t.test(
    'pending and unexpired approved requests block duplicate submissions',
    () => {
      submit('duplicate-request', 'duplicate-user');
      assert.throws(() => submit('duplicate-retry', 'duplicate-user'), /active_request_exists/);
      submit('other-request', 'other-user');
      approve('duplicate-request');
      assert.throws(() => submit('duplicate-retry', 'duplicate-user'), /active_request_exists/);
    },
  );
  arr[arr.length] = t.test(
    'rejection permits reapplication and cannot be overwritten by another review',
    () => {
      submit('rejected-request', 'rejected-user');
      assert.equal(reject('rejected-request').changes, 1);
      assert.equal(approve('rejected-request').changes, 0);
      submit('rejected-retry', 'rejected-user');
      assert.equal(status('rejected-request'), 'rejected');
      assert.equal(status('rejected-retry'), 'pending');
      assert.equal(
        db
          .prepare(
            "SELECT count(*) AS n FROM access_requests WHERE installation_uid='rejected-user'",
          )
          .get()?.n,
        2,
      );
    },
  );
  arr[arr.length] = t.test(
    'credentials require approval and approval fixes ownership and expiry',
    () => {
      submit('immutable-request', 'immutable-user');
      assert.throws(() => credentials('immutable-request'), /approved/);
      assert.equal(approve('immutable-request').changes, 1);
      credentials('immutable-request', 'a');
      assert.throws(
        () => db.exec("UPDATE access_requests SET status='expired' WHERE id='immutable-request'"),
        /invalid_request_transition/,
      );
      assert.throws(
        () =>
          db
            .prepare(
              "UPDATE access_requests SET activated_at=?, expires_at=expires_at+1 WHERE id='immutable-request'",
            )
            .run(now),
        /immutable/,
      );
      assert.throws(
        () =>
          db
            .prepare(
              "UPDATE access_requests SET installation_uid='mallory', activated_at=? WHERE id='immutable-request'",
            )
            .run(now),
        /immutable/,
      );
    },
  );
  arr[arr.length] = t.test(
    'rollback restores approval after a companion write fails during activation',
    () => {
      submit('rollback-request', 'rollback-user');
      approve('rollback-request');
      credentials('rollback-request', 'c');
      db.exec('BEGIN');
      try {
        activate('rollback-request');
        assert.throws(() => credentials('rollback-request', 'c'), /approved|UNIQUE/);
      } finally {
        db.exec('ROLLBACK');
      }
      assert.equal(status('rollback-request'), 'approved');
      assert.equal(
        db.prepare("SELECT activated_at FROM access_requests WHERE id='rollback-request'").get()
          ?.activated_at,
        null,
      );
      assert.equal(
        db
          .prepare(
            "SELECT consumed_at FROM activation_credentials WHERE request_id='rollback-request'",
          )
          .get()?.consumed_at,
        null,
      );
    },
  );
  arr[arr.length] = t.test(
    'activation and credential consumption commit once and reject replay',
    () => {
      submit('replay-request', 'replay-user');
      approve('replay-request');
      credentials('replay-request', 'd');
      db.exec('BEGIN');
      try {
        assert.equal(activate('replay-request').changes, 1);
        db.prepare(
          "UPDATE activation_credentials SET consumed_at=? WHERE request_id='replay-request' AND consumed_at IS NULL",
        ).run(now);
        db.exec('COMMIT');
      } catch (error) {
        db.exec('ROLLBACK');
        throw error;
      }
      assert.equal(activate('replay-request').changes, 0);
      assert.equal(
        db.prepare("SELECT activated_at FROM access_requests WHERE id='replay-request'").get()
          ?.activated_at,
        now,
      );
      assert.equal(
        db
          .prepare(
            "SELECT consumed_at FROM activation_credentials WHERE request_id='replay-request'",
          )
          .get()?.consumed_at,
        now,
      );
      assert.throws(
        () =>
          db
            .prepare(
              "UPDATE activation_credentials SET consumed_at=? WHERE request_id='replay-request'",
            )
            .run(now),
        /invalid_credential/,
      );
    },
  );
  arr[arr.length] = t.test(
    'activation is permanent even after the original credential expiry',
    () => {
      submit('permanent-request', 'permanent-user');
      approve('permanent-request');
      activate('permanent-request');
      assert.throws(
        () => db.exec("UPDATE access_requests SET status='rejected' WHERE id='permanent-request'"),
        /invalid_request_transition/,
      );
      assert.throws(
        () => db.exec("UPDATE access_requests SET activated_at=NULL WHERE id='permanent-request'"),
        /invalid_request_transition/,
      );
      assert.throws(() => submit('after-activation', 'permanent-user'), /active_request_exists/);
      // Sub-tests use synchronous SQLite calls; restore the clock before yielding.
      try {
        clock = now + ttl + 1;
        assert.throws(() => submit('still-activated', 'permanent-user'), /active_request_exists/);
      } finally {
        clock = now;
      }
    },
  );
  arr[arr.length] = t.test(
    'expired approvals permit reapplication without rewriting history',
    () => {
      submit('old', 'expired-user', now - ttl - 10000);
      approve('old', now - ttl - 10000);
      assert.throws(
        () =>
          db.prepare("UPDATE access_requests SET activated_at=? WHERE id='old'").run(now - 20000),
        /request_expired/,
      );
      submit('retry', 'expired-user');
      assert.equal(status('old'), 'approved');
      assert.equal(status('retry'), 'pending');
      assert.equal(
        db
          .prepare(
            "SELECT count(*) AS n FROM access_requests WHERE installation_uid='expired-user'",
          )
          .get()?.n,
        2,
      );
      assert.throws(
        () => db.exec("UPDATE access_requests SET status='pending' WHERE id='old'"),
        /invalid_request_transition/,
      );
    },
  );
  arr[arr.length] = t.test(
    'expiry permits reapplication exactly at 72 hours, not one millisecond earlier',
    () => {
      submit('boundary', 'boundary-user', now - ttl);
      approve('boundary', now - ttl);
      assert.throws(() => activate('boundary'), /request_expired/);
      submit('boundary-retry', 'boundary-user');
      submit('not-yet', 'not-yet-user', now - ttl + 1);
      approve('not-yet', now - ttl + 1);
      assert.throws(() => submit('too-early', 'not-yet-user'), /active_request_exists/);
    },
  );
  await Promise.all(arr);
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
