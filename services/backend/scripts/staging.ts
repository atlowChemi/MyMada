// Explicit, remote acceptance run. Creates/deletes only its own disposable users.
import assert from 'node:assert/strict';
import { writeFile } from 'node:fs/promises';
import { WebSocket } from 'ws';
import {
  decodeMessage,
  decodeRowsSegment,
  encodeMessage,
  encodeSparseRow,
  PROTOCOL_WIRE_VERSION,
  registrationDigest,
  unitId,
  type RequestFrame,
} from '@syncular/core';
import { schema } from '../src/schema.ts';

const origin = process.env.BACKEND_URL ?? '';
const project = process.env.FIREBASE_PROJECT_ID ?? '';
const key = process.env.FIREBASE_API_KEY;
const admin = process.env.FIREBASE_ADMIN_ACCESS_TOKEN;
const journal = process.env.STAGING_IDENTITY_JOURNAL;
assert.ok(
  key && admin && journal && origin && project,
  'Set BACKEND_URL, FIREBASE_PROJECT_ID, FIREBASE_API_KEY, FIREBASE_ADMIN_ACCESS_TOKEN and a private STAGING_IDENTITY_JOURNAL path.',
);
type Identity = { localId: string; idToken: string; refreshToken: string };
const identities: Identity[] = [];
const sockets: WebSocket[] = [];
const run = crypto.randomUUID();
let logEpoch: string | undefined;

async function auth(
  action: string,
  body: object,
  { privileged = false }: { privileged?: boolean } = {},
) {
  const response = await fetch(
    `https://identitytoolkit.googleapis.com/v1/accounts:${action}${privileged ? '' : `?key=${key}`}`,
    {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        ...(privileged ? { authorization: `Bearer ${admin}` } : {}),
      },
      body: JSON.stringify(privileged ? { targetProjectId: project, ...body } : body),
      signal: AbortSignal.timeout(15_000),
    },
  );
  const result = (await response.json()) as Identity & { error?: { message?: string } };
  assert.ok(response.ok, `Firebase ${action}: ${response.status} ${result.error?.message ?? ''}`);
  return result;
}
function pull(owner: string): RequestFrame[] {
  return [
    {
      type: 'PULL_HEADER',
      limitCommits: 100,
      limitSnapshotRows: 100,
      maxSnapshotPages: 4,
      accept: 1,
      cursor: -1,
      registrationDigest: registrationDigest([{ owner_id: owner }]),
      echoDigest: new Uint8Array(),
    },
    { type: 'UNIT', scopes: { owner_id: owner } },
    { type: 'PROGRESS', id: unitId({ owner_id: owner }), cursor: -1 },
  ];
}
function push(owner: string, id: string, text: string): RequestFrame {
  return {
    type: 'PUSH_COMMIT',
    clientCommitId: crypto.randomUUID(),
    clientSeq: 0,
    operations: [
      {
        table: 'private_notes',
        rowId: id,
        op: 'upsert',
        payload: encodeSparseRow(schema.tables[0]!.columns, 0, [id, owner, text]),
      },
    ],
  };
}
function bytes(client: string, frames: RequestFrame[]) {
  return encodeMessage({
    wireVersion: PROTOCOL_WIRE_VERSION,
    msgKind: 'request',
    frames: [
      { type: 'REQ_HEADER', clientId: `${run}-${client}`, schemaVersion: 1, logEpoch },
      ...frames,
    ],
  });
}
async function send(
  identity: Identity,
  client: string,
  frames: RequestFrame[],
  expectedStatus = 200,
) {
  const response = await fetch(`${origin}/sync`, {
    method: 'POST',
    headers: {
      authorization: `Bearer ${identity.idToken}`,
      'content-type': 'application/vnd.syncular.sync.v2',
      'x-syncular-actor': 'forged',
      'x-syncular-context': 'forged',
    },
    body: bytes(client, frames),
    signal: AbortSignal.timeout(20_000),
  });
  assert.equal(response.status, expectedStatus, `Sync ${client}: ${await response.clone().text()}`);
  if (expectedStatus !== 200) return [];
  const message = decodeMessage(new Uint8Array(await response.arrayBuffer()));
  assert.equal(message.msgKind, 'response');
  const header = message.frames.find((frame) => frame.type === 'RESP_HEADER');
  if (header?.type === 'RESP_HEADER') logEpoch = header.logEpoch;
  return message.frames;
}
function waitEvent(
  socket: WebSocket,
  label: string,
  matches: (data: Buffer, binary: boolean) => boolean,
) {
  return new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error(`Staging WebSocket ${label} timed out`));
    }, 60_000);
    const listener = (data: Buffer, binary: boolean) => {
      if (matches(data, binary)) {
        cleanup();
        resolve();
      }
    };
    const error = () => {
      cleanup();
      reject(new Error('Staging WebSocket failed'));
    };
    function cleanup() {
      clearTimeout(timer);
      socket.off('message', listener);
      socket.off('error', error);
    }
    socket.on('message', listener);
    socket.on('error', error);
  });
}
async function connect(identity: Identity, client: string) {
  const socket = new WebSocket(
    `${origin.replace('https:', 'wss:')}/realtime?clientId=${run}-${client}`,
    {
      headers: { authorization: `Bearer ${identity.idToken}` },
    },
  );
  sockets.push(socket);
  await waitEvent(
    socket,
    'hello',
    (data, binary) => !binary && JSON.parse(data.toString()).event === 'hello',
  );
  return socket;
}

