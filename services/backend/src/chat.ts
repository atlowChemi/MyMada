import { batch } from 'reylo';
import { authenticatedRoutes, fail, object, text, uuid } from './http.ts';
import { requireGrant } from './access.ts';
import ensureUser from './queries/users/ensure-user.sql';
import receipt from './queries/chat/receipt.sql';
import startOperation from './queries/chat/start-operation.sql';
import openRoom from './queries/chat/open-room.sql';
import send from './queries/chat/send.sql';
import updateActivity from './queries/chat/update-activity.sql';
import rename from './queries/chat/rename.sql';
import markSeen from './queries/chat/mark-seen.sql';
import deleteMessages from './queries/chat/delete-messages.sql';
import claim from './queries/chat/claim.sql';
import mergeRoom from './queries/chat/merge-room.sql';
import moveMessages from './queries/chat/move-messages.sql';
import retireRoom from './queries/chat/retire-room.sql';
import completeOperation from './queries/chat/complete-operation.sql';
import purgeNotifications from './queries/chat/purge-notifications.sql';
import purgeMessages from './queries/chat/purge-messages.sql';
import getOwnRoom from './queries/chat/own-room.sql';
import listRooms from './queries/chat/list-rooms.sql';
import visibleRoom from './queries/chat/visible-room.sql';
import messages from './queries/chat/messages.sql';

export type ChatCommand = {
  id: string;
  kind: 'open' | 'send' | 'name' | 'claim' | 'reply' | 'delete' | 'seen';
  room_id: string | null;
  text: string | null;
  name: string | null;
  legacy_id: string | null;
};

export function chatCommand(input: unknown): ChatCommand {
  const row = object(input, ['id', 'kind', 'room_id', 'text', 'name', 'legacy_id']);
  if (!uuid.test(text(row.id, 36))) fail(400, 'invalid_id');
  if (!['open', 'send', 'name', 'claim', 'reply', 'delete', 'seen'].includes(String(row.kind)))
    fail(400, 'invalid_kind');
  const kind = row.kind as ChatCommand['kind'];
  const allowed: string[] = {
    open: [],
    send: ['text'],
    name: ['name'],
    claim: ['legacy_id'],
    reply: ['room_id', 'text'],
    delete: ['room_id'],
    seen: ['room_id'],
  }[kind];
  for (const key of ['room_id', 'text', 'name', 'legacy_id'])
    if (row[key] != null && !allowed.includes(key)) fail(400, 'invalid_payload');
  const command: ChatCommand = {
    id: row.id as string,
    kind,
    room_id: allowed.includes('room_id') ? text(row.room_id, 200) : null,
    text: allowed.includes('text') ? text(row.text, 4000, { multiline: true }) : null,
    name: allowed.includes('name') ? text(row.name, 200) : null,
    legacy_id: allowed.includes('legacy_id') ? legacyIdentity(row.legacy_id) : null,
  };
  return command;
}

