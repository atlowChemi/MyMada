import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import { Miniflare } from 'miniflare';

const migration = readFileSync(
  `${import.meta.dirname}/../migrations/0001_access_requests.sql`,
  'utf8',
);
const ttl = 72 * 60 * 60 * 1000;

await test('activation SQL enforces history, atomic decisions, fixed expiry and permanent activation', () => {
  const db = new DatabaseSync(':memory:');
  try {
    db.exec('PRAGMA foreign_keys = ON');
    db.exec(migration);
    const now = Date.now();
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

    submit('one', 'alice');
    assert.throws(() => submit('duplicate', 'alice'), /UNIQUE/);
    submit('other', 'bob');
    assert.throws(() => credentials('one'), /approved/);
    assert.equal(reject('one').changes, 1);
    assert.equal(approve('one').changes, 0); // A competing reviewer cannot change the decision.
    submit('two', 'alice');
    assert.equal(approve('two').changes, 1);
    credentials('two');
    assert.throws(() => submit('three', 'alice'), /UNIQUE/);
    assert.throws(
      () => db.prepare("UPDATE access_requests SET status='expired' WHERE id='two'").run(),
      /not_expired/,
    );
    assert.throws(
      () =>
        db
          .prepare(
            "UPDATE access_requests SET status='activated', activated_at=?, expires_at=expires_at+1 WHERE id='two'",
          )
          .run(now),
      /immutable/,
    );
    assert.throws(
      () =>
        db
          .prepare(
            "UPDATE access_requests SET installation_uid='mallory', status='activated', activated_at=? WHERE id='two'",
          )
          .run(now),
      /immutable/,
    );

    // A failed transaction rolls back both the state transition and its companion writes.
    db.exec('BEGIN');
    db.prepare(
      "UPDATE access_requests SET status='activated', activated_at=? WHERE id='two' AND status='approved'",
    ).run(now);
    assert.throws(() => credentials('two'), /approved|UNIQUE/);
    db.exec('ROLLBACK');
    assert.equal(status('two'), 'approved');
    db.exec('BEGIN');
    db.prepare(
      "UPDATE access_requests SET status='activated', activated_at=? WHERE id='two' AND status='approved'",
    ).run(now);
    db.prepare(
      "UPDATE activation_credentials SET consumed_at=? WHERE request_id='two' AND consumed_at IS NULL",
    ).run(now);
    db.exec('COMMIT');
    assert.equal(
      db
        .prepare(
          "UPDATE access_requests SET status='activated', activated_at=? WHERE id='two' AND status='approved'",
        )
        .run(now).changes,
      0,
    );
    assert.throws(
      () =>
        db
          .prepare("UPDATE activation_credentials SET consumed_at=? WHERE request_id='two'")
          .run(now),
      /invalid_credential/,
    );
    assert.throws(
      () => db.exec("UPDATE access_requests SET status='rejected' WHERE id='two'"),
      /invalid_request_transition/,
    );
    assert.throws(() => submit('after-activation', 'alice'), /UNIQUE/);

    submit('old', 'carol', now - ttl - 10000);
    approve('old', now - ttl - 10000);
    assert.throws(
      () =>
        db
          .prepare("UPDATE access_requests SET status='activated', activated_at=? WHERE id='old'")
          .run(now - 20000),
      /request_expired/,
    );
    db.exec('BEGIN');
    db.exec("UPDATE access_requests SET status='expired' WHERE id='old' AND status='approved'");
    submit('retry', 'carol');
    db.exec('COMMIT');
    assert.equal(status('old'), 'expired');
    assert.equal(status('retry'), 'pending');
    assert.equal(
      db.prepare("SELECT count(*) AS n FROM access_requests WHERE installation_uid='carol'").get()
        ?.n,
      2,
    );
    assert.throws(
      () => db.exec("UPDATE access_requests SET status='pending' WHERE id='old'"),
      /invalid_request_transition/,
    );
  } finally {
    db.close();
  }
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
    await assert.rejects(db.batch([insert('first'), insert('second')]), /UNIQUE/);
    assert.equal(await db.prepare('SELECT count(*) FROM access_requests').first('count(*)'), 0);
    await insert('first').run();
    await assert.rejects(insert('second').run(), /UNIQUE/);
    await assert.rejects(
      db.prepare("UPDATE access_requests SET status='activated' WHERE id='first'").run(),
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
