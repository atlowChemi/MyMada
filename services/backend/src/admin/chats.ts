import { authenticatedRoutes, fail } from '../http.ts';
import { hasGrant, requireGrant } from '../access.ts';

// AUTOINCREMENT survives outbox draining; reuse the existing transactional change sequence.
export const chatRevisionSql =
  "coalesce((SELECT seq FROM sqlite_sequence WHERE name='chat_sync_outbox'),0)";
const filters = ['all', 'waiting', 'unread', 'read'];
type Cursor = { filter: string; revision: number; time: number; id: string };

export const chats = authenticatedRoutes();
chats.use('*', async (c, next) => {
  c.header('Cache-Control', 'no-store');
  await next();
});
chats.get('/', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'chat:view_all');
  const filter = c.req.query('filter') ?? 'all';
  if (!filters.includes(filter)) fail(400, 'invalid_filter');
  const after = c.req.query('after');
  let cursor: Cursor | undefined;
  if (after) {
    try {
      if (after.length > 1024) throw new Error();
      cursor = JSON.parse(after) as Cursor;
      if (
        cursor.filter !== filter ||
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
  const [meta, page] = await c.env.DB.batch<Record<string, unknown>>([
    c.env.DB.prepare(`SELECT ${chatRevisionSql} AS revision, ${hasGrant} AS can_view`).bind(
      uid,
      'chat:view_all',
    ),
    c.env.DB.prepare(`WITH rooms AS (
      SELECT r.id,r.name,r.created_at,r.seen_by_admin,m.sent_at AS last_sent_at,
        m.sender_kind AS last_sender,substr(m.text,1,240) AS preview,
        coalesce(m.sent_at,r.last_sent_at,r.created_at) AS activity_at
      FROM chat_rooms r LEFT JOIN chat_messages m ON m.id=(
        SELECT id FROM chat_messages WHERE room_id=r.id AND deleted_at IS NULL
        ORDER BY sent_at DESC,id DESC LIMIT 1)
      WHERE r.claimed_at IS NULL)
      SELECT * FROM rooms WHERE
        (?='all' OR (?='waiting' AND last_sender='installation') OR
         (?='unread' AND seen_by_admin=0) OR (?='read' AND seen_by_admin=1))
        AND (? IS NULL OR (activity_at,id)<(?,?)) AND ${hasGrant}
      ORDER BY activity_at DESC,id DESC LIMIT 51`).bind(
      filter,
      filter,
      filter,
      filter,
      cursor?.id ?? null,
      cursor?.time ?? 0,
      cursor?.id ?? '',
      uid,
      'chat:view_all',
    ),
  ]);
  const authority = meta!.results[0]!;
  if (!authority.can_view) fail(403, 'forbidden');
  if (cursor && cursor.revision !== authority.revision) fail(409, 'stale_cursor');
  const rows = page!.results;
  const last = rows[49];
  return c.json({
    rooms: rows.slice(0, 50),
    revision: authority.revision,
    next:
      rows.length > 50
        ? JSON.stringify({
            filter,
            revision: authority.revision,
            time: last!.activity_at,
            id: last!.id,
          })
        : null,
  });
});
