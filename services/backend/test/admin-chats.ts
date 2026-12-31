import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { D1ServerStorage } from '@syncular/server';
import { encodeSparseRow, type RequestFrame } from '@syncular/core';
import { inlineRows, pullFrames, syncFrames } from './sync-wire.ts';
import { adminChatSchema as schema } from '../src/schema.ts';
import { adminChatPartition } from '../src/admin/chat-sync.ts';

export async function testAdminChats(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
) {
  await t.test(
    'admin chat pages, status semantics, stale cursors and private live signal',
    async () => {
      const db = await mf.getD1Database('DB');
      const call = async (uid: string | null, query = '') =>
        mf.dispatchFetch(`https://backend/api/admin/chats${query}`, {
          headers: uid ? { authorization: `Bearer ${await token(uid)}` } : {},
        });
      await db.prepare("INSERT INTO users(firebase_uid) VALUES ('list-admin'),('list-user')").run();
      await db.prepare("INSERT INTO user_permissions VALUES ('list-admin','chat:view_all')").run();
      await db.batch(
        Array.from({ length: 112 }, (_, i) =>
          db
            .prepare(
              'INSERT INTO chat_rooms(id,name,created_at,seen_by_admin,legacy_hash) VALUES (?,?,?,?,?)',
            )
            .bind(`list-${String(i).padStart(3, '0')}`, `Name ${i}`, 100, i % 2, `list-hash-${i}`),
        ),
      );
      await db.prepare("UPDATE chat_rooms SET claimed_at=1 WHERE id='list-111'").run();
      assert.equal((await call(null)).status, 401);
      assert.equal((await call('list-user')).status, 403);
      assert.equal((await call('list-admin', '?filter=bad')).status, 400);
      for (const cursor of [
        'null',
        '{}',
        'bad',
        '{"filter":"all","revision":1,"time":-1,"id":"x"}',
      ])
        assert.equal(
          (await call('list-admin', `?after=${encodeURIComponent(cursor)}`)).status,
          400,
        );
      const page = async (filter = 'all', after?: string) => {
        const response = await call(
          'list-admin',
          `?filter=${filter}${after ? `&after=${encodeURIComponent(after)}` : ''}`,
        );
        assert.equal(response.status, 200, await response.clone().text());
        assert.equal(response.headers.get('cache-control'), 'no-store');
        return (await response.json()) as {
          rooms: Record<string, unknown>[];
          next: string | null;
          revision: number;
        };
      };
      const search = async (query: string, after = '', method = 'QUERY') =>
        mf.dispatchFetch(`https://backend/api/admin/chats?after=${encodeURIComponent(after)}`, {
          method,
          headers: {
            authorization: `Bearer ${await token('list-admin')}`,
            'content-type': 'application/json',
          },
          body: JSON.stringify({ search: query }),
        });
      const matching = async (query: string) => {
        const response = await search(query);
        assert.equal(response.status, 200);
        return ((await response.json()) as { rooms: { id: string }[] }).rooms.map((r) => r.id);
      };
      const unread = async () =>
        ((await (await call('list-admin', '/unread')).json()) as { unread: number }).unread;
      const directory = async () => {
        const response = await mf.dispatchFetch('https://backend/api/chat/rooms', {
          headers: { authorization: `Bearer ${await token('list-admin')}` },
        });
        assert.equal(response.status, 200);
        return (await response.json()) as { rooms: { id: string }[]; next: string | null };
      };
      for (const filter of ['all', 'waiting', 'read', 'unread']) {
        const empty = await page(filter);
        assert.deepEqual(empty.rooms, []);
        assert.equal(empty.next, null);
      }
      assert.deepEqual(await directory(), { rooms: [], next: null });
      assert.equal(await unread(), 0);
      assert.deepEqual(await matching('Name'), []);

      const send = (room: string, sender: string, time: number) =>
        db
          .prepare(`INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at)
        VALUES (?,?,?,?,'list-user',?)`)
          .bind(`message-${room}`, room, 'x'.repeat(300), sender, time)
          .run();
      await send('list-001', 'installation', 300);
      assert.deepEqual(
        (await page()).rooms.map((r) => r.id),
        ['list-001'],
      );
      await send('list-002', 'admin', 200);
      // Undated legacy messages with no preview still count. Leave two gaps in the first page.
      await db
        .prepare(`INSERT INTO chat_messages(id,room_id,text,sender_kind,legacy_key)
        SELECT 'legacy-' || id,id,'','installation',id FROM chat_rooms
        WHERE id LIKE 'list-%' AND id NOT IN ('list-001','list-002','list-108','list-109')`)
        .run();
      const first = await page();
      assert.deepEqual(await matching('nAmE 110'), ['list-110']);
      assert.deepEqual(await matching('Name 108'), []);
      assert.deepEqual(await matching('xxx'), ['list-001', 'list-002']);
      assert.deepEqual(
        await (await search('xxx', '', 'POST')).json(),
        await (await search('xxx')).json(),
      );
      assert.deepEqual(await matching('%'), []);
      assert.equal((await search('xxx', first.next!)).status, 400);
      const count = await unread();
      assert.equal(count, 55);
      assert.equal((await call('list-user', '/unread')).status, 403);
      assert.equal(first.rooms.length, 50);
      assert.equal(first.rooms[0]!.id, 'list-001');
      assert.equal(String(first.rooms[0]!.preview).length, 240);
      assert.equal(first.rooms[0]!.owner_uid, undefined);
      assert.equal(first.rooms[0]!.legacy_hash, undefined);
      const collected = [...first.rooms];
      let next = first.next;
      while (next) {
        const more = await page('all', next);
        collected.push(...more.rooms);
        next = more.next;
      }
      assert.equal(collected.length, 109);
      assert.ok(
        !collected.some((r) => ['list-108', 'list-109', 'list-111'].includes(String(r.id))),
      );
      assert.equal(new Set(collected.map((r) => r.id)).size, collected.length);
      assert.ok((await page('waiting')).rooms.some((r) => r.id === 'list-001'));
      assert.ok(!(await page('waiting')).rooms.some((r) => r.id === 'list-002'));
      assert.ok((await page('unread')).rooms.every((r) => r.seen_by_admin === 0));
      assert.ok((await page('read')).rooms.every((r) => r.seen_by_admin === 1));
      // A list read must not change shared read state.
      assert.equal(
        await db
          .prepare("SELECT seen_by_admin FROM chat_rooms WHERE id='list-000'")
          .first('seen_by_admin'),
        0,
      );
      assert.equal(
        (await call('list-admin', `?filter=read&after=${encodeURIComponent(first.next!)}`)).status,
        400,
      );
      await db.prepare("UPDATE chat_rooms SET name='Renamed' WHERE id='list-000'").run();
      assert.equal(
        (await call('list-admin', `?after=${encodeURIComponent(first.next!)}`)).status,
        409,
      );
      const revision = (await page()).revision;
      // Draining all outbox rows must not reset the monotonic revision.
      await db.prepare('DELETE FROM chat_sync_outbox').run();
      assert.equal((await page()).revision, revision);
      const namespace = await mf.getDurableObjectNamespace('COORDINATOR');
      const publish = async () => {
        const response = await namespace
          .get(namespace.idFromName(adminChatPartition))
          .fetch('https://coordinator/_internal/admin-chat-drain');
        assert.equal(response.status, 204, await response.text());
      };
      await publish();
      const storage = new D1ServerStorage(db);
      const scopes = { admin_scope: 'chats' };
      const wire = async (uid: string, extra?: RequestFrame[]) =>
        syncFrames(mf, 'https://backend/admin-chats/sync', {
          bearer: await token(uid),
          clientId: crypto.randomUUID(),
          schemaVersion: schema.version,
          logEpoch: (await storage.getPartitionLogEpoch(adminChatPartition))!,
          frames: extra ?? pullFrames({ scopes, cursor: -1, maxSnapshotPages: 4 }),
        });
      const signalRows = async () => inlineRows(await wire('list-admin'));
      const signal = await signalRows();
      assert.equal(signal.length, 1);
      assert.deepEqual(signal[0]!.values, ['chats', 'chats', revision]);
      const table = schema.tables.find((t) => t.name === 'admin_chat_revision')!;
      assert.ok(
        (
          await wire('list-admin', [
            {
              type: 'PUSH_COMMIT',
              clientCommitId: crypto.randomUUID(),
              clientSeq: 0,
              operations: [
                {
                  table: table.name,
                  rowId: 'chats',
                  op: 'upsert',
                  payload: encodeSparseRow(table.columns, 0, ['chats', 'chats', 999999]),
                },
              ],
            },
          ])
        ).some((f) => f.type === 'PUSH_RESULT' && f.status === 'rejected'),
      );
      await db
        .prepare(
          "UPDATE chat_messages SET deleted_at=1,deleted_by='list-admin' WHERE id='message-list-001'",
        )
        .run();
      assert.ok(!(await page('waiting')).rooms.some((r) => r.id === 'list-001'));
      assert.deepEqual(await matching('xxx'), ['list-002']);
      assert.ok(!(await matching('Name 1')).includes('list-001'));
      assert.ok(!(await directory()).rooms.some((r) => r.id === 'list-001'));
      await db
        .prepare(
          "UPDATE chat_messages SET deleted_at=1,deleted_by='list-admin' WHERE id='message-list-002'",
        )
        .run();
      assert.deepEqual(await matching('xxx'), []);
      assert.equal(await unread(), count - 1);
      await send('list-108', 'installation', 400);
      assert.equal((await page('unread')).rooms[0]!.id, 'list-108');
      assert.equal(await unread(), count);
      await publish();
      assert.ok(Number((await signalRows())[0]!.values[2]) > revision);
      const messages = '/messages?room=list-000';
      assert.equal((await call('list-user', messages)).status, 403);
      assert.equal((await call('list-admin', '/messages?room=list-111')).status, 403);
      await db.batch(
        Array.from({ length: 21 }, (_, i) =>
          db
            .prepare(
              `INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at)
         VALUES (?,'list-000','hello','installation','list-user',500)`,
            )
            .bind(`thread-${100 + i}`),
        ),
      );
      await db.prepare("UPDATE users SET name='Viewer' WHERE firebase_uid='list-admin'").run();
      await db.prepare("UPDATE users SET name='Private' WHERE firebase_uid='list-user'").run();
      await db.prepare("INSERT INTO users(firebase_uid,name) VALUES ('responder','Dana')").run();
      await db
        .prepare(
          "UPDATE chat_messages SET sender_kind='admin',sender_uid='responder' WHERE id='thread-119'",
        )
        .run();
      const thread = async (suffix = '') => {
        const response = await call('list-admin', messages + suffix);
        assert.equal(response.status, 200);
        assert.equal(response.headers.get('cache-control'), 'no-store');
        return (await response.json()) as {
          viewer_name: string;
          messages: { id: string; sender_name: string | null }[];
          next: string | null;
          revision: number;
          seen_by_admin: number;
          can_reply: number;
        };
      };
      const latest = await thread();
      assert.equal(latest.messages.length, 20);
      assert.equal(latest.viewer_name, 'Viewer');
      assert.equal(latest.messages[0]!.sender_name, null);
      assert.equal(latest.messages[1]!.sender_name, 'Dana');
      assert.ok(!('sender_uid' in latest.messages[1]!));
      assert.equal(latest.can_reply, 0);
      await db.prepare("INSERT INTO user_permissions VALUES ('list-admin','chat:reply')").run();
      assert.equal((await thread()).can_reply, 1);
      assert.equal(latest.messages[0]!.id, 'thread-120');
      assert.ok(!('sender_uid' in latest.messages[0]!));
      assert.deepEqual(
        (await thread(`&before=${latest.next}`)).messages.map((m) => m.id),
        ['thread-100', 'legacy-list-000'],
      );
      const seen = async (snapshot: number) =>
        mf.dispatchFetch('https://backend/api/admin/chats/seen', {
          method: 'POST',
          headers: {
            authorization: `Bearer ${await token('list-admin')}`,
            'content-type': 'application/json',
          },
          body: JSON.stringify({ room: 'list-000', revision: snapshot }),
        });
      await db
        .prepare(`INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at)
        VALUES ('thread-new','list-000','new','installation','list-user',501)`)
        .run();
      assert.deepEqual(await (await seen(latest.revision)).json(), { updated: false });
      const updated = await thread();
      assert.equal(updated.seen_by_admin, 0);
      assert.deepEqual(await (await seen(updated.revision)).json(), { updated: true });
      assert.equal((await thread()).seen_by_admin, 1);
      assert.equal(await unread(), count - 1);
      await db
        .prepare(
          "DELETE FROM user_permissions WHERE user_uid='list-admin' AND permission='chat:view_all'",
        )
        .run();
      for (const uid of ['list-admin', 'list-user']) {
        assert.equal((await call(uid, messages)).status, 403);
        assert.equal((await seen(updated.revision)).status, 403);
        assert.equal((await call(uid)).status, 403);
        const frames = await wire(uid);
        assert.ok(frames.some((f) => f.type === 'SUB_START' && f.status === 'revoked'));
        assert.ok(
          !frames.some((f) => ['SEGMENT_INLINE', 'SEGMENT_REF', 'COMMIT'].includes(f.type)),
        );
      }
    },
  );
}
