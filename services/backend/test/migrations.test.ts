import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { cp, mkdir, mkdtemp, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { promisify } from 'node:util';
import { DatabaseSync } from 'node:sqlite';
import { migrationFiles, migrationStatements } from '@mymada/db/migrations';
import { schema as syncSchema } from '../src/schema.ts';

const exec = promisify(execFile);
const root = join(import.meta.dirname, '../../../packages/db');

await test('checked-in migration numbers are unique', async () => {
  const files = (await readdir(join(root, 'migrations'))).filter((file) => file.endsWith('.sql'));
  const numbers = files.map((file) => {
    assert.match(file, /^\d{4}_.+\.sql$/);
    return Number(file.slice(0, 4));
  });
  assert.equal(
    new Set(numbers).size,
    numbers.length,
    `Duplicate migration numbers: ${files.join(', ')}`,
  );
  const generated = (await readdir(join(root, 'reylo/migrations'))).filter(
    (name) => name !== 'init.sql',
  );
  for (const name of generated) assert.match(name, /^\d{14}_[a-z0-9_]+\.sql$/);
  assert.equal(new Set(generated.map((name) => name.slice(0, 14))).size, generated.length);
  assert.deepEqual(
    migrationFiles().map((file) => file.split('/').at(-1)),
    [...files.sort(), ...generated.sort()],
  );
  const lock = await readFile(join(root, 'reylo/reylo.lock'), 'utf8');
  assert.deepEqual(
    [...lock.matchAll(/^  - name: (.+)$/gm)].map((match) => match[1]),
    ['init.sql', ...generated.sort()],
    'Reylo lock order must match cf filename order',
  );
});

await test('chat activity backfills without sync events and follows visible messages across rooms', async () => {
  const db = new DatabaseSync(':memory:');
  try {
    const files = migrationFiles();
    const index = files.findIndex((file) => file.endsWith('_chat_activation_pages.sql'));
    assert.ok(index > 0);
    for (const file of files.slice(0, index)) db.exec(await readFile(file, 'utf8'));
    db.exec(`INSERT INTO chat_rooms(id,created_at,last_sent_at,legacy_hash)
      VALUES ('a',1,90,'a'),('b',2,NULL,'b');
      INSERT INTO chat_messages(id,room_id,text,sender_kind,sent_at,legacy_key)
      VALUES ('old','a','x','installation',10,'old'),('new','a','x','installation',20,'new'),
        ('hidden','a','x','installation',30,'hidden'),('undated','b','x','installation',NULL,'undated');
      UPDATE chat_messages SET deleted_at=40,deleted_by='admin' WHERE id='hidden';
      DELETE FROM chat_sync_outbox;`);
    db.exec(await readFile(files[index], 'utf8'));
    const activity = () =>
      db
        .prepare(
          'SELECT coalesce(visible_sent_at,last_sent_at,created_at) AS t FROM chat_rooms ORDER BY id',
        )
        .all()
        .map((row) => row.t);
    assert.deepEqual(activity(), [20, 2]);
    assert.equal(db.prepare('SELECT count(*) n FROM chat_sync_outbox').get()!.n, 0);
    db.exec("UPDATE chat_messages SET room_id='b' WHERE id='new'");
    assert.deepEqual(activity(), [10, 20]);
    db.exec("UPDATE chat_messages SET deleted_at=50,deleted_by='admin' WHERE id='new'");
    assert.deepEqual(activity(), [10, 2]);
    db.exec("DELETE FROM chat_messages WHERE id='old'");
    assert.deepEqual(activity(), [90, 2]);
    assert.equal(db.prepare('SELECT count(*) n FROM chat_sync_outbox').get()!.n, 3);
  } finally {
    db.close();
  }
});

await test('directory cache backfills admins and follows grant changes and rollback', async () => {
  const db = new DatabaseSync(':memory:');
  try {
    const files = migrationFiles();
    const index = files.findIndex((file) => file.endsWith('/20261221203635_admin_directory.sql'));
    assert.ok(index > 0);
    for (const file of files.slice(0, index)) db.exec(await readFile(file, 'utf8'));
    db.exec(`INSERT INTO users(firebase_uid) VALUES ('admin'),('volunteer');
      INSERT INTO user_permissions VALUES ('admin','codes:view'),('volunteer','dispatch:read');`);
    db.exec(await readFile(files[index], 'utf8'));
    const cached = (uid: string) =>
      db.prepare('SELECT directory_permissions FROM users WHERE firebase_uid=?').get(uid)!
        .directory_permissions;
    assert.equal(cached('volunteer'), null);
    assert.equal(cached('admin'), '["chat:view","codes:view"]');
    db.exec("INSERT INTO user_permissions VALUES ('admin','dispatch:read')");
    assert.equal(cached('admin'), '["chat:view","codes:view","dispatch:read"]');
    db.exec(
      "BEGIN; DELETE FROM user_permissions WHERE user_uid='admin' AND permission='codes:view'",
    );
    assert.equal(cached('admin'), null);
    db.exec('ROLLBACK');
    assert.equal(cached('admin'), '["chat:view","codes:view","dispatch:read"]');
    db.exec("DELETE FROM user_permissions WHERE user_uid='admin' AND permission='codes:view'");
    assert.equal(cached('admin'), null);
  } finally {
    db.close();
  }
});

await test('Vitals grants only existing five-scope admins and respects later revocation', async () => {
  const db = new DatabaseSync(':memory:');
  const scopes = [
    'codes:view',
    'codes:approve',
    'admin_permissions:view',
    'admin_permissions:add',
    'admin_permissions:delete',
  ];
  const add = (uid: string, grants: string[]) => {
    db.prepare("INSERT INTO users(firebase_uid,permissions_revision) VALUES(?,'before')").run(uid);
    for (const grant of grants)
      db.prepare('INSERT INTO user_permissions VALUES(?,?)').run(uid, grant);
  };
  try {
    const files = migrationFiles();
    const index = files.findIndex((file) => file.endsWith('/20261220112815_vitals.sql'));
    assert.ok(index > 0);
    for (const file of files.slice(0, index)) db.exec(await readFile(file, 'utf8'));
    add('admin', [...scopes, 'dispatch:read']);
    add('partial', scopes.slice(0, -1));
    add('ordinary', []);
    const sql = await readFile(files[index], 'utf8');
    db.exec(sql);
    const publishers = db.prepare(
      "SELECT user_uid FROM user_permissions WHERE permission='vitals:write'",
    );
    assert.deepEqual(
      publishers.all().map((row) => row.user_uid),
      ['admin'],
    );
    const audit = db
      .prepare(`SELECT previous_permissions,permissions FROM permission_audit
      JOIN users ON target_uid=firebase_uid AND revision=permissions_revision
      WHERE actor_uid='migration:20261220112815-vitals' AND target_uid='admin'`)
      .get()!;
    const before = ['chat:view', 'dispatch:read', ...scopes];
    assert.deepEqual(JSON.parse(String(audit.previous_permissions)).sort(), before.toSorted());
    assert.deepEqual(
      JSON.parse(String(audit.permissions)).sort(),
      [...before, 'vitals:write'].sort(),
    );
    assert.equal(
      db.prepare("SELECT COUNT(*) AS n FROM users WHERE permissions_revision='before'").get()!.n,
      2,
    );
    db.exec("DELETE FROM user_permissions WHERE user_uid='admin' AND permission='vitals:write'");
    db.exec(sql.slice(sql.indexOf('CREATE TABLE vitals_admin_bootstrap')));
    add('future', scopes);
    assert.deepEqual(publishers.all(), []);
  } finally {
    db.close();
  }
});

await test('Reylo baseline and generated migrations preserve D1 history and rows', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'mymada-migrations-'));
  const migrations = join(directory, 'migrations');
  const generated = join(directory, 'reylo/migrations');
  const id = '00000000-0000-4000-8000-000000000297';
  const reylo = (...args: string[]) =>
    exec(join(root, 'node_modules/.bin/reylo'), args, {
      cwd: directory,
      timeout: 30_000,
      // Only the disposable fixture uses dev; CI's real check remains read-only.
      env: { ...process.env, CI: 'false' },
    });
  const run = (dir = migrations) =>
    exec(
      'pnpm',
      [
        'exec',
        'cf',
        'd1',
        'migrations',
        'apply',
        id,
        '--local',
        '--persist-to',
        join(directory, 'state'),
        '--dir',
        dir,
        ...(dir === generated ? ['--pattern', `${generated}/[0-9]*.sql`] : []),
      ],
      { cwd: join(import.meta.dirname, '..'), timeout: 30_000 },
    );
  const query = async (sql: string) => {
    const batches: { results: { columns: string[]; rows: unknown[][] } }[] = JSON.parse(
      (
        await exec(
          'pnpm',
          [
            'exec',
            'cf',
            'd1',
            'raw',
            id,
            '--local',
            '--persist-to',
            join(directory, 'state'),
            '--body',
            JSON.stringify({ batch: [{ sql }] }),
          ],
          { cwd: join(import.meta.dirname, '..'), timeout: 30_000 },
        )
      ).stdout,
    );
    return batches.flatMap(({ results }) =>
      results.rows.map((row) =>
        Object.fromEntries(results.columns.map((name, i) => [name, row[i]])),
      ),
    );
  };
  try {
    await cp(join(root, 'migrations'), migrations, { recursive: true });
    await cp(join(root, 'reylo/migrations'), generated, { recursive: true });
    await cp(join(root, '.reylo.yaml'), join(directory, '.reylo.yaml'));
    await writeFile(join(directory, 'package.json'), '{"private":true}');

    // Verify the frozen schema baseline against every original migration,
    // including their triggers, without inferring equivalence from an empty diff.
    const baseline = await readFile(join(generated, 'init.sql'), 'utf8');
    await mkdir(join(directory, 'reylo/schema'));
    const baselineSchema = join(directory, 'reylo/schema/baseline.sql');
    await writeFile(baselineSchema, baseline);
    for (const file of await readdir(generated)) {
      if (file !== 'init.sql') await rm(join(generated, file));
    }
    const db = new DatabaseSync(join(directory, 'reylo/development.sqlite'));
    try {
      db.exec('PRAGMA foreign_keys=ON');
      for (const file of (await readdir(migrations)).sort()) {
        db.exec(await readFile(join(migrations, file), 'utf8'));
      }
      // Exclusions must leave Syncular's state intact.
      db.exec(`INSERT INTO users(firebase_uid) VALUES ('existing-device-owner');
        INSERT INTO user_devices VALUES ('existing-device-owner','00000000-0000-4000-8000-000000000123','existing-token',1)`);
      db.exec("CREATE TABLE sync_probe(id TEXT); INSERT INTO sync_probe VALUES('keep')");
      for (const table of syncSchema.tables) {
        db.exec(`CREATE TABLE "${table.name}" (id TEXT)`);
      }
    } finally {
      db.close();
    }
    await reylo('migrate', 'history', 'push');
    await reylo('migrate', 'status');
    assert.match((await run()).stdout, /0001_access_requests\.sql/);
    assert.deepEqual(JSON.parse((await run()).stdout), []);
    assert.deepEqual(JSON.parse((await run(generated)).stdout), []);
    await cp(join(root, 'reylo/migrations'), generated, { recursive: true });
    await rm(baselineSchema);
    await cp(join(root, 'reylo/schema'), join(directory, 'reylo/schema'), { recursive: true });
    await cp(join(root, 'reylo/reylo.lock'), join(directory, 'reylo/reylo.lock'));
    await reylo('migrate', 'deploy');
    const migrated = new DatabaseSync(join(directory, 'reylo/development.sqlite'));
    try {
      assert.equal(
        migrated.prepare("SELECT app FROM user_devices WHERE fcm_token='existing-token'").get()
          ?.app,
        'mymada',
      );
    } finally {
      migrated.close();
    }
    const usersSchema = join(directory, 'reylo/schema/users.sql');
    const schema = await readFile(usersSchema, 'utf8');
    assert.ok(schema.includes('CREATE TABLE "users" ('));
    await writeFile(
      usersSchema,
      schema.replace(
        'CREATE TABLE "users" (',
        'CREATE TABLE "users" (\n  reylo_probe TEXT,\n  reylo_second TEXT,',
      ),
    );
    await reylo('migrate', 'new', 'nullable_probe');
    // A schema change must fail check until its migration is locked.
    await assert.rejects(reylo('migrate', 'deploy', '--dry-run'));
    await reylo('migrate', 'dev');
    await reylo('migrate', 'deploy', '--dry-run');
    const statements = [...migrationStatements(migrationFiles(directory))];
    assert.ok(statements.some((sql) => /add column reylo_probe/i.test(sql)));
    assert.ok(statements.some((sql) => /add column reylo_second/i.test(sql)));

    await query("INSERT INTO users(firebase_uid,name) VALUES('migration-owner','Preserved')");
    assert.match((await run(generated)).stdout, /nullable_probe\.sql/);
    assert.deepEqual(JSON.parse((await run(generated)).stdout), []);
    const results = JSON.stringify(
      await query("SELECT name,reylo_probe FROM users WHERE firebase_uid='migration-owner'"),
    );
    assert.match(results, /Preserved/);
    assert.match(results, /"reylo_probe":null/);
    const history = JSON.stringify(await query('SELECT name FROM d1_migrations ORDER BY id'));
    assert.doesNotMatch(history, /init\.sql/);
    assert.match(history, /0012_pending_users\.sql/);
    assert.match(history, /nullable_probe\.sql/);
    // Historical seed data and trigger effects must survive the new migration.
    assert.match(
      JSON.stringify(await query('SELECT revision FROM admin_request_generation WHERE id=1')),
      /"revision":/,
    );
    assert.match(
      JSON.stringify(
        await query("SELECT permission FROM user_permissions WHERE user_uid='migration-owner'"),
      ),
      /chat:view/,
    );

    // A fresh D1 install follows the same sequence as the already-upgraded one.
    await rm(join(directory, 'state'), { recursive: true, force: true });
    await run();
    await run(generated);
    await query("INSERT INTO users(firebase_uid,reylo_probe) VALUES('fresh-owner','works')");
    assert.match(
      JSON.stringify(await query("SELECT reylo_probe FROM users WHERE firebase_uid='fresh-owner'")),
      /works/,
    );

    // A later migration failing must fail deployment, roll back its earlier SQL,
    // and remain pending rather than being marked as successfully applied.
    const candidate = join(migrations, '9999_failure_probe.sql');
    await writeFile(candidate, 'CREATE TABLE migration_probe (id INTEGER); INVALID SQL;');
    await assert.rejects(run());
    await writeFile(candidate, 'CREATE TABLE migration_probe (id INTEGER);');
    assert.match((await run()).stdout, /9999_failure_probe\.sql/);
    assert.deepEqual(JSON.parse((await run()).stdout), []);
    const checked = new DatabaseSync(join(directory, 'reylo/development.sqlite'), {
      readOnly: true,
    });
    try {
      assert.equal(checked.prepare('SELECT id FROM sync_probe').get()!.id, 'keep');
      for (const [queryName, index] of [
        ['chat-notifications/due', 'chat_notifications_due'],
        ['delivery/due-jobs', 'invitation_email_retry'],
        ['delivery/due-jobs', 'activation_email_retry'],
        ['delivery/due-jobs', 'activation_notifications_due'],
        ['delivery/expire-invitations', 'invitation_retry_expiry'],
        ['delivery/expire-activations', 'activation_email_expiry'],
        ['admin-chats/list-rooms', 'chat_rooms_activity'],
        ['admin-chats/unread', 'chat_rooms_unread'],
        ['admin-chats/messages', 'chat_messages_history'],
        ['chat/messages', 'chat_messages_history'],
        ['admin-codes/list-authority', 'access_requests_next_expiry'],
        ['admin-codes/list-requests', 'access_requests_status_history'],
        ['admin-codes/list-requests', 'access_requests_admin_history'],
      ] as const) {
        const sql = await readFile(join(root, 'src/queries', `${queryName}.sql`), 'utf8');
        const plan = checked
          .prepare(`EXPLAIN QUERY PLAN ${sql.replaceAll('::nullable(text)', '')}`)
          .all();
        assert.ok(
          plan.some(
            ({ detail }) => String(detail).startsWith('SEARCH ') && String(detail).includes(index),
          ),
          queryName,
        );
      }
      // Reylo only sees foreign-key checks exercised by the standalone queries.
      const keys = checked
        .prepare(
          `SELECT m.name AS child, fk."from" AS column_name
           FROM sqlite_schema m, pragma_foreign_key_list(m.name) fk WHERE m.type='table'`,
        )
        .all();
      assert.ok(keys.length > 0);
      for (const { child, column_name } of keys) {
        assert.ok(typeof child === 'string' && typeof column_name === 'string');
        const plan = checked
          .prepare(`EXPLAIN QUERY PLAN SELECT 1 FROM "${child}" WHERE "${column_name}"=?`)
          .get(null);
        assert.match(String(plan?.detail), /^SEARCH /, `Missing index on ${child}.${column_name}`);
      }
    } finally {
      checked.close();
    }
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
});
