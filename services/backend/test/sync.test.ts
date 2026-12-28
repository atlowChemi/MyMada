import assert from 'node:assert/strict';
import { activationKeys, decrypt } from '@mymada/common/activation';
import { test } from 'node:test';
import { readFile, readdir } from 'node:fs/promises';
import { Miniflare, Response as MiniflareResponse, type WorkerOptions } from 'miniflare';
import { exportSPKI, exportPKCS8, generateKeyPair, jwtVerify, SignJWT } from 'jose';
import {
  decodeMessage,
  encodeMessage,
  encodeSparseRow,
  PROTOCOL_WIRE_VERSION,
  type RequestFrame,
} from '@syncular/core';
import { compileSchema, D1ServerStorage } from '@syncular/server';
import { schema } from '../src/schema.ts';
import { schemaReady } from '../src/sync-maintenance.ts';
import { scheduledSync } from '../src/sync-schedule.ts';
import { revision as chatRevision } from '@mymada/db/admin-chats';
import { revision as requestRevision } from '@mymada/db/admin-codes';
import { adminChatPartition } from '../src/admin/chat-sync.ts';
import { adminRequestPartition } from '../src/admin/request-sync.ts';
import { testAccessApi } from './access.ts';
import { inlineRows, pullFrames } from './sync-wire.ts';
import { testInvitations } from './invitations.ts';
import { testUsers } from './users.ts';
import { testDispatch } from './dispatch.ts';
import { testDelivery } from './delivery.ts';
import { testAccessSync } from './access-sync.ts';
import { testChat } from './chat.ts';
import { testDictionary } from './dictionary.ts';
import { testVitals } from './vitals.ts';
import { testAdminRequests } from './admin-requests.ts';
import { testAdminChats } from './admin-chats.ts';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { migrationStatements } from '@mymada/db/migrations';