try {
  for (let i = 0; i < 2; i++) {
    identities.push(await auth('signUp', { returnSecureToken: true }));
    await writeFile(journal, JSON.stringify({ run, identities }), { mode: 0o600 });
  }
  const [alice, bob] = identities as [Identity, Identity];
  console.log('Created two disposable anonymous Firebase identities.');
  assert.equal((await fetch(`${origin}/api/me`)).status, 401);
  for (const identity of identities) {
    const response: Response = await fetch(`${origin}/api/me`, {
      headers: { authorization: `Bearer ${identity.idToken}` },
    });
    assert.equal(response.status, 200, `API identity: ${await response.clone().text()}`);
    assert.deepEqual(await response.json(), { uid: identity.localId });
  }
  await send(alice, 'acquire', pull(alice.localId));
  assert.ok(logEpoch, 'Server must supply its log epoch.');
  for (const [identity, label] of [
    [alice, 'alice'],
    [bob, 'bob'],
  ] as const) {
    const result = await send(identity, `${label}-writer`, [
      push(identity.localId, `${run}-${label}`, 'שלום 🚑'),
    ]);
    assert.ok(result.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'applied'));
    const snapshot = await send(identity, `${label}-reader`, pull(identity.localId));
    const rows = snapshot.flatMap((frame) =>
      frame.type === 'SEGMENT_INLINE'
        ? decodeRowsSegment(frame.payload)
            .blocks.flat()
            .map((row) => row.values)
        : [],
    );
    assert.deepEqual(rows, [[`${run}-${label}`, identity.localId, 'שלום 🚑']]);
  }
  const denied = await send(alice, 'intruder', pull(bob.localId));
  assert.ok(denied.some((frame) => frame.type === 'SUB_START' && frame.status === 'revoked'));
  assert.ok(
    !denied.some((frame) => ['SEGMENT_INLINE', 'SEGMENT_REF', 'COMMIT'].includes(frame.type)),
  );
  for (const [owner, row] of [
    [bob.localId, `${run}-forged`],
    [alice.localId, `${run}-bob`],
  ]) {
    const result = await send(alice, 'forged-write', [push(owner!, row!, 'forbidden')]);
    assert.ok(result.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'rejected'));
  }
  console.log('Own-data push/pull and cross-user rejection passed.');

  await send(alice, 'alice-reader', pull(alice.localId));
  const socket = await connect(alice, 'alice-reader');
  const live = waitEvent(socket, 'live delta', (data, binary) => binary && data[0] === 0);
  await send(alice, 'live-writer', [push(alice.localId, `${run}-live`, 'live')]);
  await live;
  socket.close();
  await send(alice, 'alice-reader', pull(alice.localId));
  await connect(alice, 'alice-reader');
  const refreshed = await fetch(`https://securetoken.googleapis.com/v1/token?key=${key}`, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'refresh_token', refresh_token: alice.refreshToken }),
  });
  assert.equal(refreshed.status, 200);
  const fresh = (await refreshed.json()) as { id_token: string; refresh_token: string };
  alice.idToken = fresh.id_token;
  alice.refreshToken = fresh.refresh_token;
  assert.ok(
    (await send(alice, 'refreshed-reader', pull(alice.localId))).some(
      (frame) => frame.type === 'SUB_START' && frame.status === 'active',
    ),
  );
  console.log('WebSocket delivery/reconnect and real refresh-token exchange passed.');

  // Remove only this run's synthetic records while the identities can still write.
  for (const [identity, rows] of [
    [alice, ['alice', 'live']],
    [bob, ['bob']],
  ] as const) {
    const result = await send(identity, `cleanup-${identity.localId}`, [
      {
        type: 'PUSH_COMMIT',
        clientCommitId: crypto.randomUUID(),
        clientSeq: 0,
        operations: rows.map((row) => ({
          table: 'private_notes',
          rowId: `${run}-${row}`,
          op: 'delete',
        })),
      },
    ]);
    assert.ok(result.some((frame) => frame.type === 'PUSH_RESULT' && frame.status === 'applied'));
  }
  const idle = sockets.at(-1)!;
  await auth('update', { localId: alice.localId, disableUser: true }, { privileged: true });
  await send(alice, 'disabled', pull(alice.localId), 401);
  await waitEvent(
    idle,
    'idle scope refresh',
    (data, binary) => !binary && JSON.parse(data.toString()).event === 'scopes',
  );
  // An established socket must also reject a sync write after disablement.
  const rejectedRound = waitEvent(idle, 'revoked round', (data, binary) => {
    if (!binary || data[0] !== 1) return false;
    const reply = decodeMessage(new Uint8Array(data.subarray(1)));
    console.log(
      'Revoked socket response:',
      reply.frames.map((frame) =>
        frame.type === 'ERROR'
          ? { type: frame.type, code: frame.code }
          : frame.type === 'PUSH_RESULT'
            ? { type: frame.type, status: frame.status }
            : { type: frame.type },
      ),
    );
    return reply.frames.some(
      (frame) =>
        (frame.type === 'PUSH_RESULT' && frame.status === 'rejected') ||
        (frame.type === 'ERROR' && ['sync.forbidden', 'sync.auth_required'].includes(frame.code)),
    );
  });
  idle.send(
    Buffer.concat([
      Buffer.from([1]),
      Buffer.from(bytes('alice-reader', [push(alice.localId, `${run}-disabled`, 'forbidden')])),
    ]),
  );
  await rejectedRound;
  console.log('Disabled identity denied on HTTP and an already-open WebSocket.');

  await auth(
    'update',
    { localId: bob.localId, validSince: String(Math.floor(Date.now() / 1000)) },
    { privileged: true },
  );
  await send(bob, 'revoked', pull(bob.localId), 401);
  const revokedRefresh = await fetch(`https://securetoken.googleapis.com/v1/token?key=${key}`, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'refresh_token', refresh_token: bob.refreshToken }),
  });
  assert.equal(revokedRefresh.status, 400);
  console.log('Revoked identity denied; its refresh token is rejected.');
  console.log('Staging acceptance passed.');
} finally {
  for (const socket of sockets) socket.terminate();
  const cleanup = await Promise.allSettled(
    identities.map((identity) =>
      auth('delete', { localId: identity.localId }, { privileged: true }),
    ),
  );
  console.log(
    `Deleted ${cleanup.filter((result) => result.status === 'fulfilled').length}/${identities.length} disposable Firebase identities.`,
  );
  if (cleanup.some((result) => result.status === 'rejected')) {
    process.exitCode = 1;
    console.error('Identity cleanup incomplete; use the private identity journal to retry.');
  }
}
