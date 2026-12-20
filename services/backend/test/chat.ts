import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { compileSchema, D1ServerStorage } from '@syncular/server';
import {
  decodeMessage,
  decodeRowsSegment,
  encodeMessage,
  encodeSparseRow,
  PROTOCOL_WIRE_VERSION,
  registrationDigest,
  unitId,
  type RequestFrame,
  type RowValue,
} from '@syncular/core';
// Keep exercising the already-shipped chat wire version against the current server.
import { chatSchema as schema, schema as currentSchema } from '../src/schema.ts';
import { chatPartition } from '../src/chat-sync.ts';
import { adminChatPartition } from '../src/admin/chat-sync.ts';
import { applyChatCommand, chatHash, ownRoom, purgeChat } from '../src/chat.ts';
import { prepareChatIngestion } from '../scripts/prepare-chat-ingestion.ts';
import { deliverChatNotifications } from '../src/chat-delivery.ts';

export async function testChat(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
  serviceAccount: string,
) {
  const DB = await mf.getD1Database('DB');
  const storage = new D1ServerStorage(DB);
  const namespace = await mf.getDurableObjectNamespace('COORDINATOR');
  const drain = async () => {
    const response = await namespace
      .get(namespace.idFromName(chatPartition))
      .fetch('https://coordinator/_internal/chat-drain');
    assert.equal(response.status, 204, await response.text());
  };
  const api = async (uid: string, path: string, input?: unknown) =>
    mf.dispatchFetch(`https://backend/api/chat${path}`, {
      method: input ? 'POST' : 'GET',
      headers: { authorization: `Bearer ${await token(uid)}`, 'content-type': 'application/json' },
      ...(input ? { body: JSON.stringify(input) } : {}),
    });
  const command = async (uid: string, input: Record<string, unknown>) => {
    const response = await api(uid, '/commands', { id: crypto.randomUUID(), ...input });
    assert.equal(response.status, 200, await response.clone().text());
    return response.json() as Promise<{ id: string; result: string; room_id: string }>;
  };
  const grant = async (uid: string, permissions: string[]) => {
    await DB.prepare('INSERT INTO users(firebase_uid) VALUES (?) ON CONFLICT DO NOTHING')
      .bind(uid)
      .run();
    for (const permission of permissions)
      await DB.prepare('INSERT INTO user_permissions VALUES (?,?) ON CONFLICT DO NOTHING')
        .bind(uid, permission)
        .run();
  };
  const wire = async (uid: string, frames: RequestFrame[], client = crypto.randomUUID()) => {
    const response = await mf.dispatchFetch('https://backend/chat/sync', {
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
            clientId: client,
            schemaVersion: schema.version,
            logEpoch: (await storage.getPartitionLogEpoch(chatPartition)) ?? '',
          },
          ...frames,
        ],
      }),
    });
    assert.equal(response.status, 200, await response.clone().text());
    return decodeMessage(new Uint8Array(await response.arrayBuffer())).frames;
  };
  const push = (
    tableName: string,
    values: Record<string, RowValue>,
    commit = crypto.randomUUID(),
  ): RequestFrame => {
    const table = schema.tables.find((table) => table.name === tableName)!;
    return {
      type: 'PUSH_COMMIT',
      clientCommitId: commit,
      clientSeq: 0,
      operations: [
        {
          table: tableName,
          rowId: String(values.id),
          op: 'upsert',
          payload: encodeSparseRow(
            table.columns,
            0,
            table.columns.map((col) => values[col.name] ?? null),
          ),
        },
      ],
    };
  };
  const pull = (uid: string, scopes: Record<string, string>, cursor = -1) =>
    wire(uid, [
      {
        type: 'PULL_HEADER',
        limitCommits: 100,
        limitSnapshotRows: 100,
        maxSnapshotPages: 4,
        accept: 1,
        cursor,
        registrationDigest: registrationDigest([scopes]),
        echoDigest: new Uint8Array(),
      },
      { type: 'UNIT', scopes },
      { type: 'PROGRESS', id: unitId(scopes), cursor },
    ]);
  const rows = (frames: Awaited<ReturnType<typeof wire>>) =>
    frames.flatMap((frame) =>
      frame.type === 'SEGMENT_INLINE'
        ? decodeRowsSegment(frame.payload)
            .blocks.flat()
            .map((row) => row.values)
        : [],
    );
  await drain();

  await t.test(
    'first chat pull sees the installation grant and a later pull sees revocation',
    async () => {
      const uid = 'first-chat-pull';
      const scopes = { room_id: ownRoom(uid) };
      assert.ok(
        (await pull(uid, scopes)).some((f) => f.type === 'SUB_START' && f.status === 'active'),
      );
      await DB.prepare("DELETE FROM user_permissions WHERE user_uid=? AND permission='chat:view'")
        .bind(uid)
        .run();
      assert.ok(
        (await pull(uid, scopes)).some((f) => f.type === 'SUB_START' && f.status === 'revoked'),
      );
    },
  );

  await t.test('socket sends apply without an HTTP sync or scheduled drain', async () => {
    await storage.migrateSchema(compileSchema(currentSchema));
    const uid = 'socket-chat-sender';
    await grant(uid, ['chat:view']);
    const before = await storage.getRow(adminChatPartition, 'admin_chat_revision', 'chats');
    const id = crypto.randomUUID();
    const clientId = 'socket-chat-client';
    const upgraded = await mf.dispatchFetch(`https://backend/chat/realtime?clientId=${clientId}`, {
      headers: { authorization: `Bearer ${await token(uid)}`, upgrade: 'websocket' },
    });
    assert.equal(upgraded.status, 101);
    const socket = upgraded.webSocket!;
    try {
      let scopeRefreshes = 0;
      socket.addEventListener('message', (event) => {
        if (typeof event.data === 'string' && JSON.parse(event.data).event === 'scopes')
          scopeRefreshes++;
      });
      const hello = new Promise<void>((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('Chat socket hello timed out')), 10_000);
        socket.addEventListener('message', (event) => {
          if (typeof event.data === 'string' && JSON.parse(event.data).event === 'hello') {
            clearTimeout(timer);
            resolve();
          }
        });
      });
      socket.accept();
      await hello;
      // A read-only socket round must not broadcast a host permission-change event.
      const reply = new Promise<void>((resolve, reject) => {
        let response = new Uint8Array();
        const timer = setTimeout(() => reject(new Error('Socket read timed out')), 10_000);
        socket.addEventListener('message', (event) => {
          if (typeof event.data !== 'string' && new Uint8Array(event.data)[0] === 1) {
            response = new Uint8Array([...response, ...new Uint8Array(event.data).subarray(1)]);
            try {
              const frames = decodeMessage(response).frames;
              clearTimeout(timer);
              assert.ok(!frames.some((frame) => frame.type === 'ERROR'));
              resolve();
            } catch (error) {
              if (error instanceof assert.AssertionError) {
                clearTimeout(timer);
                reject(error);
              }
              // Response frames may span socket chunks.
            }
          }
        });
      });
      const header: RequestFrame = {
        type: 'REQ_HEADER',
        clientId,
        schemaVersion: schema.version,
        logEpoch: (await storage.getPartitionLogEpoch(chatPartition))!,
      };
      socket.send(
        new Uint8Array([
          1,
          ...encodeMessage({
            wireVersion: PROTOCOL_WIRE_VERSION,
            msgKind: 'request',
            frames: [
              header,
              {
                type: 'PULL_HEADER',
                limitCommits: 100,
                limitSnapshotRows: 100,
                maxSnapshotPages: 4,
                accept: 1,
                cursor: -1,
                registrationDigest: registrationDigest([{ owner_id: uid }]),
                echoDigest: new Uint8Array(),
              },
              { type: 'UNIT', scopes: { owner_id: uid } },
              { type: 'PROGRESS', id: unitId({ owner_id: uid }), cursor: -1 },
            ],
          }),
        ]),
      );
      await reply;
      assert.equal(scopeRefreshes, 0, 'Ordinary traffic must not refresh all sessions');
      const request = encodeMessage({
        wireVersion: PROTOCOL_WIRE_VERSION,
        msgKind: 'request',
        frames: [
          header,
          push('chat_commands', { id, owner_id: uid, kind: 'send', text: 'Socket delivery' }),
        ],
      });
      socket.send(new Uint8Array([1, ...request]));
      // Read the business table directly: no HTTP request may accidentally wake the drain.
      const deadline = Date.now() + 10_000;
      let sent: { text: string; sender_uid: string } | null = null;
      let published = false;
      while (Date.now() < deadline) {
        sent = await DB.prepare('SELECT text,sender_uid FROM chat_messages WHERE id=?')
          .bind(id)
          .first<{ text: string; sender_uid: string }>();
        const projection = await storage.getRow(chatPartition, 'chat_message_rows', id);
        const signal = await storage.getRow(adminChatPartition, 'admin_chat_revision', 'chats');
        published = !!projection && (signal?.serverVersion ?? 0) > (before?.serverVersion ?? 0);
        if (sent && published) break;
        await new Promise((resolve) => setTimeout(resolve, 25));
      }
      assert.deepEqual(sent, { text: 'Socket delivery', sender_uid: uid });
      assert.ok(
        published,
        'Sender projection and admin revision must publish without another request',
      );
    } finally {
      socket.close();
    }
  });

  await t.test(
    'lost HTTP send response can retry through Syncular with the same command ID',
    async () => {
      const uid = 'chat-cross-transport';
      await grant(uid, ['chat:view']);
      const id = crypto.randomUUID();
      const text = 'One message despite a lost acknowledgement';
      assert.equal((await command(uid, { id, kind: 'send', text })).result, 'accepted');
      await wire(uid, [push('chat_commands', { id, owner_id: uid, kind: 'send', text })]);
      await drain();
      assert.equal(
        await DB.prepare('SELECT count(*) AS count FROM chat_messages WHERE id=?')
          .bind(id)
          .first<number>('count'),
        1,
      );
      const receipts = rows(await pull(uid, { owner_id: uid }));
      assert.ok(receipts.some((row) => row[0] === id && row[7] === 'accepted'));
    },
  );

  await t.test(
    'chat identity, permissions, server authorship, validation and retry receipts',
    async () => {
      assert.equal((await mf.dispatchFetch('https://backend/api/chat/room')).status, 401);
      const room = ownRoom('chat-owner');
      assert.equal((await command('chat-owner', { kind: 'open' })).result, 'accepted');
      assert.equal((await command('chat-owner', { kind: 'name', name: 'שם' })).result, 'accepted');
      assert.equal((await command('chat-owner', { kind: 'open' })).room_id, room);
      assert.equal((await api('chat-other', `/rooms/${room}/messages`)).status, 403);
      assert.equal((await api('chat-owner', '/rooms')).status, 403);
      for (const input of [
        { kind: 'send', text: 'a', sender_uid: 'admin' },
        { kind: 'send', text: 'a', sent_at: 1 },
        { kind: 'send', text: 'a', room_id: ownRoom('chat-other') },
        { kind: 'send', text: ' ' },
        { kind: 'send', text: 'x'.repeat(4001) },
        { kind: 'send', text: 'a\u0000b' },
        { kind: 'claim', legacy_id: 'bad/key' },
      ])
        assert.equal(
          (await api('chat-owner', '/commands', { id: crypto.randomUUID(), ...input })).status,
          400,
        );
      const id = crypto.randomUUID();
      const sent = await command('chat-owner', { id, kind: 'send', text: 'שלום 🚑\nhello' });
      assert.equal(sent.result, 'accepted');
      assert.deepEqual(
        await command('chat-owner', { id, kind: 'send', text: 'שלום 🚑\nhello' }),
        sent,
      );
      assert.deepEqual(
        await Promise.all([
          command('chat-owner', { id, kind: 'send', text: 'שלום 🚑\nhello' }),
          command('chat-owner', { id, kind: 'send', text: 'שלום 🚑\nhello' }),
        ]),
        [sent, sent],
      );
      assert.equal(
        (await api('chat-owner', '/commands', { id, kind: 'send', text: 'changed' })).status,
        409,
      );
      const actual = await DB.prepare(
        'SELECT sender_kind,sender_uid,sent_at FROM chat_messages WHERE id=?',
      )
        .bind(id)
        .first();
      assert.equal(actual!.sender_uid, 'chat-owner');
      assert.equal(actual!.sender_kind, 'installation');
      assert.ok(Number(actual!.sent_at) > Date.now() - 60_000);
      await grant('chat-reader', ['chat:view_all']);
      assert.equal((await api('chat-reader', `/rooms/${room}/messages`)).status, 200);
      const deniedReply = {
        id: crypto.randomUUID(),
        kind: 'reply',
        room_id: room,
        text: 'not allowed',
      };
      assert.equal((await command('chat-reader', deniedReply)).result, 'forbidden');
      assert.equal(
        (await command('chat-reader', { kind: 'delete', room_id: room })).result,
        'forbidden',
      );
      await grant('chat-admin', ['chat:view_all', 'chat:reply', 'chat:delete']);
      for (const sender_uid of [null, 'admin', 'another-admin'])
        assert.equal(
          (
            await api('chat-admin', '/commands', {
              id: crypto.randomUUID(),
              kind: 'reply',
              room_id: room,
              text: 'spoofed',
              sender_uid,
            })
          ).status,
          400,
        );
      const reply = await command('chat-admin', { kind: 'reply', room_id: room, text: 'reply' });
      assert.equal((await command('chat-reader', deniedReply)).result, 'forbidden');
      assert.deepEqual(
        await DB.prepare(
          'SELECT sender_kind,sender_uid,legacy_sender,legacy_key FROM chat_messages WHERE id=?',
        )
          .bind(reply.id)
          .first(),
        { sender_kind: 'admin', sender_uid: 'chat-admin', legacy_sender: null, legacy_key: null },
      );
      await DB.prepare(
        "DELETE FROM user_permissions WHERE user_uid='chat-owner' AND permission='chat:view'",
      ).run();
      assert.equal((await api('chat-owner', '/room')).status, 403);
      assert.equal(
        (await command('chat-owner', { kind: 'send', text: 'revoked' })).result,
        'forbidden',
      );
      assert.ok(
        (await pull('chat-owner', { room_id: room })).some(
          (frame) => frame.type === 'SUB_START' && frame.status === 'revoked',
        ),
      );
      await grant('chat-owner', ['chat:view']);
      const failedId = crypto.randomUUID();
      await DB.prepare(`CREATE TRIGGER fail_chat_insert BEFORE INSERT ON chat_messages
        WHEN NEW.sender_uid='chat-rollback' BEGIN SELECT RAISE(ABORT,'injected_failure'); END`).run();
      try {
        assert.equal(
          (
            await api('chat-rollback', '/commands', {
              id: failedId,
              kind: 'send',
              text: 'rollback',
            })
          ).status,
          500,
        );
        assert.equal(
          await DB.prepare('SELECT id FROM chat_operations WHERE id=?').bind(failedId).first(),
          null,
        );
        assert.equal(
          await DB.prepare("SELECT id FROM chat_rooms WHERE owner_uid='chat-rollback'").first(),
          null,
        );
      } finally {
        await DB.prepare('DROP TRIGGER fail_chat_insert').run();
      }
    },
  );

  await t.test(
    'offline sync submissions are private, authority writes rejected, deletes and purge never resurrect',
    async () => {
      const owner = 'chat-offline';
      const id = crypto.randomUUID();
      const values = {
        id,
        owner_id: owner,
        kind: 'send',
        text: 'offline',
        result: 'forged-accepted',
      };
      const frame = push('chat_commands', values);
      const client = crypto.randomUUID();
      const result = await wire(owner, [frame], client);
      assert.ok(result.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'applied'));
      await drain();
      const cached = await wire(owner, [frame], client);
      assert.ok(cached.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'cached'));
      await drain();
      assert.equal(
        (await DB.prepare('SELECT count(*) n FROM chat_messages WHERE id=?').bind(id).first())!.n,
        1,
      );
      assert.ok(rows(await pull(owner, { room_id: ownRoom(owner) })).some((row) => row[0] === id));
      assert.ok(
        rows(await pull(owner, { owner_id: owner })).some(
          (row) => row[0] === id && row.includes('accepted') && !row.includes('offline'),
        ),
      );
      const forbidden = await pull('chat-intruder', { room_id: ownRoom(owner) });
      assert.ok(
        forbidden.some((frame) => frame.type === 'SUB_START' && frame.status === 'revoked'),
      );
      assert.equal(rows(forbidden).length, 0);
      for (const [table, values] of [
        [
          'chat_commands',
          { id: crypto.randomUUID(), owner_id: owner, kind: 'send', text: 'stolen' },
        ],
        [
          'chat_message_rows',
          {
            id,
            room_id: ownRoom(owner),
            text: 'edited',
            sender_kind: 'admin',
            sender_uid: 'chat-admin',
            sent_at: 0,
          },
        ],
      ] as const) {
        const rejected = await wire(table === 'chat_commands' ? 'chat-intruder' : 'chat-admin', [
          push(table, values),
        ]);
        assert.ok(
          rejected.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'rejected'),
        );
      }
      const cursor = await storage.getMaxCommitSeq(chatPartition);
      assert.equal(
        (await command('chat-admin', { kind: 'delete', room_id: ownRoom(owner) })).result,
        'accepted',
      );
      await drain();
      const deleted = await DB.prepare('SELECT deleted_by,deleted_at FROM chat_messages WHERE id=?')
        .bind(id)
        .first();
      assert.equal(deleted!.deleted_by, 'chat-admin');
      assert.ok(deleted!.deleted_at);
      assert.ok(!rows(await pull(owner, { room_id: ownRoom(owner) })).some((row) => row[0] === id));
      const delta = await pull(owner, { room_id: ownRoom(owner) }, cursor);
      assert.ok(
        delta.some(
          (frame) =>
            frame.type === 'COMMIT' &&
            frame.changes.some((change) => change.rowId === id && change.op === 'delete'),
        ),
        'existing replica receives a message tombstone',
      );
      await DB.prepare('UPDATE chat_messages SET deleted_at=? WHERE id=?')
        .bind(Date.now() - 31 * 86400_000, id)
        .run();
      await purgeChat(DB);
      // Age the fixture, then run pruning through the actual serialized DO path.
      await DB.prepare('UPDATE sync_commits SET created_at_ms=? WHERE partition=?')
        .bind(Date.now() - 31 * 86400_000, chatPartition)
        .run();
      await drain();
      // Delayed legacy outbox events, and an old operation under a new client ID.
      await DB.prepare("INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',?)")
        .bind(id)
        .run();
      await drain();
      assert.equal(
        await DB.prepare('SELECT id FROM chat_messages WHERE id=?').bind(id).first(),
        null,
      );
      const resurrect = await wire('chat-admin', [
        push('chat_message_rows', {
          id,
          room_id: ownRoom(owner),
          text: 'stale body',
          sender_kind: 'admin',
          sender_uid: 'chat-admin',
          sent_at: 1,
        }),
      ]);
      assert.ok(
        resurrect.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'rejected'),
      );
      assert.equal(
        (await command(owner, { id, kind: 'send', text: 'offline' })).result,
        'accepted',
      );
      await drain();
      assert.equal(
        await DB.prepare('SELECT id FROM chat_messages WHERE id=?').bind(id).first(),
        null,
      );
      assert.ok(!rows(await pull(owner, { room_id: ownRoom(owner) })).some((row) => row[0] === id));
    },
  );

  await t.test(
    'published history claims rescope atomically over HTTP and sync, without leaking or duplicating history',
    async () => {
      for (const transport of ['http', 'sync']) {
        const identity = `published-${transport}`;
        const owner = `claim-${transport}`;
        const legacyRoom = `legacy:${await chatHash(identity)}`;
        const room = ownRoom(owner);
        const plan = prepareChatIngestion({
          [identity]: {
            Name: 'Published history',
            a: { sender: identity, msg: 'private installation history', time: 123 },
            b: { sender: 'admin', msg: 'private admin history' },
          },
        });
        await DB.batch(plan.statements.map((s) => DB.prepare(s.sql).bind(...s.params)));
        await drain();
        const original = rows(await pull('chat-admin', { room_id: legacyRoom })).filter(
          (row) => row[1] === legacyRoom,
        );
        assert.equal(original.length, 2, 'history is published before claim');
        const ids = original.map((row) => String(row[0])).sort();
        const cursor = await storage.getMaxCommitSeq(chatPartition);

        const claim = { id: crypto.randomUUID(), kind: 'claim', legacy_id: identity };
        if (transport === 'http') {
          assert.equal((await command(owner, claim)).result, 'accepted');
        } else {
          const result = await wire(owner, [push('chat_commands', { ...claim, owner_id: owner })]);
          assert.ok(
            result.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'applied'),
          );
        }
        await drain();
        assert.equal(
          (await DB.prepare('SELECT result FROM chat_operations WHERE id=?')
            .bind(claim.id)
            .first())!.result,
          'accepted',
        );
        const current = rows(await pull(owner, { room_id: room })).filter((row) =>
          ids.includes(String(row[0])),
        );
        assert.deepEqual(
          current.sort((a, b) => String(a[0]).localeCompare(String(b[0]))),
          original
            .map((row) => row.map((value, index) => (index === 1 ? room : value)))
            .sort((a, b) => String(a[0]).localeCompare(String(b[0]))),
          'same message IDs, content, historical sender UIDs and times in the new scope',
        );
        assert.equal(rows(await pull('chat-admin', { room_id: legacyRoom })).length, 0);
        const oldDelta = await pull('chat-admin', { room_id: legacyRoom }, cursor);
        const oldChanges = oldDelta.flatMap((frame) =>
          frame.type === 'COMMIT' ? frame.changes : [],
        );
        for (const id of ids)
          assert.ok(oldChanges.some((change) => change.rowId === id && change.op === 'delete'));
        assert.ok(
          oldChanges.every((change) => change.op === 'delete'),
          'old scope gets only tombstones',
        );
        const newDelta = await pull(owner, { room_id: room }, cursor);
        const newChanges = newDelta.flatMap((frame) =>
          frame.type === 'COMMIT' ? frame.changes : [],
        );
        for (const id of ids)
          assert.ok(newChanges.some((change) => change.rowId === id && change.op === 'upsert'));
        for (const id of ids) {
          const removed = oldDelta.find(
            (frame) =>
              frame.type === 'COMMIT' && frame.changes.some((change) => change.rowId === id),
          );
          const added = newDelta.find(
            (frame) =>
              frame.type === 'COMMIT' && frame.changes.some((change) => change.rowId === id),
          );
          assert.ok(removed?.type === 'COMMIT' && added?.type === 'COMMIT');
          assert.equal(removed.commitSeq, added.commitSeq, 'scope move is one atomic sync commit');
        }
        for (const [uid, scope] of [
          [owner, legacyRoom],
          ['claim-intruder', room],
        ]) {
          const denied = await pull(uid!, { room_id: scope! });
          assert.ok(
            denied.some((frame) => frame.type === 'SUB_START' && frame.status === 'revoked'),
          );
          assert.equal(rows(denied).length, 0);
          assert.ok(denied.every((frame) => frame.type !== 'COMMIT' || frame.changes.length === 0));
          assert.equal((await api(uid!, `/rooms/${scope}/messages`)).status, 403);
        }
        assert.equal(
          rows(await pull('claim-intruder', { room_id: ownRoom('claim-intruder') })).length,
          0,
        );
        assert.equal((await api('chat-admin', `/rooms/${legacyRoom}/messages`)).status, 403);
        const visible = await api(owner, `/rooms/${room}/messages`);
        assert.equal(((await visible.json()) as { messages: unknown[] }).messages.length, 2);
        assert.equal(
          (await command(owner, claim)).result,
          'accepted',
          'same operation is idempotent',
        );
        assert.equal(
          (
            await command('claim-intruder', {
              kind: 'claim',
              legacy_id: identity,
            })
          ).result,
          'claim_unavailable',
        );
        // Delayed duplicate events must read current authority, never move back.
        await DB.batch(
          ids.map((id) =>
            DB.prepare(
              "INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',?)",
            ).bind(id),
          ),
        );
        await drain();
        assert.equal(rows(await pull('chat-admin', { room_id: legacyRoom })).length, 0);
        assert.deepEqual(
          rows(await pull(owner, { room_id: room }))
            .filter((row) => ids.includes(String(row[0])))
            .map((row) => String(row[0]))
            .sort(),
          ids,
        );
        assert.equal(
          (await DB.prepare('SELECT count(*) n FROM chat_messages WHERE room_id=?')
            .bind(room)
            .first())!.n,
          2,
        );
        assert.equal((await DB.prepare('SELECT count(*) n FROM chat_sync_outbox').first())!.n, 0);
      }
    },
  );

  await t.test(
    'legacy imports classify historical admins; atomic first claim, same-UID limit and idempotent reimport',
    async () => {
      const input = {
        retained: {
          Name: 'Legacy',
          SeenByAdmin: false,
          LastSent: 123,
          a: { sender: 'retained', msg: 'old', time: 123 },
          b: { sender: 'admin', msg: 'history', WhatsApp: true },
        },
        nameOnly: { Name: 'Name only' },
      };
      const plan = prepareChatIngestion(input);
      assert.deepEqual(plan.summary, { rooms: 2, messages: 2, missingTimes: 1 });
      const apply = () =>
        DB.batch(
          plan.statements.map((statement) => DB.prepare(statement.sql).bind(...statement.params)),
        );
      await apply();
      await apply();
      const historicalAdmin = await DB.prepare(
        "SELECT sender_uid,sent_at,sender_kind,text FROM chat_messages WHERE legacy_key='b' AND room_id=?",
      )
        .bind(`legacy:${await chatHash('retained')}`)
        .first();
      assert.deepEqual(historicalAdmin, {
        sender_uid: null,
        sent_at: null,
        sender_kind: 'admin',
        text: 'history',
      });
      const results = await Promise.all(
        ['claim-first', 'claim-second'].map((uid) =>
          command(uid, { kind: 'claim', legacy_id: 'retained' }),
        ),
      );
      assert.equal(results.filter((row) => row.result === 'accepted').length, 1);
      assert.equal(results.filter((row) => row.result === 'claim_unavailable').length, 1);
      const winner = results[0]!.result === 'accepted' ? 'claim-first' : 'claim-second';
      assert.equal(
        (await command(winner, { kind: 'claim', legacy_id: 'nameOnly' })).result,
        'claim_unavailable',
      );
      assert.equal(
        (await command('claim-name-only', { kind: 'claim', legacy_id: 'nameOnly' })).result,
        'accepted',
      );
      assert.deepEqual(
        await DB.prepare(
          "SELECT name,last_sent_at FROM chat_rooms WHERE owner_uid='claim-name-only'",
        ).first(),
        { name: 'Name only', last_sent_at: null },
      );
      const own = await api(winner, `/rooms/${ownRoom(winner)}/messages`);
      assert.equal(((await own.json()) as { messages: unknown[] }).messages.length, 2);
      await drain();
      assert.ok(
        rows(await pull(winner, { room_id: ownRoom(winner) })).some(
          (row) => row[2] === 'history' && row[3] === 'admin' && row[4] === null,
        ),
      );
      assert.equal(
        (await DB.prepare('SELECT count(*) n FROM chat_rooms WHERE owner_uid=?')
          .bind(winner)
          .first())!.n,
        1,
      );
      assert.ok(
        await DB.prepare('SELECT 1 FROM chat_claims WHERE legacy_hash=?')
          .bind(await chatHash('retained'))
          .first(),
      );
      await command('chat-admin', { kind: 'delete', room_id: ownRoom(winner) });
      await DB.prepare('UPDATE chat_messages SET deleted_at=? WHERE room_id=?')
        .bind(Date.now() - 31 * 86400_000, ownRoom(winner))
        .run();
      await purgeChat(DB);
      await apply();
      await drain();
      assert.equal(
        (await DB.prepare('SELECT count(*) n FROM chat_messages WHERE room_id=?')
          .bind(ownRoom(winner))
          .first())!.n,
        0,
      );
      assert.throws(() =>
        prepareChatIngestion({ invalid: { a: { sender: 'x', msg: 'x', surprise: true } } }),
      );
      for (const sender of ['unexpected', 'Admin', '', ' admin '])
        assert.throws(
          () => prepareChatIngestion({ retained: { a: { sender, msg: 'history' } } }),
          /Unknown legacy sender/,
        );
      const changed = prepareChatIngestion({
        ...input,
        retained: { ...input.retained, Name: 'Changed' },
      });
      await assert.rejects(
        DB.batch(changed.statements.map((s) => DB.prepare(s.sql).bind(...s.params))),
        /legacy_source_changed/,
      );
    },
  );

  await t.test('chat keyset pagination and bounded rate limit', async () => {
    await command('chat-pages', { kind: 'open' });
    await DB.batch(
      Array.from({ length: 55 }, (_, n) =>
        DB.prepare(`INSERT INTO chat_messages
      (id,room_id,text,sender_kind,sender_uid,sent_at) VALUES(?,?,?,'installation','chat-pages',123)`).bind(
          `page-${String(n).padStart(3, '0')}`,
          ownRoom('chat-pages'),
          'page',
        ),
      ),
    );
    const first = (await (
      await api('chat-pages', `/rooms/${ownRoom('chat-pages')}/messages`)
    ).json()) as { messages: { id: string }[]; next: unknown };
    assert.equal(first.messages.length, 50);
    const second = (await (
      await api(
        'chat-pages',
        `/rooms/${ownRoom('chat-pages')}/messages?after=${encodeURIComponent(JSON.stringify(first.next))}`,
      )
    ).json()) as { messages: { id: string }[]; next: unknown };
    assert.equal(second.messages.length, 5);
    assert.equal(second.next, null);
    assert.equal(new Set([...first.messages, ...second.messages].map((row) => row.id)).size, 55);
    await DB.batch(
      Array.from({ length: 30 }, () =>
        DB.prepare('INSERT INTO chat_operations VALUES(?,?,?,?,?)').bind(
          crypto.randomUUID(),
          'chat-rate',
          'test',
          'accepted',
          Date.now(),
        ),
      ),
    );
    assert.equal(
      (await command('chat-rate', { kind: 'send', text: 'too fast' })).result,
      'rate_limited',
    );
  });

  await t.test('admin alerts are generic and recheck app and grants at delivery', async () => {
    const admin = 'chat-alert-admin';
    await grant(admin, ['chat:view_all']);
    const installation = crypto.randomUUID();
    const register = async (app: string) =>
      mf.dispatchFetch(`https://backend/api/devices/${installation}`, {
        method: 'PUT',
        headers: {
          authorization: `Bearer ${await token(admin)}`,
          'content-type': 'application/json',
        },
        body: JSON.stringify({ token: 'admin-alert-token', app }),
      });
    assert.equal((await register('unknown')).status, 400);
    assert.equal((await register('mymada')).status, 200);
    assert.equal((await register('admin')).status, 200);
    await DB.prepare(
      'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
    )
      .bind(admin, crypto.randomUUID(), 'other-client', Date.now())
      .run();
    const env = {
      DB,
      FIREBASE_PROJECT_ID: 'test-project',
      FIREBASE_SERVICE_ACCOUNT: serviceAccount,
    };
    const sent: unknown[] = [];
    const fetcher: typeof fetch = async (input, init) => {
      const url = input instanceof Request ? input.url : input.toString();
      if (url === 'https://oauth2.googleapis.com/token')
        return Response.json({ access_token: 'mock', expires_in: 3600 });
      sent.push(JSON.parse(init!.body as string).message);
      return Response.json({ name: 'ok' });
    };
    const send = () =>
      applyChatCommand(DB, 'chat-alert-owner', {
        id: crypto.randomUUID(),
        kind: 'send',
        text: 'private',
      });
    await send();
    await deliverChatNotifications(env, fetcher);
    assert.deepEqual(sent, [
      {
        token: 'admin-alert-token',
        data: { event: 'admin_chat' },
        android: { ttl: '3600s', collapse_key: 'admin_chat' },
      },
    ]);
    await send();
    assert.equal((await register('mymada')).status, 200);
    await deliverChatNotifications(env, fetcher);
    assert.equal(sent.length, 1);
    assert.equal((await register('admin')).status, 200);
    await send();
    await DB.prepare("DELETE FROM user_permissions WHERE user_uid=? AND permission='chat:view_all'")
      .bind(admin)
      .run();
    await deliverChatNotifications(env, fetcher);
    assert.equal(sent.length, 1);
    await DB.prepare('DELETE FROM user_devices WHERE user_uid=?').bind(admin).run();
  });
  await t.test(
    'admin reply queues once; FCM retries and rotation are independent of chat identity',
    async () => {
      await applyChatCommand(DB, 'chat-push', { id: crypto.randomUUID(), kind: 'open' });
      const installation = crypto.randomUUID();
      await DB.prepare(
        'INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at) VALUES (?,?,?,?)',
      )
        .bind('chat-push', installation, 'before-rotation', Date.now())
        .run();
      await DB.prepare(
        "INSERT INTO user_devices(user_uid,installation_id,fcm_token,updated_at,app) VALUES (?,?,?,?,'admin')",
      )
        .bind('chat-push', crypto.randomUUID(), 'admin-same-owner', Date.now())
        .run();
      const id = crypto.randomUUID();
      await applyChatCommand(DB, 'chat-admin', {
        id,
        kind: 'reply',
        room_id: ownRoom('chat-push'),
        text: 'private body',
      });
      await applyChatCommand(DB, 'chat-admin', {
        id,
        kind: 'reply',
        room_id: ownRoom('chat-push'),
        text: 'private body',
      });
      assert.equal(
        (await DB.prepare('SELECT count(*) n FROM chat_notifications WHERE message_id=?')
          .bind(id)
          .first())!.n,
        1,
      );
      // Use the same local mock seam as activation delivery; never call real OAuth/FCM.
      await DB.prepare(
        'UPDATE chat_notifications SET completed_at=NULL,attempts=0,lease_until=0,next_attempt_at=0 WHERE message_id=?',
      )
        .bind(id)
        .run();
      let sends = 0;
      const fetcher: typeof fetch = async (input, init) => {
        const url = input instanceof Request ? input.url : input.toString();
        if (url === 'https://oauth2.googleapis.com/token')
          return Response.json({ access_token: 'mock', expires_in: 3600 });
        assert.match(url, /^https:\/\/fcm.googleapis.com\//);
        assert.equal(typeof init!.body, 'string');
        const body = JSON.parse(init!.body as string);
        assert.equal(body.message.data.message_id, id);
        assert.ok(!JSON.stringify(body).includes('private body'));
        sends++;
        if (sends === 1) return Response.json({}, { status: 503 });
        await DB.prepare('UPDATE user_devices SET fcm_token=? WHERE installation_id=?')
          .bind('rotated', installation)
          .run();
        return Response.json(
          {
            error: {
              details: [
                {
                  '@type': 'type.googleapis.com/google.firebase.fcm.v1.FcmError',
                  errorCode: 'UNREGISTERED',
                },
              ],
            },
          },
          { status: 404 },
        );
      };
      const env = {
        DB,
        FIREBASE_PROJECT_ID: 'test-project',
        FIREBASE_SERVICE_ACCOUNT: serviceAccount,
      };
      await deliverChatNotifications(env, fetcher);
      assert.equal(
        (await DB.prepare('SELECT completed_at FROM chat_notifications WHERE message_id=?')
          .bind(id)
          .first())!.completed_at,
        null,
      );
      await DB.prepare('UPDATE chat_notifications SET next_attempt_at=0 WHERE message_id=?')
        .bind(id)
        .run();
      await deliverChatNotifications(env, fetcher);
      assert.equal(
        (await DB.prepare('SELECT outcome FROM chat_notifications WHERE message_id=?')
          .bind(id)
          .first())!.outcome,
        'unregistered_preserved',
      );
      assert.equal(
        (await DB.prepare('SELECT fcm_token FROM user_devices WHERE installation_id=?')
          .bind(installation)
          .first())!.fcm_token,
        'rotated',
      );
      assert.equal((await command('chat-push', { kind: 'open' })).room_id, ownRoom('chat-push'));
    },
  );
}
