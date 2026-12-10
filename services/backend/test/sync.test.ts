import assert from 'node:assert/strict';
import { test } from 'node:test';
import { readFile } from 'node:fs/promises';
import { Miniflare, Response as MiniflareResponse, type WorkerOptions } from 'miniflare';
import { exportJWK, generateKeyPair, SignJWT } from 'jose';
import { decodeMessage, decodeRowsSegment, encodeMessage, encodeSparseRow, PROTOCOL_WIRE_VERSION, registrationDigest, unitId, type RequestFrame } from '@syncular/core';
import { compileSchema, D1ServerStorage } from '@syncular/server';
import { schema } from '../src/schema.ts';

test('built Worker isolates two identities through real D1 and Durable Object coordination', async () => {
  const { publicKey, privateKey } = await generateKeyPair('RS256');
  const jwk = { ...await exportJWK(publicKey), kid: 'test-key', alg: 'RS256', use: 'sig' };
  const worker: WorkerOptions['config'] = JSON.parse(
    await readFile('.cloudflare/output/v1/workers/default/worker.config.json', 'utf8'),
  );
  const mf = new Miniflare({
    workers: [{
      config: {
        ...worker,
        env: { ...worker.env, FIREBASE_PROJECT_ID: { type: 'text', value: 'test-project' } },
        manifest: {
          mainModule: 'index.js',
          modules: {
            'index.js': { type: 'esm', contents: await readFile('.cloudflare/output/v1/workers/default/bundle/index.js', 'utf8') },
          },
        },
      },
      dev: {
        outboundService: {
          type: 'fetcher',
          handler: async request => {
            assert.equal(request.url, 'https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com');
            return MiniflareResponse.json({ keys: [jwk] });
          },
        },
      },
    }],
  });
  try {
    const db = await mf.getD1Database('DB');
    const storage = new D1ServerStorage(db);
    const compiled = compileSchema(schema);
    assert.equal((await storage.migrateSchema(compiled)).complete, true);
    assert.equal((await storage.migrateSchema(compiled)).complete, true);
    await storage.touchPartition('synthetic-v1', 0, 'test-epoch');
    const token = (sub: string) => new SignJWT({ auth_time: Math.floor(Date.now() / 1000) })
      .setProtectedHeader({ alg: 'RS256', kid: 'test-key' })
      .setSubject(sub).setAudience('test-project').setIssuer('https://securetoken.google.com/test-project')
      .setIssuedAt().setExpirationTime('1h').sign(privateKey);
    const alice = await token('alice'), bob = await token('bob');
    const send = async (bearer: string, clientId: string, frames: RequestFrame[]) => {
      const bytes = encodeMessage({
        wireVersion: PROTOCOL_WIRE_VERSION, msgKind: 'request',
        frames: [{ type: 'REQ_HEADER', clientId, schemaVersion: 1, logEpoch: 'test-epoch' }, ...frames],
      });
      return mf.dispatchFetch('https://backend/sync', {
        method: 'POST',
        headers: {
          authorization: `Bearer ${bearer}`, 'content-type': 'application/vnd.syncular.sync.v2',
          'x-syncular-actor': 'bob', 'x-syncular-partition': 'production',
          'x-syncular-context': 'Infinity', 'x-syncular-admin-actions': '1',
        },
        body: bytes,
      });
    };
    const push = (owner: string, rowId: string, text: string): RequestFrame => ({
      type: 'PUSH_COMMIT', clientCommitId: crypto.randomUUID(), clientSeq: 0,
      operations: [{
        table: 'private_notes', rowId, op: 'upsert',
        payload: encodeSparseRow(schema.tables[0]!.columns, 0, [rowId, owner, text]),
      }],
    });
    const frames = async (response: Awaited<ReturnType<typeof send>>) => {
      assert.equal(response.status, 200, await response.clone().text());
      const message = decodeMessage(new Uint8Array(await response.arrayBuffer()));
      assert.equal(message.msgKind, 'response');
      return message.frames;
    };
    assert.equal((await send('forged', 'bad-client', [push('alice', 'bad', 'invalid')])).status, 401);
    const own = await frames(await send(alice, 'alice-1', [push('alice', 'a', 'שלום 🚑')]));
    assert.ok(own.some(frame => frame.type === 'PUSH_RESULT' && frame.status === 'applied'));
    const other = await frames(await send(bob, 'bob-1', [push('bob', 'b', 'private')]));
    assert.ok(other.some(frame => frame.type === 'PUSH_RESULT' && frame.status === 'applied'));
    for (const [client, owner, id] of [['forge', 'bob', 'forged'], ['overwrite', 'alice', 'b']]) {
      const rejected = await frames(await send(alice, client!, [push(owner!, id!, 'stolen')]));
      assert.ok(rejected.some(frame => frame.type === 'PUSH_RESULT' && frame.status === 'rejected'));
    }
    const deleted = await frames(await send(alice, 'delete-other', [{
      type: 'PUSH_COMMIT', clientCommitId: 'delete-other', clientSeq: 0,
      operations: [{ table: 'private_notes', rowId: 'b', op: 'delete' }],
    }]));
    assert.ok(deleted.some(frame => frame.type === 'PUSH_RESULT' && frame.status === 'rejected'));
    const pull = (owner: string): RequestFrame[] => [
      {
        type: 'PULL_HEADER', limitCommits: 100, limitSnapshotRows: 100,
        maxSnapshotPages: 4, accept: 1, cursor: -1,
        registrationDigest: registrationDigest([{ owner_id: owner }]), echoDigest: new Uint8Array(),
      },
      { type: 'UNIT', scopes: { owner_id: owner } },
      { type: 'PROGRESS', id: unitId({ owner_id: owner }), cursor: -1 },
    ];
    for (const [bearer, owner, expected] of [
      [alice, 'alice', ['a', 'alice', 'שלום 🚑']],
      [bob, 'bob', ['b', 'bob', 'private']],
    ] as const) {
      const result = await frames(await send(bearer, `${owner}-reader`, pull(owner)));
      const rows = result.flatMap(frame => frame.type === 'SEGMENT_INLINE'
        ? decodeRowsSegment(frame.payload).blocks.flat().map(row => row.values) : []);
      assert.deepEqual(rows, [expected]);
    }
    const denied = await frames(await send(alice, 'intruder', pull('bob')));
    assert.ok(denied.some(frame => frame.type === 'SUB_START' && frame.status === 'revoked'));
    assert.ok(!denied.some(frame => ['SEGMENT_INLINE', 'SEGMENT_REF', 'COMMIT'].includes(frame.type)));
    assert.equal((await send(alice, 'wildcard', pull('*'))).status, 400);
    assert.equal((await mf.dispatchFetch('https://backend/setup', { method: 'POST' })).status, 404);
  } finally {
    await mf.dispose();
  }
});
