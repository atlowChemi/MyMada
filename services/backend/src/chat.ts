import { authenticatedRoutes, fail, object, text, uuid } from './http.ts';
import { hasGrant, requireGrant } from './access.ts';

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
  const legacyHash = command.legacy_id ? await chatHash(command.legacy_id) : null;
  const permission =
    kind === 'reply'
      ? 'chat:reply'
      : kind === 'delete'
        ? 'chat:delete'
        : kind === 'seen'
          ? 'chat:view_all'
          : 'chat:view';
  const now = Date.now();
  await db
    .prepare('INSERT INTO users(firebase_uid) VALUES (?) ON CONFLICT DO NOTHING')
    .bind(uid)
    .run();
  const previous = await db
    .prepare('SELECT actor_uid,input_hash,result FROM chat_operations WHERE id=?')
    .bind(id)
    .first<{ actor_uid: string; input_hash: string; result: string }>();
  if (previous) {
    if (previous.actor_uid !== uid || previous.input_hash !== hash) fail(409, 'operation_conflict');
    return { id, result: previous.result, room_id: room };
  }
  const live = `EXISTS (SELECT 1 FROM chat_operations WHERE id=? AND actor_uid=? AND input_hash=? AND result='pending')`;
  const statements = [
    db
      .prepare(`INSERT INTO chat_operations(id,actor_uid,input_hash,result,created_at)
      VALUES (?,?,?,CASE
        WHEN NOT ${hasGrant} THEN 'forbidden'
        WHEN (SELECT count(*) FROM chat_operations WHERE actor_uid=? AND created_at>?)>=30 THEN 'rate_limited'
        WHEN ? IN ('reply','delete','seen') AND NOT EXISTS (SELECT 1 FROM chat_rooms WHERE id=? AND claimed_at IS NULL) THEN 'room_not_found'
        WHEN ?='claim' AND (EXISTS (SELECT 1 FROM chat_claims WHERE owner_uid=? OR legacy_hash=?)
          OR NOT EXISTS (SELECT 1 FROM chat_rooms WHERE legacy_hash=? AND claimed_at IS NULL AND owner_uid IS NULL)) THEN 'claim_unavailable'
        ELSE 'pending' END,?) ON CONFLICT DO NOTHING`)
      .bind(
        id,
        uid,
        hash,
        uid,
        permission,
        uid,
        now - 60_000,
        kind,
        room,
        kind,
        uid,
        legacyHash,
        legacyHash,
        now,
      ),
  ];
  if (['open', 'send', 'name', 'claim'].includes(kind)) {
    statements.push(
      db
        .prepare(`INSERT INTO chat_rooms(id,owner_uid,created_at)
      SELECT ?,?,? WHERE ${live} ON CONFLICT DO NOTHING`)
        .bind(ownRoom(uid), uid, now, id, uid, hash),
    );
  }
  if (kind === 'send' || kind === 'reply') {
    statements.push(
      db
        .prepare(`INSERT INTO chat_messages(id,room_id,text,sender_kind,sender_uid,sent_at)
        SELECT ?,?,?,?,?,? WHERE ${live} ON CONFLICT DO NOTHING`)
        .bind(
          id,
          room,
          command.text,
          kind === 'send' ? 'installation' : 'admin',
          uid,
          now,
          id,
          uid,
          hash,
        ),
      db
        .prepare(`UPDATE chat_rooms SET last_sent_at=?,seen_by_admin=? WHERE id=? AND ${live}`)
        .bind(now, kind === 'reply' ? 1 : 0, room, id, uid, hash),
    );
  }
  if (kind === 'name')
    statements.push(
      db
        .prepare(`UPDATE chat_rooms SET name=? WHERE id=? AND ${live}`)
        .bind(command.name, room, id, uid, hash),
    );
  if (kind === 'seen')
    statements.push(
      db
        .prepare(`UPDATE chat_rooms SET seen_by_admin=1 WHERE id=? AND ${live}`)
        .bind(room, id, uid, hash),
    );
  if (kind === 'delete')
    statements.push(
      db
        .prepare(
          `UPDATE chat_messages SET deleted_at=?,deleted_by=? WHERE room_id=? AND deleted_at IS NULL AND ${live}`,
        )
        .bind(now, uid, room, id, uid, hash),
    );
  if (kind === 'claim')
    statements.push(
      db
        .prepare(
          `INSERT INTO chat_claims(owner_uid,legacy_hash,claimed_at) SELECT ?,?,? WHERE ${live}`,
        )
        .bind(uid, legacyHash, now, id, uid, hash),
      db
        .prepare(`UPDATE chat_rooms SET name=coalesce(name,(SELECT name FROM chat_rooms WHERE legacy_hash=?)),
       last_sent_at=nullif(max(coalesce(last_sent_at,-1),coalesce((SELECT last_sent_at FROM chat_rooms WHERE legacy_hash=?),-1)),-1),
      seen_by_admin=coalesce(seen_by_admin,(SELECT seen_by_admin FROM chat_rooms WHERE legacy_hash=?))
      WHERE id=? AND ${live}`)
        .bind(legacyHash, legacyHash, legacyHash, room, id, uid, hash),
      db
        .prepare(
          `UPDATE chat_messages SET room_id=? WHERE room_id=(SELECT id FROM chat_rooms WHERE legacy_hash=?) AND ${live}`,
        )
        .bind(room, legacyHash, id, uid, hash),
      db
        .prepare(`UPDATE chat_rooms SET claimed_at=? WHERE legacy_hash=? AND ${live}`)
        .bind(now, legacyHash, id, uid, hash),
    );
  statements.push(
    db
      .prepare(`UPDATE chat_operations SET result='accepted' WHERE id=? AND ${live}`)
      .bind(id, id, uid, hash),
  );
  await db.batch(statements);
  const receipt = await db
    .prepare('SELECT actor_uid,input_hash,result FROM chat_operations WHERE id=?')
    .bind(id)
    .first<{ actor_uid: string; input_hash: string; result: string }>();
  if (receipt!.actor_uid !== uid || receipt!.input_hash !== hash) fail(409, 'operation_conflict');
  return { id, result: receipt!.result, room_id: room };
}