// Match the retained Android identifier exactly; do not trim an ownership key.
export function legacyIdentity(value: unknown): string {
  if (
    typeof value !== 'string' ||
    !value.trim() ||
    value === 'empty' ||
    new TextEncoder().encode(value).length > 768 ||
    /[.#$[\]/]/u.test(value) ||
    value.split('').some((c) => c.charCodeAt(0) < 32 || c.charCodeAt(0) === 127)
  )
    fail(400, 'invalid_legacy_identifier');
  return value;
}

export async function chatHash(value: string) {
  const bytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return Array.from(new Uint8Array(bytes), (byte) => byte.toString(16).padStart(2, '0')).join('');
}

export const ownRoom = (uid: string) => `installation:${uid}`;

/** The receipt, authorization, mutation and outbox triggers commit in one D1 batch. */
export async function applyChatCommand(db: D1Database, uid: string, input: unknown) {
  const command = chatCommand(input);
  const hash = await chatHash(JSON.stringify(command));
  const { id, kind } = command;
  const room = command.room_id ?? ownRoom(uid);
  const legacy = command.legacy_id ? await chatHash(command.legacy_id) : null;
  const permission =
    kind === 'reply'
      ? 'chat:reply'
      : kind === 'delete'
        ? 'chat:delete'
        : kind === 'seen'
          ? 'chat:view_all'
          : 'chat:view';
  const now = Date.now();
  await ensureUser.run(db, { uid });
  const readReceipt = async () => {
    const row = await receipt.run(db, { id });
    if (!row) return null;
    if (row.actor_uid !== uid || row.input_hash !== hash) fail(409, 'operation_conflict');
    return { id, result: row.result, room_id: room };
  };
  const previous = await readReceipt();
  if (previous) return previous;
  const identity = { id, uid, hash };
  const statements: Parameters<typeof batch>[1][number][] = [
    startOperation.bindParams({
      ...identity,
      permission,
      cutoff: now - 60_000,
      kind,
      room,
      legacy,
      now,
    }),
  ];
  if (['open', 'send', 'name', 'claim'].includes(kind))
    statements.push(openRoom.bindParams({ ...identity, room, now }));
  if (kind === 'send' || kind === 'reply') {
    statements.push(
      send.bindParams({
        ...identity,
        room,
        text: command.text!,
        sender: kind === 'send' ? 'installation' : 'admin',
        now,
      }),
      updateActivity.bindParams({ ...identity, room, now, seen: kind === 'reply' ? 1 : 0 }),
    );
  }
  if (kind === 'name')
    statements.push(rename.bindParams({ ...identity, room, name: command.name }));
  if (kind === 'seen') statements.push(markSeen.bindParams({ ...identity, room }));
  if (kind === 'delete') statements.push(deleteMessages.bindParams({ ...identity, room, now }));
  if (kind === 'claim') {
    const source = { ...identity, legacy: legacy! };
    statements.push(
      claim.bindParams({ ...source, now }),
      mergeRoom.bindParams({ ...source, room }),
      moveMessages.bindParams({ ...source, room }),
      retireRoom.bindParams({ ...source, now }),
    );
  }
  statements.push(completeOperation.bindParams(identity));
  await batch(db, statements);
  return (await readReceipt())!;
}

export async function purgeChat(db: D1Database) {
  // Outbox DELETE events are committed with physical removal. Projection publishing
  // always reads current authority, never an older queued message snapshot.
  const cutoff = Date.now() - 30 * 86400_000;
  await batch(db, [
    purgeNotifications.bindParams({ cutoff }),
    purgeMessages.bindParams({ cutoff }),
  ]);
}

export const chat = authenticatedRoutes();
chat.post('/commands', async (c) =>
  c.json(await applyChatCommand(c.env.DB, c.get('uid'), await c.req.json())),
);
chat.get('/room', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'chat:view');
  return c.json(await getOwnRoom.run(c.env.DB, { uid }));
});
chat.get('/rooms', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'chat:view_all');
  const after = c.req.query('after') ?? '';
  const results = await listRooms.run(c.env.DB, { uid, after });
  return c.json({
    rooms: results.slice(0, 50),
    next: results.length > 50 ? results[49]!.id : null,
  });
});
chat.get('/rooms/:id/messages', async (c) => {
  const room = c.req.param('id');
  const after = c.req.query('after');
  let time = -1,
    id = '';
  if (after) {
    const cursor = object(JSON.parse(after), ['sent_at', 'id']);
    if (!Number.isSafeInteger(cursor.sent_at) || Number(cursor.sent_at) < -1)
      fail(400, 'invalid_cursor');
    time = Number(cursor.sent_at);
    id = text(cursor.id, 200);
  }
  const uid = c.get('uid');
  if (!(await visibleRoom.run(c.env.DB, { room, uid }))) fail(403, 'forbidden');
  const results = await messages.run(c.env.DB, { room, uid, time, after: id });
  const last = results[49];
  return c.json({
    messages: results.slice(0, 50),
    next: results.length > 50 ? { sent_at: last!.sent_at ?? -1, id: last!.id } : null,
  });
});
