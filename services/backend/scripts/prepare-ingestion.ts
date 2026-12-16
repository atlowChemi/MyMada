import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdir, readFile, readdir, realpath, writeFile } from 'node:fs/promises';
import { isAbsolute, relative, resolve } from 'node:path';
import { DatabaseSync, type SQLInputValue } from 'node:sqlite';
import { parseArgs } from 'node:util';
import { permissions, type Permission } from '../src/access.ts';

type RecordMap = Record<string, Record<string, unknown>>;
type Statement = { sql: string; params: SQLInputValue[] };

function records(input: unknown): RecordMap {
  assert.ok(input && typeof input === 'object' && !Array.isArray(input), 'Expected keyed records');
  for (const value of Object.values(input)) {
    assert.ok(value && typeof value === 'object' && !Array.isArray(value), 'Invalid source record');
  }
  return input as RecordMap;
}

function string(value: unknown): string {
  assert.equal(typeof value, 'string', 'Expected source text');
  return value as string;
}

// Stable JSON preserves every field/value, independent of Firebase object-key order.
function canonical(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`;
  if (value && typeof value === 'object') {
    return `{${Object.entries(value)
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([key, item]) => `${JSON.stringify(key)}:${canonical(item)}`)
      .join(',')}}`;
  }
  return JSON.stringify(value);
}

function timestamp(value: unknown, now: number): number | null {
  if (value === undefined || value === null) return null;
  assert.ok(
    typeof value === 'number' || (typeof value === 'string' && /^\d+$/.test(value)),
    'Invalid legacy timestamp',
  );
  const numeric = Number(value);
  const milliseconds = numeric < 100_000_000_000 ? numeric * 1000 : numeric;
  assert.ok(
    Number.isSafeInteger(milliseconds) && milliseconds >= 0 && milliseconds <= now,
    'Invalid legacy timestamp',
  );
  return milliseconds;
}

export function prepareIngestion(
  usersInput: unknown,
  codesInput: unknown,
  authInput: unknown,
  project: string,
  selectedScopes: Permission[],
  now = Date.now(),
) {
  assert.ok(
    Array.isArray(selectedScopes) &&
      selectedScopes.length > 0 &&
      selectedScopes.every((scope) => permissions.includes(scope)) &&
      new Set(selectedScopes).size === selectedScopes.length,
    'Select explicit valid administrator scopes',
  );
  const users = records(usersInput);
  const codes = records(codesInput);
  assert.equal(Object.keys(users).length, 3, 'Expected exactly the three approved administrators');
  assert.ok(Object.keys(codes).length > 0, 'Refusing an empty code export');
  const auth = authInput as {
    project: string;
    verifiedAt: string;
    users: { localId: string; email: string; disabled: boolean }[];
  };
  assert.equal(auth.project, project, 'Auth snapshot project mismatch');
  const verifiedAt = Date.parse(auth.verifiedAt);
  assert.ok(
    verifiedAt <= now && now - verifiedAt < 24 * 60 * 60 * 1000,
    'Refresh the Auth verification snapshot',
  );
  assert.ok(Array.isArray(auth.users), 'Missing Auth verification records');
  const admins = Object.entries(users).map(([uid, record]) => {
    assert.ok(
      uid.length > 0 && uid.length <= 128 && record.isAdmin === true,
      'Invalid administrator',
    );
    const matches = auth.users.filter((user) => user.localId === uid);
    assert.equal(matches.length, 1, 'Administrator UID must match exactly one Auth account');
    const email = string(record.email).trim();
    const name = `${string(record.firstName).trim()} ${string(record.familyName).trim()}`.trim();
    assert.ok(
      name.length > 0 &&
        name.length <= 200 &&
        email.length <= 254 &&
        /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email),
      'Invalid administrator profile',
    );
    assert.equal(matches[0]!.disabled, false, 'Disabled administrator');
    assert.equal(
      matches[0]!.email.toLowerCase(),
      email.toLowerCase(),
      'Administrator email mismatch',
    );
    return { uid, name, email };
  });
  const legacy = Object.entries(codes).map(([key, record]) => {
    assert.ok(key.length > 0 && key.length <= 121, 'Invalid legacy key');
    return {
      id: `legacy:${key}`,
      key,
      name: string(record.name),
      email: string(record.email),
      reason: string(record.reason),
      createdAt: timestamp(record.time, now),
      original: canonical(record),
    };
  });
  const adminStatements: Statement[] = [];
  for (const admin of admins) {
    // Bootstrap never overwrites an existing profile; preflight/reconciliation
    // must reject conflicting destination data before production execution.
    adminStatements.push({
      sql: 'INSERT INTO users(firebase_uid,name,email) VALUES (?,?,?) ON CONFLICT(firebase_uid) DO NOTHING',
      params: [admin.uid, admin.name, admin.email],
    });
    for (const permission of [...selectedScopes].sort(
      (a, b) => Number(!a.endsWith(':view')) - Number(!b.endsWith(':view')),
    )) {
      adminStatements.push({
        sql: `INSERT INTO user_permissions(user_uid,permission)
          SELECT ?,? WHERE EXISTS (SELECT 1 FROM users WHERE firebase_uid=? AND name=? AND email=?)
          ON CONFLICT(user_uid,permission) DO NOTHING`,
        params: [admin.uid, permission, admin.uid, admin.name, admin.email],
      });
    }
  }
  const codeStatements: Statement[] = legacy.map((row) => ({
    sql: `INSERT INTO access_requests
      (id,name,email,reason,status,created_at,legacy_key,legacy_record,imported_at)
      VALUES (?,?,?,?,'rejected',?,?,?,?)
      ON CONFLICT(legacy_key) DO UPDATE SET legacy_record=excluded.legacy_record
      WHERE access_requests.id IS NOT excluded.id
        OR access_requests.name IS NOT excluded.name OR access_requests.email IS NOT excluded.email
        OR access_requests.reason IS NOT excluded.reason OR access_requests.created_at IS NOT excluded.created_at
        OR access_requests.legacy_record IS NOT excluded.legacy_record`,
    params: [row.id, row.name, row.email, row.reason, row.createdAt, row.key, row.original, now],
  }));
  return { admins, legacy, adminStatements, codeStatements, selectedScopes };
}

export function reconcile(db: DatabaseSync, plan: ReturnType<typeof prepareIngestion>) {
  for (const admin of plan.admins) {
    const user = db.prepare('SELECT name,email FROM users WHERE firebase_uid=?').get(admin.uid);
    assert.ok(
      user && user.name === admin.name && user.email === admin.email,
      'Admin profile mismatch',
    );
    const actual = db
      .prepare('SELECT permission FROM user_permissions WHERE user_uid=? ORDER BY permission')
      .all(admin.uid);
    assert.deepEqual(
      actual.map((row) => row.permission),
      [...new Set(['chat:view', ...plan.selectedScopes])].sort(),
      'Admin grants mismatch',
    );
  }
  for (const row of plan.legacy) {
    const actual = db.prepare('SELECT * FROM access_requests WHERE legacy_key=?').get(row.key);
    assert.ok(
      actual &&
        actual.id === row.id &&
        actual.name === row.name &&
        actual.email === row.email &&
        actual.reason === row.reason &&
        actual.created_at === row.createdAt &&
        actual.status === 'rejected' &&
        actual.installation_uid === null &&
        actual.legacy_record === row.original &&
        actual.activated_at === null,
      'Legacy row mismatch',
    );
    assert.equal(
      db.prepare('SELECT count(*) AS n FROM activation_credentials WHERE request_id=?').get(row.id)
        ?.n,
      0,
    );
    assert.equal(
      db.prepare('SELECT count(*) AS n FROM activation_emails WHERE request_id=?').get(row.id)?.n,
      0,
    );
  }
}

export function applyLocal(db: DatabaseSync, statements: Statement[]) {
  db.exec('BEGIN');
  try {
    for (const statement of statements) db.prepare(statement.sql).run(...statement.params);
    db.exec('COMMIT');
  } catch (error) {
    db.exec('ROLLBACK');
    throw error;
  }
}

if (import.meta.main) {
  try {
    const { values } = parseArgs({
      options: {
        users: { type: 'string' },
        codes: { type: 'string' },
        auth: { type: 'string' },
        project: { type: 'string' },
        out: { type: 'string' },
        'admin-scopes': { type: 'string' },
      },
    });
    assert.ok(
      values.users &&
        values.codes &&
        values.auth &&
        values.project &&
        values.out &&
        values['admin-scopes'],
      'Required: --users --codes --auth --project --admin-scopes (comma-separated) --out (private directory outside the repository)',
    );
    assert.ok(isAbsolute(values.out), 'Output directory must be absolute');
    await mkdir(values.out, { recursive: true, mode: 0o700 });
    const output = await realpath(values.out);
    const root = await realpath(resolve(import.meta.dirname, '../../..'));
    assert.ok(
      relative(root, output).startsWith('../'),
      'Keep ingestion data outside the repository',
    );
    const sources = await Promise.all(
      [values.users, values.codes, values.auth].map((file) => readFile(file, 'utf8')),
    );
    const plan = prepareIngestion(
      JSON.parse(sources[0]!),
      JSON.parse(sources[1]!),
      JSON.parse(sources[2]!),
      values.project,
      values['admin-scopes'].split(',') as Permission[],
    );
    const db = new DatabaseSync(':memory:');
    try {
      db.exec('PRAGMA foreign_keys=ON');
      for (const name of (await readdir(resolve(import.meta.dirname, '../migrations')))
        .filter((name) => name.endsWith('.sql'))
        .sort()) {
        db.exec(await readFile(resolve(import.meta.dirname, '../migrations', name), 'utf8'));
      }
      const statements = [...plan.adminStatements, ...plan.codeStatements];
      applyLocal(db, statements);
      reconcile(db, plan);
      const before = db.prepare('SELECT total_changes() AS n').get()!.n;
      applyLocal(db, statements);
      reconcile(db, plan);
      assert.equal(
        db.prepare('SELECT total_changes() AS n').get()!.n,
        before,
        'Rerun was not a no-op',
      );
      assert.equal(
        db.prepare('SELECT count(*) AS n FROM access_requests').get()!.n,
        plan.legacy.length,
      );
      assert.equal(db.prepare('SELECT count(*) AS n FROM user_devices').get()!.n, 0);
    } finally {
      db.close();
    }
    const sha256 = (text: string) => createHash('sha256').update(text).digest('hex');
    const contents = JSON.stringify(plan, null, 2);
    const summary = {
      preparedAt: new Date().toISOString(),
      project: values.project,
      admins: plan.admins.length,
      grants: plan.admins.length * plan.selectedScopes.length,
      legacyCodes: plan.legacy.length,
      missingTimestamps: plan.legacy.filter((row) => row.createdAt === null).length,
      sourceSha256: {
        users: sha256(sources[0]!),
        codes: sha256(sources[1]!),
        auth: sha256(sources[2]!),
      },
      planSha256: sha256(contents),
      localApplyAndNoOpRerun: true,
      productionWrites: false,
      deviceTokensImported: 0,
    };
    await writeFile(resolve(output, 'plan.json'), contents, { mode: 0o600, flag: 'wx' });
    await writeFile(resolve(output, 'summary.json'), JSON.stringify(summary, null, 2), {
      mode: 0o600,
      flag: 'wx',
    });
    console.log(JSON.stringify(summary, null, 2));
  } catch (error) {
    // SQL errors/assertions may contain personal data; only print the failure category.
    console.error(
      `Ingestion preparation failed (${error instanceof Error ? error.name : 'error'}). No production writes.`,
    );
    process.exitCode = 1;
  }
}
