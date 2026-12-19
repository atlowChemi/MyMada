import { Hono } from 'hono';
import { authenticatedRoutes, fail, object, text, uuid, type ApiEnv } from './http.ts';
import { hasGrant, requireGrant } from './access.ts';
import { chatHash } from './chat.ts';

export type DictionaryCommand = {
  id: string;
  kind: 'save' | 'approve' | 'reject';
  suggestion_id: string | null;
  term_id: string | null;
  name: string | null;
  definition: string | null;
  suggestion_version: string | null;
  current_revision_id: string | null;
};

export function dictionaryCommand(input: unknown): DictionaryCommand {
  const row = object(input, [
    'id',
    'kind',
    'suggestion_id',
    'term_id',
    'name',
    'definition',
    'suggestion_version',
    'current_revision_id',
  ]);
  const id = text(row.id, 36);
  if (!uuid.test(id)) fail(400, 'invalid_id');
  if (!['save', 'approve', 'reject'].includes(String(row.kind))) fail(400, 'invalid_kind');
  const kind = row.kind as DictionaryCommand['kind'];
  const optional = (key: string, max: number) => (row[key] == null ? null : text(row[key], max));
  const suggestion_id = optional('suggestion_id', 36);
  if (suggestion_id !== null && !uuid.test(suggestion_id)) fail(400, 'invalid_id');
  if (kind === 'save') {
    if (row.suggestion_version != null || row.current_revision_id != null)
      fail(400, 'invalid_payload');
    return {
      id,
      kind,
      suggestion_id,
      term_id: optional('term_id', 200),
      name: text(row.name, 200),
      definition: text(row.definition, 4000, { multiline: true }),
      suggestion_version: null,
      current_revision_id: null,
    };
  }
  if (!suggestion_id || row.name != null || row.definition != null || row.term_id != null)
    fail(400, 'invalid_payload');
  const suggestion_version = text(row.suggestion_version, 36);
  if (!uuid.test(suggestion_version)) fail(400, 'invalid_revision');
  if (kind === 'reject' && row.current_revision_id != null) fail(400, 'invalid_payload');
  // Explicit null means the administrator reviewed a new-term proposal.
  if (kind === 'approve' && !Object.hasOwn(row, 'current_revision_id'))
    fail(400, 'reviewed_revision_required');
  return {
    id,
    kind,
    suggestion_id,
    term_id: null,
    name: null,
    definition: null,
    suggestion_version,
    current_revision_id: optional('current_revision_id', 200),
  };
}

type Receipt = {
  actor_uid: string;
  input_hash: string;
  result: string;
  suggestion_id: string | null;
  revision_id: string | null;
};