export async function purgeChat(db: D1Database) {
  // Outbox DELETE events are committed with physical removal. Projection publishing
  // always reads current authority, never an older queued message snapshot.
  await db.batch([
    db
      .prepare(`DELETE FROM chat_notifications WHERE message_id IN (
      SELECT id FROM chat_messages WHERE deleted_at<=?)`)
      .bind(Date.now() - 30 * 86400_000),
    db.prepare('DELETE FROM chat_messages WHERE deleted_at<=?').bind(Date.now() - 30 * 86400_000),
  ]);
}

export const chat = authenticatedRoutes();
chat.post('/commands', async (c) =>
  c.json(await applyChatCommand(c.env.DB, c.get('uid'), await c.req.json())),
);
chat.get('/room', async (c) => {
  await requireGrant(c.env.DB, c.get('uid'), 'chat:view');
  return c.json(
    await c.env.DB.prepare(`SELECT id,name,created_at,last_sent_at,seen_by_admin
    FROM chat_rooms WHERE owner_uid=? AND ${hasGrant}`)
      .bind(c.get('uid'), c.get('uid'), 'chat:view')
      .first(),
  );
});
chat.get('/rooms', async (c) => {
  await requireGrant(c.env.DB, c.get('uid'), 'chat:view_all');
  const after = c.req.query('after') ?? '';
  const { results } = await c.env.DB.prepare(`SELECT id,name,created_at,last_sent_at,seen_by_admin
    FROM chat_rooms WHERE id>? AND claimed_at IS NULL AND ${hasGrant} ORDER BY id LIMIT 51`)
    .bind(after, c.get('uid'), 'chat:view_all')
    .all<{ id: string }>();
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
  const visible = `EXISTS (SELECT 1 FROM chat_rooms WHERE id=? AND claimed_at IS NULL
    AND ((${hasGrant} AND owner_uid=?) OR ${hasGrant}))`;
  const bindings = [room, c.get('uid'), 'chat:view', c.get('uid'), c.get('uid'), 'chat:view_all'];
  if (
    !(await c.env.DB.prepare(`SELECT 1 WHERE ${visible}`)
      .bind(...bindings)
      .first())
  )
    fail(403, 'forbidden');
  const { results } =
    await c.env.DB.prepare(`SELECT id,room_id,text,sender_kind,sender_uid,sent_at,legacy_sender,whats_app
    FROM chat_messages WHERE room_id=? AND deleted_at IS NULL
    AND (coalesce(sent_at,-1),id)>(?,?) AND ${visible}
    ORDER BY coalesce(sent_at,-1),id LIMIT 51`)
      .bind(room, time, id, ...bindings)
      .all<{ id: string; sent_at: number | null }>();
  const last = results[49];
  return c.json({
    messages: results.slice(0, 50),
    next: results.length > 50 ? { sent_at: last!.sent_at ?? -1, id: last!.id } : null,
  });
});