await test('built Worker identity isolation', { concurrency: true }, async (t) => {
  const { publicKey, privateKey } = await generateKeyPair('RS256', { extractable: true });
  const pem = await exportSPKI(publicKey);
  const serviceAccount = JSON.stringify({
    project_id: 'test-project',
    client_email: 'test@test-project.iam.gserviceaccount.com',
    private_key: await exportPKCS8(privateKey),
  });
  const disabled = new Set<string>();
  const revoked = new Map<string, number>();
  let accountStatus = 200;
  const worker: WorkerOptions['config'] = JSON.parse(
    await readFile('.cloudflare/output/v1/workers/default/worker.config.json', 'utf8'),
  );
  const emails = new Set<string>();
  const invitations = new Set<string>();
  const chatPushes = new Set<string>();
  const mf = new Miniflare({
    workers: [
      {
        config: {
          ...worker,
          env: {
            ...worker.env,
            FIREBASE_PROJECT_ID: { type: 'text', value: 'test-project' },
            FIREBASE_SERVICE_ACCOUNT: { type: 'text', value: serviceAccount },
            ACTIVATION_KEY: {
              type: 'text',
              value: btoa(String.fromCharCode(...new Uint8Array(32).fill(7))),
            },
            ADMIN_INVITATION_LINK_URL: { type: 'text', value: 'https://backend/admin-invite' },
          },
          manifest: {
            mainModule: 'index.js',
            modules: Object.fromEntries(
              await Promise.all(
                (
                  await readdir('.cloudflare/output/v1/workers/default/bundle', {
                    recursive: true,
                  })
                )
                  .filter((file) => file.endsWith('.js'))
                  .map(async (file) => [
                    file,
                    {
                      type: 'esm' as const,
                      contents: await readFile(
                        `.cloudflare/output/v1/workers/default/bundle/${file}`,
                        'utf8',
                      ),
                    },
                  ]),
              ),
            ),
          },
        },
        dev: {
          outboundService: {
            type: 'fetcher',
            handler: async (request) => {
              if (
                request.url ===
                'https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com'
              ) {
                return MiniflareResponse.json(
                  { 'test-key': pem },
                  { headers: { 'cache-control': 'public, max-age=3600' } },
                );
              }
              if (request.url === 'https://oauth2.googleapis.com/token') {
                return MiniflareResponse.json({
                  access_token: 'test-access',
                  expires_in: 3600,
                  token_type: 'Bearer',
                });
              }
              assert.equal(
                request.url,
                'https://identitytoolkit.googleapis.com/v1/projects/test-project/accounts:lookup',
              );
              assert.equal(request.headers.get('authorization'), 'Bearer test-access');
              const { localId } = (await request.json()) as { localId: string[] };
              const uid = localId[0]!;
              return MiniflareResponse.json(
                {
                  users: [
                    {
                      localId: uid,
                      validSince: String(revoked.get(uid) ?? 0),
                      disabled: disabled.has(uid),
                      ...(uid === 'mobile-owner'
                        ? {}
                        : { email: `${uid}@example.test`, emailVerified: true }),
                    },
                  ],
                },
                { status: accountStatus },
              );
            },
          },
        },
      },
      {
        config: {
          name: 'notification-recorder',
          compatibilityDate: '2026-12-08',
          triggers: [
            { type: 'queue', name: 'mymada-notifications-development', maxBatchTimeout: 0 },
          ],
          manifest: {
            mainModule: 'index.js',
            modules: {
              'index.js': {
                type: 'esm',
                contents: `export default {
              async queue(batch) {
                await fetch('https://recorder.invalid', {method:'POST', body:JSON.stringify(batch.messages.map(m=>m.body))});
              }
            }`,
              },
            },
          },
        },
        dev: {
          outboundService: {
            type: 'fetcher',
            handler: async (request) => {
              for (const job of (await request.json()) as import('@mymada/notification-types').Notification[]) {
                if (job.event === 'activation') {
                  assert.deepEqual(job, {
                    type: 'email',
                    event: 'activation',
                    requestId: job.requestId,
                  });
                  emails.add(job.requestId);
                } else if (job.event === 'invitation') {
                  assert.deepEqual(job, {
                    type: 'email',
                    event: 'invitation',
                    invitationId: job.invitationId,
                  });
                  invitations.add(job.invitationId);
                } else if (job.event === 'chat_message') {
                  assert.deepEqual(job, {
                    type: 'fcm',
                    event: 'chat_message',
                    messageId: job.messageId,
                    installationId: job.installationId,
                  });
                  chatPushes.add(job.messageId);
                }
              }
              return new MiniflareResponse(null);
            },
          },
        },
      },
    ],
  });
  try {
    const db = await mf.getD1Database('DB');
    for (const statement of migrationStatements()) {
      await db.prepare(statement).run();
    }
    await t.test(
      'App Link association trusts only the supplied Play signer and installed package',
      async () => {
        const response = await mf.dispatchFetch('https://backend/.well-known/assetlinks.json');
        assert.equal(response.status, 200);
        assert.match(response.headers.get('content-type') ?? '', /application\/json/);
        assert.deepEqual(await response.json(), [
          {
            relation: ['delegate_permission/common.handle_all_urls'],
            target: {
              namespace: 'android_app',
              package_name: 'atlow.chemi.mymada',
              sha256_cert_fingerprints: [
                '59:41:A1:B4:66:6C:2E:94:83:B2:2E:16:E7:25:3A:56:AA:61:55:0E:E8:DC:83:BF:0C:92:14:DE:5F:A8:06:02',
              ],
            },
          },
        ]);
      },
    );
    const storage = new D1ServerStorage(db);
    const compiled = compileSchema(schema);
    assert.equal((await storage.migrateSchema(compiled, { maxStatements: 1000 })).complete, true);
    assert.equal((await storage.migrateSchema(compiled)).complete, true);
    await t.test('cold opens reconcile server indexes without scanning key columns', async () => {
      const withIndex = (column: string) => ({
        ...schema,
        tables: schema.tables.map((table) =>
          table.name === 'private_notes'
            ? { ...table, serverIndexes: [{ name: 'notes_lookup', columns: [column] }] }
            : table,
        ),
      });
      const names = async () =>
        (await db.prepare('PRAGMA index_list("private_notes")').all<{ name: string }>()).results
          .map((row) => row.name)
          .sort();
      await db.prepare('CREATE INDEX external_notes ON private_notes(text)').run();
      try {
        const original = await names();
        const open = async (target: typeof schema) => {
          assert.ok(await schemaReady({ storage: new D1ServerStorage(db), schema: target }));
          return names();
        };
        const added = await open(withIndex('owner_id'));
        assert.equal(added.length, original.length + 1);
        assert.deepEqual(await open(withIndex('owner_id')), added);
        const changed = await open(withIndex('text'));
        assert.equal(changed.length, added.length);
        assert.notDeepEqual(changed, added);
        assert.deepEqual(await open(schema), original);
      } finally {
        await db.prepare('DROP INDEX external_notes').run();
      }
    });
    await t.test(
      'cold opens still detect missing tables and repair core schema drift',
      async () => {
        const open = () => new D1ServerStorage(db).migrateSchema(compiled);
        await db.prepare('ALTER TABLE sync_blob_refs RENAME TO hidden_blob_refs').run();
        try {
          await assert.rejects(open, { code: 'sync.storage.physical_layout_mismatch' });
        } finally {
          await db.prepare('ALTER TABLE hidden_blob_refs RENAME TO sync_blob_refs').run();
        }
        await db.batch([
          db.prepare('ALTER TABLE sync_partitions DROP COLUMN delete_floor'),
          db.prepare('DROP INDEX sync_change_scopes_by_key'),
          db.prepare('CREATE INDEX sync_row_scopes_by_row ON sync_row_scopes(row_id)'),
        ]);
        const repaired = await open();
        assert.ok(repaired.complete);
        const clean = await open();
        // Add and backfill delete_floor, drop the retired index and recreate the required one.
        assert.equal(repaired.statementsExecuted, clean.statementsExecuted + 4);
        assert.ok(clean.statementsExecuted <= 50);
        await db.prepare('SELECT delete_floor FROM sync_partitions LIMIT 1').all();
        const indexes = await db
          .prepare(
            "SELECT name FROM sqlite_master WHERE name IN ('sync_change_scopes_by_key','sync_row_scopes_by_row')",
          )
          .all();
        assert.deepEqual(indexes.results, [{ name: 'sync_change_scopes_by_key' }]);
      },
    );
    await t.test('warm schema readiness uses one fenced batch without catalog scans', async () => {
      let reads = 0;
      const statements: string[] = [];
      const warm = new D1ServerStorage({
        prepare(sql: string) {
          statements.push(sql);
          return db.prepare(sql);
        },
        async batch<T>(queries: D1PreparedStatement[]) {
          const results = await db.batch<T>(queries);
          for (const result of results) reads += result.meta.rows_read;
          return results;
        },
      } as D1Database);
      assert.ok(await schemaReady({ storage: warm, schema }));
      assert.equal(reads, 0, 'cold metadata batches must not charge virtual-table reads');
      assert.ok(statements.includes('PRAGMA main.table_list'));
      assert.ok(!statements.some((sql) => /sqlite_master|sqlite_schema/i.test(sql)));
      assert.ok(!statements.some((sql) => /FROM pragma_index_list/i.test(sql)));
      assert.equal(
        statements.filter((sql) => /^PRAGMA index_list/i.test(sql)).length,
        compiled.tables.size,
      );
      statements.length = 0;
      reads = 0;
      assert.ok(await schemaReady({ storage: warm, schema }));
      assert.equal(statements.length, 1);
      assert.match(statements[0]!, /sync_schema_migration/);
      assert.ok(reads <= 5, `warm schema check read ${reads} rows`);
    });
    await t.test(
      'idle minutes skip sync hosts, pending work and missed wakes recover',
      async () => {
        const idle = { access: false, chat: false, dictionary: false };
        assert.deepEqual(await scheduledSync(db, 60_000), idle);
        await db
          .prepare(
            "INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES ('dictionary_terms','budget-test')",
          )
          .run();
        assert.deepEqual(await scheduledSync(db, 120_000), { ...idle, dictionary: true });
        await db.prepare("DELETE FROM dictionary_sync_outbox WHERE row_id='budget-test'").run();
        let scans = 0;
        const makeBinding = () =>
          ({
            prepare(sql: string) {
              if (sql === 'PRAGMA main.table_list') scans++;
              return db.prepare(sql);
            },
            batch: db.batch.bind(db),
          }) as D1Database;
        const binding = makeBinding();
        assert.deepEqual(await scheduledSync(binding, 300_000), {
          ...idle,
          access: true,
          chat: true,
        });
        assert.equal(scans, 1);
        const namespace = await mf.getDurableObjectNamespace('COORDINATOR');
        for (const [partition, path, clientId, revision] of [
          [
            adminChatPartition,
            'admin-chat-drain',
            'admin-chat-revision',
            (await chatRevision.run(db)).revision,
          ],
          [
            adminRequestPartition,
            'admin-request-drain',
            'admin-request-revision',
            (await requestRevision.run(db))!.revision,
          ],
        ] as const) {
          const response = await namespace
            .get(namespace.idFromName(partition))
            .fetch(`https://coordinator/_internal/${path}`);
          assert.equal(response.status, 204, await response.text());
          assert.equal(
            (await storage.getPushResult(partition, clientId, String(revision)))?.status,
            'applied',
          );
          if (partition === adminChatPartition)
            assert.deepEqual(await scheduledSync(binding, 300_000), { ...idle, access: true });
        }
        scans = 0;
        assert.deepEqual(await scheduledSync(binding, 600_000), idle);
        assert.equal(scans, 0);
        assert.deepEqual(await scheduledSync(makeBinding(), 600_000), idle);
        assert.equal(scans, 1, 'a distinct binding must verify its own schema');
        scans = 0;
        assert.deepEqual(
          await Promise.all([scheduledSync(binding, 600_000), scheduledSync(binding, 600_000)]),
          [idle, idle],
        );
        assert.equal(scans, 1, 'overlapping events must not share a read batch');
        await db
          .prepare(`INSERT INTO sync_reactions(partition,idempotency_key,type,version,payload,
          source_client_id,source_client_commit_id,source_commit_seq,created_at_ms,available_at_ms,
          status,attempts,max_attempts) VALUES ('dictionary-v1','probe','test',1,'{}','a','b',1,0,0,'leased',1,3)`)
          .run();
        assert.deepEqual(await scheduledSync(binding, 900_000), { ...idle, dictionary: true });
        await db.prepare("DELETE FROM sync_reactions WHERE idempotency_key='probe'").run();
        const all = { access: true, chat: true, dictionary: true };
        await db.prepare("INSERT INTO sync_schema_migration VALUES (1,'test','{}','{}')").run();
        try {
          assert.deepEqual(await scheduledSync(binding, 1_200_000), all);
        } finally {
          await db.prepare('DELETE FROM sync_schema_migration WHERE id=1').run();
        }
        scans = 0;
        assert.deepEqual(await scheduledSync(binding, 1_500_000), idle);
        assert.equal(scans, 1, 'a pending migration invalidates the cached storage');
        assert.deepEqual(await scheduledSync(db, 3_600_000), all);
      },
    );
    await storage.touchPartition('synthetic-v1', 0, 'test-epoch');
    const token = (
      sub: string,
      authTime = Math.floor(Date.now() / 1000) - 60,
      overrides: Record<string, unknown> = {},
    ) =>
      new SignJWT({
        auth_time: authTime,
        name: `Verified ${sub}`,
        email: `${sub}@example.test`,
        email_verified: true,
        firebase: { sign_in_provider: 'google.com' },
        ...overrides,
      })
        .setProtectedHeader({ alg: 'RS256', kid: 'test-key' })
        .setSubject(sub)
        .setAudience('test-project')
        .setIssuer('https://securetoken.google.com/test-project')
        .setIssuedAt()
        .setExpirationTime('1h')
        .sign(privateKey);
    const alice = await token('alice'),
      bob = await token('bob');
    const me = (bearer?: string) =>
      mf.dispatchFetch('https://backend/api/me', {
        headers: bearer ? { authorization: `Bearer ${bearer}`, 'x-syncular-actor': 'forged' } : {},
      });
    assert.equal((await me()).status, 401);
    assert.equal((await me('forged')).status, 401);
    const now = Math.floor(Date.now() / 1000);
    await t.test(
      'phone recovery keeps both devices and rejects revoked or privileged owners',
      async () => {
        const uid = 'mobile-owner';
        const original = await token(uid, now - 60, {
          firebase: { sign_in_provider: 'anonymous' },
        });
        const secret = 'a'.repeat(43);
        const device = (id: string, bearer: string, path: string, body: object) =>
          mf.dispatchFetch(`https://backend/api/devices/${id}${path}`, {
            method: 'PUT',
            headers: { authorization: `Bearer ${bearer}`, 'content-type': 'application/json' },
            body: JSON.stringify(body),
          });
        const recover = (key: string) =>
          mf.dispatchFetch('https://backend/api/recovery', {
            method: 'POST',
            headers: { authorization: `Bearer ${key}` },
          });
        const first = crypto.randomUUID(),
          second = crypto.randomUUID();
        assert.equal((await device(first, alice, '/recovery', { secret })).status, 403);
        assert.equal((await device(first, original, '/recovery', { secret })).status, 200);
        assert.equal((await recover('b'.repeat(43))).status, 403);
        const requestId = crypto.randomUUID();
        const issued = Date.now();
        await db.batch([
          db
            .prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
             VALUES (?,?,'Mobile','mobile@example.test','transfer','pending',?)`)
            .bind(requestId, uid, issued),
          db
            .prepare(`UPDATE access_requests SET status='approved',reviewed_by='admin',reviewed_at=?,
             issued_at=?,expires_at=? WHERE id=?`)
            .bind(issued, issued, issued + 259200000, requestId),
          db
            .prepare('UPDATE access_requests SET activated_at=? WHERE id=?')
            .bind(issued, requestId),
          db
            .prepare('INSERT INTO chat_rooms(id,owner_uid,name,created_at) VALUES (?,?,?,?)')
            .bind(`installation:${uid}`, uid, 'Original phone', issued),
        ]);
        const response = await recover(secret);
        assert.equal(response.status, 200);
        assert.equal(response.headers.get('cache-control'), 'no-store');
        const data = (await response.json()) as { uid: string; token: string; activated: boolean };
        assert.equal(data.uid, uid);
        assert.equal(data.activated, true);
        const { payload } = await jwtVerify(data.token, publicKey, { algorithms: ['RS256'] });
        assert.equal(payload.uid, uid);
        assert.deepEqual(payload.claims, { mymadaRecovery: true });
        const restored = await token(uid, now, {
          firebase: { sign_in_provider: 'custom' },
          mymadaRecovery: true,
        });
        for (const [id, bearer] of [
          [first, original],
          [second, restored],
        ] as const) {
          assert.equal((await device(id, bearer, '', { token: id })).status, 200);
          const room = await mf.dispatchFetch('https://backend/api/chat/room', {
            headers: { authorization: `Bearer ${bearer}` },
          });
          assert.equal(((await room.json()) as { name: string }).name, 'Original phone');
        }
        assert.equal(
          await db
            .prepare('SELECT count(*) AS n FROM user_devices WHERE user_uid=?')
            .bind(uid)
            .first('n'),
          2,
        );
        assert.equal(
          (await device(second, restored, '/recovery', { secret: 'c'.repeat(43) })).status,
          200,
        );
        await db.prepare("INSERT INTO user_permissions VALUES (?, 'codes:view')").bind(uid).run();
        assert.equal((await recover(secret)).status, 403);
        await db
          .prepare("DELETE FROM user_permissions WHERE user_uid=? AND permission='codes:view'")
          .bind(uid)
          .run();
        disabled.add(uid);
        assert.equal((await recover(secret)).status, 403);
        disabled.delete(uid);
        revoked.set(uid, now - 1);
        assert.equal((await recover(secret)).status, 403);
        revoked.delete(uid);
        await db
          .prepare('UPDATE installation_recovery SET expires_at=0 WHERE user_uid=?')
          .bind(uid)
          .run();
        assert.equal((await recover(secret)).status, 403);
        await db.prepare('DELETE FROM user_devices WHERE user_uid=?').bind(uid).run();
        await db.prepare('DELETE FROM chat_rooms WHERE owner_uid=?').bind(uid).run();
      },
    );
    const claims: Record<string, unknown> = {
      sub: 'alice',
      aud: 'test-project',
      iss: 'https://securetoken.google.com/test-project',
      iat: now,
      exp: now + 3600,
      auth_time: now,
    };
    const sign = (payload: Record<string, unknown>, signingKey = privateKey) =>
      new SignJWT(payload).setProtectedHeader({ alg: 'RS256', kid: 'test-key' }).sign(signingKey);
    for (const changes of [
      { aud: 'other' },
      { iss: 'https://attacker' },
      { exp: now - 1 },
      { sub: '*' },
      { iat: now + 60 },
      { auth_time: now + 60 },
      { auth_time: -1 },
    ])
      assert.equal((await me(await sign({ ...claims, ...changes }))).status, 401);
    for (const field of ['sub', 'exp', 'iat', 'auth_time']) {
      const missing = { ...claims };
      delete missing[field];
      assert.equal((await me(await sign(missing))).status, 401);
    }
    const foreign = await generateKeyPair('RS256');
    assert.equal((await me(await sign(claims, foreign.privateKey))).status, 401);
    for (const [bearer, uid] of [
      [alice, 'alice'],
      [bob, 'bob'],
    ]) {
      const response = await me(bearer);
      assert.equal(response.status, 200);
      assert.deepEqual(await response.json(), { uid });
    }
    assert.equal((await mf.dispatchFetch('https://backend/api/unknown')).status, 404);
    if (process.env.NATIVE_SYNC_SERIAL === 'emulator-5554') {
      const run = promisify(execFile);
      const uid = 'acceptance-owner',
        admin = 'acceptance-admin',
        id = crypto.randomUUID();
      const serial = 'emulator-5554';
      await run('adb', ['-s', serial, 'reverse', 'tcp:19090', `tcp:${(await mf.ready).port}`]);
      const phase = async (method: string, expected = 'none', link = 'none') => {
        const { stdout } = await run(
          'adb',
          [
            '-s',
            serial,
            'shell',
            'am',
            'instrument',
            '-w',
            '--no-window-animation',
            '-e',
            'class',
            `atlow.chemi.mymada.integrations.AcceptanceTest#${method}`,
            '-e',
            'bearer',
            await token(uid),
            '-e',
            'request',
            id,
            '-e',
            'expected',
            expected,
            '-e',
            'link',
            link,
            'atlow.chemi.mymada.debug.test/androidx.test.runner.AndroidJUnitRunner',
          ],
          { timeout: 90000 },
        );
        assert.match(stdout, /OK \(1 test\)/, stdout);
        console.log('Android', method, expected, 'passed');
      };
      const api = async (who: string, path: string, body?: object) =>
        mf.dispatchFetch(`https://backend/api/${path}`, {
          method: body ? 'POST' : 'GET',
          headers: {
            authorization: `Bearer ${await token(who)}`,
            'content-type': 'application/json',
          },
          ...(body ? { body: JSON.stringify(body) } : {}),
        });
      await db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(admin).run();
      for (const grant of ['codes:view', 'codes:approve', 'dictionary:view', 'dictionary:approve'])
        await db.prepare('INSERT INTO user_permissions VALUES (?,?)').bind(admin, grant).run();
      await t.test(
        'offline submission behind 112 pending events and scheduled recovery',
        async () => {
          await phase('offline');
          const backlog = () =>
            db.prepare('SELECT count(*) n FROM access_sync_outbox').first<number>('n');
          const baseline = await backlog();
          assert.ok(baseline !== null);
          console.log('existing events', baseline);
          const owners = Array.from({ length: 112 }, (_, i) => `load-${i}`);
          await db.batch(
            owners.map((owner) =>
              db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(owner),
            ),
          );
          await db.batch(
            owners.map((owner) =>
              db
                .prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
          VALUES (?,?,'Test','load@example.test','Test','pending',?)`)
                .bind(crypto.randomUUID(), owner, Date.now()),
            ),
          );
          assert.equal(await backlog(), baseline + owners.length);
          await phase('submit', 'queued');
          const count = () =>
            db
              .prepare('SELECT count(*) n FROM access_requests WHERE installation_uid=?')
              .bind(uid)
              .first('n');
          assert.equal(await count(), 1);
          const worker = await mf.getWorker();
          const hour = Math.floor(Date.now() / 3600000) * 3600000;
          console.log('initial backlog after push', await backlog());
          for (let minute = 1; minute <= 8; minute++) {
            const before = await backlog();
            if (!before) break;
            const result = await worker.scheduled({
              scheduledTime: new Date(hour + minute * 60000),
            });
            assert.equal(result.outcome, 'ok');
            await t.waitFor(async () => assert.equal(await backlog(), Math.max(0, before - 20)), {
              timeout: 15000,
            });
            console.log('simulated minute', minute, 'remaining', await backlog());
          }
          assert.equal(await backlog(), 0);
          await phase('refresh', 'pending');
          assert.equal(await count(), 1);
        },
      );
      await t.test(
        'request approval through queued email and Android link redemption',
        async () => {
          const path = `admin/codes/${id}/review`;
          assert.equal((await api(uid, path, { decision: 'approved' })).status, 403);
          assert.equal((await api(admin, path, { decision: 'approved' })).status, 200);
          await t.waitFor(() => assert.ok(emails.has(id)), { timeout: 10000 });
          await phase('refresh', 'approved');
          const encrypted = await db
            .prepare('SELECT encrypted_payload FROM activation_emails WHERE request_id=?')
            .bind(id)
            .first<string>('encrypted_payload');
          const keys = await activationKeys(
            btoa(String.fromCharCode(...new Uint8Array(32).fill(7))),
          );
          const mail = await decrypt(keys.aes, id, encrypted!);
          assert.ok(
            JSON.parse(mail.message!)
              .text.split('\n')
              .includes(`https://activation.invalid/activate#id=${id}&token=${mail.token}`),
          );
          const redeem = `requests/${id}/redeem`;
          assert.equal((await api('unrelated', redeem, { token: mail.token })).status, 404);
          await phase('redeem', 'none', mail.token);
          assert.equal((await api(uid, redeem, { token: mail.token })).status, 409);
          await phase('refresh', 'activated');
        },
      );
      await t.test(
        'Android offline dictionary replacement through admin approval to public pull',
        async () => {
          await phase('drafts');
          await phase('syncDrafts');
          const pending = async (who: string) =>
            ((await (await api(who, 'dictionary/pending')).json()) as any).suggestions;
          const own = await pending(uid);
          assert.equal(own.length, 1);
          assert.equal(own[0].definition, 'Replacement');
          assert.equal((await pending('unrelated')).length, 0);
          const terms = async () =>
            ((await (await mf.dispatchFetch('https://backend/api/dictionary/terms')).json()) as any)
              .terms;
          assert.equal((await terms()).length, 0);
          const approval = await api(admin, 'dictionary/commands', {
            id: crypto.randomUUID(),
            kind: 'approve',
            suggestion_id: own[0].id,
            suggestion_version: own[0].version,
            current_revision_id: null,
          });
          assert.equal(((await approval.json()) as any).result, 'accepted');
          await phase('published');
          assert.equal((await pending(uid)).length, 0);
          assert.deepEqual(
            (await terms()).map((r: any) => r.definition),
            ['Replacement'],
          );
        },
      );
      return;
    }
    await testAccessSync(t, mf, token);
    await testAccessApi(t, mf, token);
    await testInvitations(t, mf, token, { disabled, revoked });
    await testUsers(t, mf, token);
    await testAdminRequests(t, mf, token);
    await testAdminChats(t, mf, token);
    await testDispatch(t, mf, token);
    await testChat(t, mf, token);
    await t.test(
      'committed invitations, approvals and chat replies reach the queue without cron',
      async () => {
        const id = await db
          .prepare("SELECT message_id FROM chat_notifications WHERE owner_uid='chat-push'")
          .first<string>('message_id');
        await t.waitFor(
          () => {
            assert.ok(invitations.size);
            assert.ok(emails.has('page-001'));
            assert.ok(id && chatPushes.has(id));
          },
          { timeout: 5000 },
        );
      },
    );
    await testDictionary(t, mf, token);
    await t.test('public Vitals and atomic admin publication', () => testVitals(mf, token));
    if (process.env.NATIVE_SYNC_SERIAL)
      await t.test('native Android binding reconnects through the built Worker', async () => {
        const adb = process.env.ADB ?? 'adb';
        const serial = process.env.NATIVE_SYNC_SERIAL!;
        if (!serial.startsWith('emulator-')) throw new Error('Use an owned isolated emulator');
        const run = promisify(execFile);
        const url = await mf.ready;
        await run(adb, ['-s', serial, 'reverse', 'tcp:19090', `tcp:${url.port}`]);
        try {
          const { stdout } = await run(
            adb,
            [
              '-s',
              serial,
              'shell',
              'am',
              'instrument',
              '-w',
              '--no-window-animation',
              '-e',
              'class',
              'atlow.chemi.mymada.integrations.AccessSyncOfflineTest#nativeTransportRefreshesCredentialsAndPersistsServerHistory',
              '-e',
              'nativeSyncUrl',
              'http://127.0.0.1:19090/access',
              '-e',
              'nativeSyncBearer',
              await token('native-owner'),
              'atlow.chemi.mymada.debug.test/androidx.test.runner.AndroidJUnitRunner',
            ],
            { timeout: 120000 },
          );
          assert.match(stdout, /OK \(1 test\)/, stdout);
          assert.equal(
            (await db
              .prepare(
                "SELECT count(*) n FROM access_requests WHERE installation_uid='native-owner'",
              )
              .first<{ n: number }>())!.n,
            1,
          );
        } finally {
          await run(adb, ['-s', serial, 'reverse', '--remove', 'tcp:19090']);
        }
      });
    await t.test('activation delivery and redemption', { concurrency: true }, (t) =>
      testDelivery(t, mf, token, (id) =>
        t.waitFor(() => assert.ok(emails.has(id)), { timeout: 5000 }),
      ),
    );
    const send = async (
      bearer: string,
      clientId: string,
      frames: RequestFrame[],
      schemaVersion = schema.version,
    ) => {
      const bytes = encodeMessage({
        wireVersion: PROTOCOL_WIRE_VERSION,
        msgKind: 'request',
        frames: [
          { type: 'REQ_HEADER', clientId, schemaVersion, logEpoch: 'test-epoch' },
          ...frames,
        ],
      });
      return mf.dispatchFetch('https://backend/sync', {
        method: 'POST',
        headers: {
          authorization: `Bearer ${bearer}`,
          'content-type': 'application/vnd.syncular.sync.v2',
          'x-syncular-actor': 'bob',
          'x-syncular-partition': 'production',
          'x-syncular-context': 'Infinity',
          'x-syncular-admin-actions': '1',
        },
        body: bytes,
      });
    };
    const push = (owner: string, rowId: string, text: string): RequestFrame => ({
      type: 'PUSH_COMMIT',
      clientCommitId: crypto.randomUUID(),
      clientSeq: 0,
      operations: [
        {
          table: 'private_notes',
          rowId,
          op: 'upsert',
          payload: encodeSparseRow(schema.tables[0]!.columns, 0, [rowId, owner, text]),
        },
      ],
    });
    const frames = async (response: Awaited<ReturnType<typeof send>>) => {
      assert.equal(response.status, 200, await response.clone().text());
      const message = decodeMessage(new Uint8Array(await response.arrayBuffer()));
      assert.equal(message.msgKind, 'response');
      return message.frames;
    };
    assert.equal(
      (await send('forged', 'bad-client', [push('alice', 'bad', 'invalid')])).status,
      401,
    );
    const own = await frames(await send(alice, 'alice-1', [push('alice', 'a', 'שלום 🚑')]));
    assert.ok(own.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'applied'));
    const legacy = await frames(await send(alice, 'alice-v2', [push('alice', 'a', 'שלום 🚑')], 2));
    assert.ok(legacy.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'applied'));
    const other = await frames(await send(bob, 'bob-1', [push('bob', 'b', 'private')]));
    assert.ok(other.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'applied'));
    for (const [client, owner, id] of [
      ['forge', 'bob', 'forged'],
      ['overwrite', 'alice', 'b'],
    ]) {
      const rejected = await frames(await send(alice, client!, [push(owner!, id!, 'stolen')]));
      assert.ok(
        rejected.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'rejected'),
      );
    }
    const deleted = await frames(
      await send(alice, 'delete-other', [
        {
          type: 'PUSH_COMMIT',
          clientCommitId: 'delete-other',
          clientSeq: 0,
          operations: [{ table: 'private_notes', rowId: 'b', op: 'delete' }],
        },
      ]),
    );
    assert.ok(deleted.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'rejected'));
    const pull = (owner: string) =>
      pullFrames({ scopes: { owner_id: owner }, cursor: -1, maxSnapshotPages: 8 });
    for (const [bearer, owner, expected] of [
      [alice, 'alice', ['a', 'alice', 'שלום 🚑']],
      [bob, 'bob', ['b', 'bob', 'private']],
    ] as const) {
      const result = await frames(await send(bearer, `${owner}-reader`, pull(owner)));
      const rows = inlineRows(result).map((row) => row.values);
      assert.deepEqual(rows, [expected]);
    }
    const denied = await frames(await send(alice, 'intruder', pull('bob')));
    assert.ok(denied.some((frame) => frame.type === 'SUB_START' && frame.status === 'revoked'));
    assert.ok(
      !denied.some((frame) => ['SEGMENT_INLINE', 'SEGMENT_REF', 'COMMIT'].includes(frame.type)),
    );
    assert.equal((await send(alice, 'wildcard', pull('*'))).status, 400);
    const upgraded = await mf.dispatchFetch('https://backend/realtime?clientId=alice-reader', {
      headers: { authorization: `Bearer ${alice}`, upgrade: 'websocket' },
    });
    assert.equal(upgraded.status, 101);
    const socket = upgraded.webSocket!;
    type SocketData = string | ArrayBuffer | Uint8Array;
    const messages: SocketData[] = [];
    socket.addEventListener('message', (event) => messages.push(event.data));
    const nextMessage = (matches: (data: SocketData) => boolean) =>
      new Promise<void>((resolve, reject) => {
        const timer = setTimeout(() => {
          socket.removeEventListener('message', listener);
          reject(new Error('WebSocket event timed out'));
        }, 40_000);
        const listener = (event: { data: SocketData }) => {
          if (matches(event.data)) {
            clearTimeout(timer);
            socket.removeEventListener('message', listener);
            resolve();
          }
        };
        socket.addEventListener('message', listener);
      });
    const hello = nextMessage(
      (data) => typeof data === 'string' && JSON.parse(data).event === 'hello',
    );
    socket.accept();
    await hello;
    const delta = nextMessage(
      (data) => data instanceof ArrayBuffer && new Uint8Array(data)[0] === 0,
    );
    await frames(await send(alice, 'live-write', [push('alice', 'live', 'before revocation')]));
    await delta;
    // The idle socket must revalidate without any incoming client traffic.
    const refreshed = nextMessage(
      (data) => typeof data === 'string' && JSON.parse(data).event === 'scopes',
    );
    revoked.set('alice', Math.floor(Date.now() / 1000));
    await refreshed;
    const before = messages.filter((data) => data instanceof ArrayBuffer).length;
    const freshAlice = await token('alice', Math.floor(Date.now() / 1000));
    await frames(
      await send(freshAlice, 'fresh-write', [push('alice', 'fresh', 'after revocation')]),
    );
    assert.equal(messages.filter((data) => data instanceof ArrayBuffer).length, before);
    assert.equal((await send(alice, 'old-token', pull('alice'))).status, 401);
    const refused = nextMessage((data) => {
      if (typeof data === 'string') return false;
      const chunk = new Uint8Array(data);
      if (chunk[0] !== 1) return false;
      return decodeMessage(chunk.subarray(1)).frames.some(
        (frame) => frame.type === 'ERROR' && frame.code === 'sync.auth_required',
      );
    });
    const request = encodeMessage({
      wireVersion: PROTOCOL_WIRE_VERSION,
      msgKind: 'request',
      frames: [
        {
          type: 'REQ_HEADER',
          clientId: 'alice-reader',
          schemaVersion: schema.version,
          logEpoch: 'test-epoch',
        },
        push('alice', 'revoked-socket', 'forbidden'),
      ],
    });
    socket.send(new Uint8Array([1, ...request]));
    await refused;
    socket.close();
    revoked.clear();
    disabled.add('alice');
    assert.equal((await me(alice)).status, 401);
    assert.equal((await send(alice, 'disabled', pull('alice'))).status, 401);
    assert.equal((await send(bob, 'enabled', pull('bob'))).status, 200);
    disabled.clear();
    revoked.set('alice', Math.floor(Date.now() / 1000) + 1);
    assert.equal((await me(alice)).status, 401);
    assert.equal((await send(alice, 'revoked', pull('alice'))).status, 401);
    revoked.clear();
    accountStatus = 503;
    assert.equal((await me(alice)).status, 401);
    assert.equal((await send(alice, 'outage', pull('alice'))).status, 401);
    accountStatus = 200;
    assert.equal((await mf.dispatchFetch('https://backend/setup', { method: 'POST' })).status, 404);
  } finally {
    await mf.dispose();
  }
});