/** The reviewed versions, grants, receipt and every mutation share one D1 transaction. */
export async function applyDictionaryCommand(db: D1Database, uid: string, input: unknown) {
  const command = dictionaryCommand(input);
  const { id, kind } = command;
  const hash = await chatHash(JSON.stringify(command));
  await db
    .prepare('INSERT INTO users(firebase_uid) VALUES (?) ON CONFLICT DO NOTHING')
    .bind(uid)
    .run();
  const receipt = () =>
    db
      .prepare(
        'SELECT actor_uid,input_hash,result,suggestion_id,revision_id FROM dictionary_operations WHERE id=?',
      )
      .bind(id)
      .first<Receipt>();
  const response = (row: Receipt) => {
    if (row.actor_uid !== uid || row.input_hash !== hash) fail(409, 'operation_conflict');
    return {
      id,
      result: row.result,
      suggestion_id: row.suggestion_id,
      revision_id: row.revision_id,
    };
  };
  const previous = await receipt();
  if (previous) return response(previous);
  const now = Date.now();
  const live = `EXISTS (SELECT 1 FROM dictionary_operations WHERE id=? AND actor_uid=? AND input_hash=? AND result='pending')`;
  const bindings = [id, uid, hash];
  const statements: D1PreparedStatement[] = [];
  if (kind === 'save') {
    statements.push(
      db
        .prepare(`INSERT INTO dictionary_operations
      (id,actor_uid,input_hash,result,suggestion_id,created_at)
      SELECT ?,?,?,CASE
        WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=? AND state='active') THEN 'forbidden'
        WHEN (SELECT count(*) FROM dictionary_operations WHERE actor_uid=? AND created_at>?)>=30 THEN 'rate_limited'
        WHEN ? IS NOT NULL AND NOT EXISTS (SELECT 1 FROM dictionary_terms WHERE id=?) THEN 'term_not_found'
        WHEN ? IS NOT NULL AND NOT EXISTS (SELECT 1 FROM dictionary_suggestions
          WHERE id=? AND owner_id=? AND term_id IS ? AND status='pending') THEN 'suggestion_conflict'
        ELSE 'pending' END,
        coalesce(?,(SELECT id FROM dictionary_suggestions WHERE owner_id=? AND term_id=? AND status='pending'),?),?
      ON CONFLICT DO NOTHING`)
        .bind(
          id,
          uid,
          hash,
          uid,
          uid,
          now - 60_000,
          command.term_id,
          command.term_id,
          command.suggestion_id,
          command.suggestion_id,
          uid,
          command.term_id,
          command.suggestion_id,
          uid,
          command.term_id,
          id,
          now,
        ),
    );
    statements.push(
      db
        .prepare(`INSERT INTO dictionary_suggestions
      (id,owner_id,term_id,name,definition,version,updated_at)
      SELECT suggestion_id,?,?,?,?,?,? FROM dictionary_operations WHERE id=? AND ${live}
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,definition=excluded.definition,
        version=excluded.version,updated_at=excluded.updated_at
      WHERE dictionary_suggestions.status='pending' AND dictionary_suggestions.owner_id=excluded.owner_id`)
        .bind(uid, command.term_id, command.name, command.definition, id, now, id, ...bindings),
    );
  } else {
    statements.push(
      db
        .prepare(`INSERT INTO dictionary_operations
      (id,actor_uid,input_hash,result,suggestion_id,created_at)
      VALUES (?,?,?,CASE
        WHEN NOT ${hasGrant} OR NOT ${hasGrant} THEN 'forbidden'
        WHEN (SELECT count(*) FROM dictionary_operations WHERE actor_uid=? AND created_at>?)>=30 THEN 'rate_limited'
        WHEN NOT EXISTS (SELECT 1 FROM dictionary_suggestions WHERE id=? AND status='pending' AND version=?) THEN 'suggestion_conflict'
        WHEN ?='approve' AND NOT EXISTS (SELECT 1 FROM dictionary_suggestions s
          LEFT JOIN dictionary_terms t ON t.id=s.term_id WHERE s.id=? AND t.current_revision_id IS ?) THEN 'revision_conflict'
        ELSE 'pending' END,?,?) ON CONFLICT DO NOTHING`)
        .bind(
          id,
          uid,
          hash,
          uid,
          'dictionary:view',
          uid,
          'dictionary:approve',
          uid,
          now - 60_000,
          command.suggestion_id,
          command.suggestion_version,
          kind,
          command.suggestion_id,
          command.current_revision_id,
          command.suggestion_id,
          now,
        ),
    );
    if (kind === 'approve') {
      statements.push(
        db
          .prepare(`INSERT INTO dictionary_revisions(id,term_id,name,definition,approved_by,published_at,suggestion_id)
          SELECT ?,coalesce(term_id,?),name,definition,?,?,id FROM dictionary_suggestions
          WHERE id=? AND ${live}`)
          .bind(id, id, uid, now, command.suggestion_id, ...bindings),
        db
          .prepare(`INSERT INTO dictionary_terms(id,name,definition,current_revision_id)
          SELECT term_id,name,definition,id FROM dictionary_revisions WHERE id=? AND ${live}
          ON CONFLICT(id) DO UPDATE SET name=excluded.name,definition=excluded.definition,current_revision_id=excluded.current_revision_id`)
          .bind(id, ...bindings),
        db
          .prepare(`UPDATE dictionary_suggestions SET status='rejected',decided_by=?,decided_at=?,
          resolution_revision_id=?,reason='superseded'
          WHERE status='pending' AND id<>? AND term_id=(SELECT term_id FROM dictionary_revisions WHERE id=?) AND ${live}`)
          .bind(uid, now, id, command.suggestion_id, id, ...bindings),
      );
    }
    statements.push(
      db
        .prepare(`UPDATE dictionary_suggestions SET status=?,decided_by=?,decided_at=?,
      resolution_revision_id=?,reason=? WHERE id=? AND ${live}`)
        .bind(
          kind === 'approve' ? 'approved' : 'rejected',
          uid,
          now,
          kind === 'approve' ? id : null,
          kind === 'approve' ? 'approved' : 'rejected',
          command.suggestion_id,
          ...bindings,
        ),
    );
  }
  statements.push(
    db
      .prepare(
        `UPDATE dictionary_operations SET result='accepted',revision_id=? WHERE id=? AND ${live}`,
      )
      .bind(kind === 'approve' ? id : null, id, ...bindings),
  );
  await db.batch(statements);
  return response((await receipt())!);
}

