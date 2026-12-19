import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { D1ServerStorage } from '@syncular/server';
import {
  decodeMessage,
  decodeRowsSegment,
  encodeMessage,
  encodeSparseRow,
  PROTOCOL_WIRE_VERSION,
  registrationDigest,
  unitId,
} from '@syncular/core';
import { requestSchema as schema } from '../src/schema.ts';
import { adminRequestPartition } from '../src/admin/request-sync.ts';

export async function testAdminRequests(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
) {
  await t.test(
    'admin pages are bounded, filtered, private and generation-stable with live invalidation',
    async () => {
      const db = await mf.getD1Database('DB');
      const call = async (uid: string | null, path: string, body?: unknown) =>
        mf.dispatchFetch(`https://backend/api/admin/codes${path}`, {
          method: body ? 'POST' : 'GET',
          headers: {
            ...(uid ? { authorization: `Bearer ${await token(uid)}` } : {}),
            'content-type': 'application/json',
          },
          ...(body ? { body: JSON.stringify(body) } : {}),
        });
      for (const uid of ['page-admin', 'page-viewer', 'page-volunteer']) {
        await db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(uid).run();
        await db
          .prepare('INSERT INTO user_permissions(user_uid,permission) VALUES (?,?)')
          .bind(uid, uid === 'page-volunteer' ? 'dispatch:read' : 'codes:view')
          .run();
      }
      await db.prepare("INSERT INTO user_permissions VALUES ('page-admin','codes:approve')").run();
      await db
        .prepare(
          "UPDATE users SET name='Reviewer Name',email='admin-private@example.test' WHERE firebase_uid='page-admin'",
        )
        .run();
      const now = Date.now() - 1000;
      await db.batch(
        Array.from({ length: 112 }, (_, i) =>
          db.prepare('INSERT INTO users(firebase_uid) VALUES (?)').bind(`page-owner-${i}`),
        ),
      );
      await db.batch(
        Array.from({ length: 112 }, (_, i) =>
          db
            .prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
        VALUES (?,?,?,?,?,'pending',?)`)
            .bind(
              `page-${String(i).padStart(3, '0')}`,
              `page-owner-${i}`,
              `Requester ${i}`,
              'private@example.test',
              'Private reason',
              now,
            ),
        ),
      );
      const page = async (filter: string, after?: string) => {
        const response = await call(
          'page-admin',
          `?filter=${filter}${after ? `&after=${encodeURIComponent(after)}` : ''}`,
        );
        assert.equal(response.status, 200, await response.clone().text());
        assert.equal(response.headers.get('cache-control'), 'no-store');
        return (await response.json()) as {
          requests: Record<string, unknown>[];
          next: string | null;
          revision: number;
        };
      };
      assert.equal((await call(null, '')).status, 401);
      assert.equal((await call('page-volunteer', '')).status, 403);
      assert.equal((await call('page-volunteer', '/page-000')).status, 403);
      assert.equal((await call('page-admin', '?filter=unknown')).status, 400);
      assert.equal((await call('page-admin', '?after=bad')).status, 400);
      const first = await page('pending');
      assert.equal(first.requests.length, 50);
      assert.ok(first.requests.every((r) => r.state === 'pending'));
      assert.deepEqual(
        ((await (await call('page-admin', '')).json()) as typeof first).requests,
        first.requests,
      );
      const second = await page('pending', first.next!);
      const expiredCursor = { ...JSON.parse(first.next!), at: Date.now() - 3600001 };
      assert.equal(
        (
          await call(
            'page-admin',
            `?filter=pending&after=${encodeURIComponent(JSON.stringify(expiredCursor))}`,
          )
        ).status,
        409,
      );
      assert.equal(second.requests.length, 50);
      assert.equal(new Set([...first.requests, ...second.requests].map((r) => r.id)).size, 100);
      assert.equal(
        (await call('page-admin', `?filter=all&after=${encodeURIComponent(first.next!)}`)).status,
        400,
      );
      const seen = [...first.requests, ...second.requests];
      let cursor = second.next;
      while (cursor) {
        const more = await page('pending', cursor);
        seen.push(...more.requests);
        cursor = more.next;
      }
      assert.equal(seen.filter((r) => String(r.id).startsWith('page-')).length, 112);
      assert.equal(new Set(seen.map((r) => r.id)).size, seen.length);
      const detail = (await (await call('page-viewer', '/page-000')).json()) as Record<
        string,
        unknown
      >;
      assert.equal(detail.reason, 'Private reason');
      assert.equal(detail.canApprove, false);
      assert.equal(detail.code, undefined);
      assert.equal(detail.legacy_record, undefined);
      assert.equal(
        (await call('page-viewer', '/page-000/review', { decision: 'approved' })).status,
        403,
      );
      assert.equal(
        (await call('page-admin', '/page-000/review', { decision: 'rejected', reason: 'No' }))
          .status,
        200,
      );
      assert.equal(
        (await call('page-admin', '/page-000/review', { decision: 'approved' })).status,
        409,
      );
      for (const response of [
        await call('page-viewer', '/page-000'),
        await call('page-admin', '/page-000/review', { decision: 'rejected', reason: 'No' }),
      ]) {
        const reviewed = (await response.json()) as Record<string, unknown>;
        assert.equal(reviewed.reviewer_name, 'Reviewer Name');
        assert.ok(!JSON.stringify(reviewed).includes('admin-private@example.test'));
      }
      await db.prepare("UPDATE users SET name=NULL WHERE firebase_uid='page-admin'").run();
      assert.equal(
        ((await (await call('page-viewer', '/page-000')).json()) as Record<string, unknown>)
          .reviewer_name,
        null,
      );
      assert.equal(
        (await call('page-admin', `?filter=pending&after=${encodeURIComponent(first.next!)}`))
          .status,
        409,
      );
      assert.ok((await page('rejected')).requests.some((r) => r.id === 'page-000'));
      assert.equal(
        (await call('page-admin', '/page-001/review', { decision: 'approved' })).status,
        200,
      );
      assert.ok((await page('approved')).requests.some((r) => r.id === 'page-001'));
      await db
        .prepare('UPDATE access_requests SET activated_at=issued_at WHERE id=?')
        .bind('page-001')
        .run();
      assert.ok((await page('activated')).requests.some((r) => r.id === 'page-001'));
      assert.ok(!(await page('approved')).requests.some((r) => r.id === 'page-001'));
      // Old approval: derived expiry must not include activated requests or fabricated legacy times.
      await db
        .prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES ('page-expired','old-owner','Old','old@example.test','Old request','pending',0)`)
        .run();
      await db
        .prepare(`UPDATE access_requests SET status='approved',reviewed_at=0,reviewed_by='page-admin',
      issued_at=0,expires_at=259200000 WHERE id='page-expired'`)
        .run();
      assert.ok(
        (await page('expired')).requests.some(
          (r) => r.id === 'page-expired' && r.state === 'expired',
        ),
      );
      await db
        .prepare(`INSERT INTO access_requests(id,name,email,reason,status,legacy_key,legacy_record,imported_at)
        VALUES ('page-legacy','Legacy','','','rejected','old-key','{}',?)`)
        .bind(Date.now())
        .run();
      const legacy = (await (await call('page-admin', '/page-legacy')).json()) as Record<
        string,
        unknown
      >;
      assert.equal(legacy.created_at, null);
      assert.equal(legacy.state, 'rejected');
      assert.equal(legacy.legacy_record, undefined);
      const stable = await page('all');
      await db
        .prepare(`INSERT INTO access_requests(id,installation_uid,name,email,reason,status,created_at)
      VALUES ('page-new','new-owner','New','new@example.test','New request','pending',?)`)
        .bind(Date.now())
        .run();
      assert.equal(
        (await call('page-admin', `?filter=all&after=${encodeURIComponent(stable.next!)}`)).status,
        409,
      );
      assert.equal((await page('all')).requests[0]!.id, 'page-new');

      const namespace = await mf.getDurableObjectNamespace('COORDINATOR');
      const drain = await namespace
        .get(namespace.idFromName(adminRequestPartition))
        .fetch('https://coordinator/_internal/admin-request-drain');
      assert.equal(drain.status, 204, await drain.text());
      const storage = new D1ServerStorage(db);
      const pull = async (
        uid: string,
        scopes: Record<string, string> = { admin_scope: 'requests' },
      ) => {
        const response = await mf.dispatchFetch('https://backend/admin-requests/sync', {
          method: 'POST',
          headers: {
            authorization: `Bearer ${await token(uid)}`,
            'content-type': 'application/vnd.syncular.sync.v2',
          },
          body: encodeMessage({
            wireVersion: PROTOCOL_WIRE_VERSION,
            msgKind: 'request',
            frames: [
              {
                type: 'REQ_HEADER',
                clientId: crypto.randomUUID(),
                schemaVersion: schema.version,
                logEpoch: (await storage.getPartitionLogEpoch(adminRequestPartition))!,
              },
              {
                type: 'PULL_HEADER',
                limitCommits: 100,
                limitSnapshotRows: 100,
                maxSnapshotPages: 4,
                accept: 1,
                cursor: -1,
                registrationDigest: registrationDigest([scopes]),
                echoDigest: new Uint8Array(),
              },
              { type: 'UNIT', scopes },
              { type: 'PROGRESS', id: unitId(scopes), cursor: -1 },
            ],
          }),
        });
        assert.equal(response.status, 200, await response.clone().text());
        return decodeMessage(new Uint8Array(await response.arrayBuffer())).frames;
      };
      const signal = schema.tables.find((table) => table.name === 'admin_request_revision')!;
      const forged = await mf.dispatchFetch('https://backend/admin-requests/sync', {
        method: 'POST',
        headers: {
          authorization: `Bearer ${await token('page-admin')}`,
          'content-type': 'application/vnd.syncular.sync.v2',
        },
        body: encodeMessage({
          wireVersion: PROTOCOL_WIRE_VERSION,
          msgKind: 'request',
          frames: [
            {
              type: 'REQ_HEADER',
              clientId: 'forged-admin-signal',
              schemaVersion: schema.version,
              logEpoch: (await storage.getPartitionLogEpoch(adminRequestPartition))!,
            },
            {
              type: 'PUSH_COMMIT',
              clientCommitId: crypto.randomUUID(),
              clientSeq: 0,
              operations: [
                {
                  table: signal.name,
                  rowId: 'requests',
                  op: 'upsert',
                  payload: encodeSparseRow(signal.columns, 0, ['requests', 'requests', 999999]),
                },
              ],
            },
          ],
        }),
      });
      assert.equal(forged.status, 200);
      assert.ok(
        decodeMessage(new Uint8Array(await forged.arrayBuffer())).frames.some(
          (frame) => frame.type === 'PUSH_RESULT' && frame.status === 'rejected',
        ),
      );
      const frames = await pull('page-admin');
      const rows = frames.flatMap((f) =>
        f.type === 'SEGMENT_INLINE' ? decodeRowsSegment(f.payload).blocks.flat() : [],
      );
      assert.equal(rows.length, 1);
      assert.ok(
        rows[0]!.values.includes(
          await db.prepare('SELECT revision FROM admin_request_generation').first('revision'),
        ),
      );
      assert.ok(!JSON.stringify(frames).includes('private@example.test'));
      for (const scopes of [{ admin_scope: 'requests' }, { owner_id: 'page-owner-0' }] as Record<
        string,
        string
      >[]) {
        const denied = await pull('page-volunteer', scopes);
        assert.ok(denied.some((f) => f.type === 'SUB_START' && f.status === 'revoked'));
        assert.ok(
          !denied.some((f) => ['SEGMENT_INLINE', 'SEGMENT_REF', 'COMMIT'].includes(f.type)),
        );
      }
      await db
        .prepare(
          "DELETE FROM user_permissions WHERE user_uid='page-admin' AND permission='codes:approve'",
        )
        .run();
      assert.equal(
        (await call('page-admin', '/page-002/review', { decision: 'approved' })).status,
        403,
      );
      await db
        .prepare(
          "DELETE FROM user_permissions WHERE user_uid='page-admin' AND permission='codes:view'",
        )
        .run();
      assert.equal((await call('page-admin', '')).status, 403);
      assert.equal((await call('page-admin', '/page-002')).status, 403);
      assert.ok(
        (await pull('page-admin')).some((f) => f.type === 'SUB_START' && f.status === 'revoked'),
      );
    },
  );
}
