import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { D1ServerStorage, type SeedMutation } from '@syncular/server';
import {
  encodeMessage,
  encodeSparseRow,
  type RowValue,
  PROTOCOL_WIRE_VERSION,
} from '@syncular/core';
import { inlineRows, pullFrames, syncFrames } from './sync-wire.ts';
import { legacySchema as schema, schema as currentSchema } from '../src/schema.ts';
import { accessPartition, wakesAccessSync } from '../src/access-sync.ts';

export async function testAccessSync(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
) {
  await t.test('only request changes and access grants wake access maintenance on POST', () => {
    for (const path of [
      '/api/requests',
      '/api/requests/id/redeem',
      '/api/admin/codes/id/review',
      '/api/admin/invitations/id/accept',
    ])
      assert.ok(wakesAccessSync(path), path);
    for (const path of [
      '/access/sync',
      '/api/chat/commands',
      '/chat/sync',
      '/admin-chats/sync',
      '/api/admin/chats/seen',
      '/dictionary/sync',
      '/api/dictionary/commands',
      '/api/requests/id/resend',
      '/api/dispatch/access',
      '/admin-requests/sync',
      '/sync',
    ])
      assert.equal(wakesAccessSync(path), false, path);
  });
  const DB = await mf.getD1Database('DB');
  const storage = new D1ServerStorage(DB);
  const namespace = await mf.getDurableObjectNamespace('COORDINATOR');
  const drain = async () => {
    const result = await namespace
      .get(namespace.idFromName(accessPartition))
      .fetch('https://coordinator/_internal/access-drain');
    assert.equal(result.status, 204, await result.text());
  };
  const seed = async (
    target: { actorId: string; clientId: string; commitId: string },
    mutations: SeedMutation[],
    expected = 'applied',
  ) => {
    const frames = await syncFrames(mf, 'https://backend/access/sync', {
      bearer: await token(target.actorId),
      clientId: target.clientId,
      schemaVersion: schema.version,
      logEpoch: (await storage.getPartitionLogEpoch(accessPartition)) ?? '',
      frames: [
        {
          type: 'PUSH_COMMIT',
          clientCommitId: target.commitId,
          clientSeq: 0,
          operations: mutations.map((mutation) => {
            assert.equal(mutation.op, 'upsert');
            if (mutation.op !== 'upsert') throw new Error();
            const table = schema.tables.find((table) => table.name === mutation.table)!;
            return {
              table: table.name,
              rowId: String(mutation.values.id),
              op: 'upsert' as const,
              payload: encodeSparseRow(
                table.columns,
                0,
                table.columns.map((col) => mutation.values[col.name] ?? null) as RowValue[],
              ),
            };
          }),
        },
      ],
    });
    assert.ok(
      frames.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === expected),
      JSON.stringify(frames),
    );
  };
  await t.test('publisher client IDs are reserved across every sync partition', async () => {
    // Match trusted actors so existing client bindings cannot mask the scope denial.
    for (const [path, uid] of [
      ['', 'publisher-squatter'],
      ['/access', 'access-publisher'],
      ['/chat', 'chat-publisher'],
      ['/dictionary', 'dictionary-publisher'],
      ['/admin-requests', 'access-publisher'],
      ['/admin-chats', 'chat-publisher'],
    ] as const) {
      const bearer = await token(uid);
      const pull = (clientId: string) =>
        mf.dispatchFetch(`https://backend${path}/sync`, {
          method: 'POST',
          headers: {
            authorization: `Bearer ${bearer}`,
            'content-type': 'application/vnd.syncular.sync.v2',
          },
          body: encodeMessage({
            wireVersion: PROTOCOL_WIRE_VERSION,
            msgKind: 'request',
            frames: [
              { type: 'REQ_HEADER', clientId, schemaVersion: currentSchema.version },
              { type: 'ADOPT_EPOCH' },
              ...pullFrames({ scopes: { owner_id: uid }, cursor: -1, maxSnapshotPages: 4 }),
            ],
          }),
        });
      for (const clientId of [
        'access-receipts',
        'access-history',
        'chat-publisher',
        'dictionary-publisher',
        'admin-request-revision',
        'admin-chat-revision',
      ]) {
        const response = await pull(clientId);
        assert.equal(response.status, 401, `${path}/sync ${clientId}: ${await response.text()}`);
        if (path === '/access')
          assert.equal(await storage.getClientRecord(accessPartition, clientId), undefined);
      }
      const ordinary = await pull('access-publisher');
      assert.equal(ordinary.status, 200, `${path}/sync: ${await ordinary.text()}`);
    }
  });
  await drain();
  const cases: Promise<void>[] = [];
  cases[cases.length] = t.test('HTTP and Syncular enforce the same submission fields', async () => {
    const valid = { name: 'שם', email: 'a+b@example.test', reason: 'First\r\n\tSecond' };
    const email = `${'a'.repeat(241)}@example.test`;
    for (const [fields, error] of [
      [valid, null],
      [{ name: 'n'.repeat(200), email, reason: 'r'.repeat(2000) }, null],
      [{ email: 'a@example' }, 'invalid_email'],
      [{ email: 'a,b@example.test' }, 'invalid_email'],
      [{ name: 'n'.repeat(201) }, 'invalid_payload'],
      [{ email: `a${email}` }, 'invalid_payload'],
      [{ reason: 'r'.repeat(2001) }, 'invalid_payload'],
      [{ name: 'First\nLast' }, 'invalid_payload'],
      [{ email: '\ta@example.test' }, 'invalid_payload'],
      [{ reason: 'First\u007fLast' }, 'invalid_payload'],
      [{ reason: '\r\n\t' }, 'invalid_payload'],
    ] as const) {
      const id = crypto.randomUUID();
      const body = { id, ...valid, ...fields };
      const response = await mf.dispatchFetch('https://backend/api/requests', {
        method: 'POST',
        headers: {
          authorization: `Bearer ${await token(`http-${id}`)}`,
          'content-type': 'application/json',
        },
        body: JSON.stringify(body),
      });
      assert.equal(response.status, error ? 400 : 201);
      if (error) assert.deepEqual(await response.json(), { error });
      const actorId = `sync-${id}`;
      await seed(
        { actorId, clientId: id, commitId: id },
        [
          {
            table: 'access_submissions',
            op: 'upsert',
            values: { ...body, id: crypto.randomUUID(), owner_id: actorId },
          },
        ],
        error ? 'rejected' : 'applied',
      );
    }
  });
  cases[cases.length] = t.test(
    'durable submission, duplicate receipt, authority projection and private wire pull',
    async () => {
      const uid = 'sync-owner';
      const id = crypto.randomUUID();
      const values = {
        id,
        owner_id: uid,
        name: 'שם',
        email: 'offline@example.test',
        reason: 'Offline\nrequest',
        result: 'accepted',
      };
      const target = {
        partition: accessPartition,
        actorId: uid,
        clientId: 'offline-client',
        commitId: 'offline-commit',
      };
      await seed(target, [{ table: 'access_submissions', op: 'upsert', values }]);
      // The HTTP commit itself must wake the reaction, without a pull or cron.
      const deadline = Date.now() + 10_000;
      const submitted = DB.prepare('SELECT 1 FROM access_requests WHERE id=?').bind(id);
      while (!(await submitted.first()) && Date.now() < deadline)
        await new Promise((resolve) => setTimeout(resolve, 25));
      assert.ok(await submitted.first(), 'HTTP submission did not wake its reaction');
      await seed(target, [{ table: 'access_submissions', op: 'upsert', values }], 'cached');
      // A restored phone retains the command ID but has a new replica and commit.
      await seed({ ...target, clientId: 'restored-client', commitId: 'restored-commit' }, [
        { table: 'access_submissions', op: 'upsert', values },
      ]);
      await drain();
      for (const clientId of ['access-receipts', 'access-history'])
        assert.equal(
          (await storage.getClientRecord(accessPartition, clientId))?.actorId,
          'access-publisher',
        );
      assert.equal(
        (await DB.prepare('SELECT count(*) n FROM access_requests WHERE id=?')
          .bind(id)
          .first<{ n: number }>())!.n,
        1,
      );
      const duplicate = crypto.randomUUID();
      await seed({ ...target, commitId: 'duplicate' }, [
        { table: 'access_submissions', op: 'upsert', values: { ...values, id: duplicate } },
      ]);
      await drain();
      const pull = async (actor: string, owner: string) =>
        syncFrames(mf, 'https://backend/access/sync', {
          bearer: await token(actor),
          clientId: crypto.randomUUID(),
          schemaVersion: schema.version,
          logEpoch: (await storage.getPartitionLogEpoch(accessPartition))!,
          frames: pullFrames({ scopes: { owner_id: owner }, cursor: -1, maxSnapshotPages: 4 }),
        });
      const own = await pull(uid, uid);
      const rows = inlineRows(own).map((row) => row.values);
      assert.ok(rows.some((row) => row[0] === id && row.includes('accepted')));
      assert.ok(rows.some((row) => row[0] === duplicate && row.includes('duplicate')));
      assert.ok(
        rows.some(
          (row) =>
            row[0] === id &&
            row.some((value) => typeof value === 'string' && value.includes('"status":"pending"')),
        ),
      );
      const denied = await pull('sync-intruder', uid);
      assert.ok(denied.some((frame) => frame.type === 'SUB_START' && frame.status === 'revoked'));
      assert.ok(
        !denied.some((frame) => ['SEGMENT_INLINE', 'SEGMENT_REF', 'COMMIT'].includes(frame.type)),
      );
      await DB.prepare(
        "UPDATE access_requests SET status='rejected',decision_reason='reviewed',reviewed_at=created_at,reviewed_by=installation_uid WHERE id=?",
      )
        .bind(id)
        .run();
      // The SQL transaction leaves a durable event even if the publishing worker crashes.
      assert.ok(
        await DB.prepare('SELECT seq FROM access_sync_outbox WHERE request_id=?').bind(id).first(),
      );
      await drain();
      const rejected = await pull(uid, uid);
      assert.ok(
        inlineRows(rejected).some((row) =>
          row.values.some(
            (value) => typeof value === 'string' && value.includes('"status":"rejected"'),
          ),
        ),
      );
    },
  );
  cases[cases.length] = t.test(
    'clients cannot forge authority history or alter another installation submission',
    async () => {
      for (const mutation of [
        {
          table: 'access_history',
          op: 'upsert' as const,
          values: {
            id: crypto.randomUUID(),
            owner_id: 'attacker',
            revision: 999,
            data: '{"state":"activated"}',
          },
        },
        {
          table: 'access_submissions',
          op: 'upsert' as const,
          values: {
            id: crypto.randomUUID(),
            owner_id: 'victim',
            name: 'Forged',
            email: 'a@example.test',
            reason: 'forged',
            result: null,
          },
        },
      ])
        await seed(
          {
            actorId: 'attacker',
            clientId: 'forged',
            commitId: crypto.randomUUID(),
          },
          [mutation],
          'rejected',
        );
    },
  );
  await Promise.all(cases);
}