export const dictionary = new Hono<ApiEnv>();
dictionary.get('/terms', async (c) => {
  const after = c.req.query('after') ?? '';
  if (after.length > 200) fail(400, 'invalid_cursor');
  const { results } = await c.env.DB.prepare(
    'SELECT id,name,definition,current_revision_id FROM dictionary_terms WHERE id>? ORDER BY id LIMIT 101',
  )
    .bind(after)
    .all<{ id: string }>();
  return c.json({
    terms: results.slice(0, 100),
    next: results.length > 100 ? results[99]!.id : null,
  });
});

const privateRoutes = authenticatedRoutes();
privateRoutes.use('*', async (c, next) => {
  c.header('Cache-Control', 'no-store');
  await next();
});
privateRoutes.post('/commands', async (c) =>
  c.json(await applyDictionaryCommand(c.env.DB, c.get('uid'), await c.req.json())),
);
privateRoutes.get('/pending', async (c) => {
  const after = c.req.query('after') ?? '';
  if (after.length > 36) fail(400, 'invalid_cursor');
  const term = c.req.query('term_id');
  if (term !== undefined) text(term, 200);
  const { results } = await c.env.DB.prepare(`SELECT id,term_id,name,definition,version,updated_at
    FROM dictionary_suggestions WHERE owner_id=? AND status='pending' AND id>?
      AND (? IS NULL OR term_id=?) ORDER BY id LIMIT 101`)
    .bind(c.get('uid'), after, term ?? null, term ?? null)
    .all<{ id: string }>();
  return c.json({
    suggestions: results.slice(0, 100),
    next: results.length > 100 ? results[99]!.id : null,
  });
});
privateRoutes.get('/review', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'dictionary:view');
  const after = c.req.query('after') ?? '';
  if (after.length > 36) fail(400, 'invalid_cursor');
  const { results } = await c.env.DB.prepare(`SELECT s.*,t.current_revision_id,
    t.name AS published_name,t.definition AS published_definition
    FROM dictionary_suggestions s LEFT JOIN dictionary_terms t ON t.id=s.term_id
    WHERE s.status='pending' AND s.id>? AND ${hasGrant} ORDER BY s.id LIMIT 51`)
    .bind(after, uid, 'dictionary:view')
    .all<{ id: string }>();
  return c.json({
    suggestions: results.slice(0, 50),
    next: results.length > 50 ? results[49]!.id : null,
  });
});
privateRoutes.get('/revisions/:term', async (c) => {
  await requireGrant(c.env.DB, c.get('uid'), 'dictionary:view');
  const after = c.req.query('after') ?? '';
  if (after.length > 200) fail(400, 'invalid_cursor');
  const { results } = await c.env.DB.prepare(`SELECT * FROM dictionary_revisions
    WHERE term_id=? AND id>? AND ${hasGrant} ORDER BY id LIMIT 51`)
    .bind(text(c.req.param('term'), 200), after, c.get('uid'), 'dictionary:view')
    .all<{ id: string }>();
  return c.json({
    revisions: results.slice(0, 50),
    next: results.length > 50 ? results[49]!.id : null,
  });
});
dictionary.route('/', privateRoutes);
