import { batch } from 'reylo';
import { authenticatedRoutes, fail, object, text } from '../http.ts';
import { requireGrant } from '../access.ts';
import thread from '../queries/admin-chats/thread.sql';
import messages from '../queries/admin-chats/messages.sql';
import markSeen from '../queries/admin-chats/mark-seen.sql';
import listAuthority from '../queries/admin-chats/list-authority.sql';
import listRooms from '../queries/admin-chats/list-rooms.sql';
import unread from '../queries/admin-chats/unread.sql';
import { chatHash } from '../chat.ts';

const filters = ['all', 'waiting', 'unread', 'read'];
type Cursor = { filter: string; search?: string; revision: number; time: number; id: string };

export const chats = authenticatedRoutes();
chats.use('*', async (c, next) => {
  c.header('Cache-Control', 'no-store');
  await next();
});
chats.get('/unread', async (c) => {
  const result = await unread.run(c.env.DB, { uid: c.get('uid') });
  if (!result) fail(403, 'forbidden');
  return c.json(result);
});
chats.get('/messages', async (c) => {
  const uid = c.get('uid');
  const room = text(c.req.query('room'), 200);
  const before = c.req.query('before');
  const [header, rows] = await batch(c.env.DB, [
    thread.bindParams({ uid, room }),
    messages.bindParams({ uid, room, before: before == null ? null : text(before, 200) }),
  ]);
  if (!header) fail(403, 'forbidden');
  return c.json({
    ...header,
    can_reply: Number(header.can_reply),
    can_delete: Number(header.can_delete),
    messages: rows.slice(0, 20),
    next: rows.length > 20 ? rows[19]!.id : null,
  });
});

// Only acknowledge the snapshot displayed by the admin. A concurrent send wins.
chats.post('/seen', async (c) => {
  const uid = c.get('uid');
  const body = object(await c.req.json(), ['room', 'revision']);
  const room = text(body.room, 200);
  if (!Number.isSafeInteger(body.revision) || Number(body.revision) < 0)
    fail(400, 'invalid_revision');
  await requireGrant(c.env.DB, uid, 'chat:view_all');
  const result = await markSeen.run(c.env.DB, { uid, room, revision: Number(body.revision) });
  return c.json({ updated: result != null });
});
chats.on(['GET', 'QUERY', 'POST'], '/', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'chat:view_all');
  const filter = c.req.query('filter') ?? 'all';
  if (!filters.includes(filter)) fail(400, 'invalid_filter');
  const search =
    c.req.method === 'GET' ? '' : text(object(await c.req.json(), ['search']).search, 200);
  const digest = search ? await chatHash(search) : undefined;
  const after = c.req.query('after');
  let cursor: Cursor | undefined;
  if (after) {
    try {
      if (after.length > 1024) throw new Error();
      cursor = JSON.parse(after) as Cursor;
      if (
        cursor.filter !== filter ||
        cursor.search !== digest ||
        !Number.isSafeInteger(cursor.revision) ||
        cursor.revision < 0 ||
        !Number.isSafeInteger(cursor.time) ||
        cursor.time < 0 ||
        typeof cursor.id !== 'string' ||
        !cursor.id.length ||
        cursor.id.length > 200
      )
        throw new Error();
    } catch {
      fail(400, 'invalid_cursor');
    }
  }
  const [authority, rows] = await batch(c.env.DB, [
    listAuthority.bindParams({ uid }),
    listRooms.bindParams({
      uid,
      filter,
      search,
      after: cursor?.id ?? null,
      time: cursor?.time ?? 0,
    }),
  ]);
  if (!authority.can_view) fail(403, 'forbidden');
  if (cursor && cursor.revision !== authority.revision) fail(409, 'stale_cursor');
  const last = rows[49];
  return c.json({
    rooms: rows.slice(0, 50),
    revision: authority.revision,
    next:
      rows.length > 50
        ? JSON.stringify({
            filter,
            search: digest,
            revision: authority.revision,
            time: last!.activity_at,
            id: last!.id,
          })
        : null,
  });
});
