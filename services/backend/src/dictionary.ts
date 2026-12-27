import { ensureUser } from '@mymada/db/users';
import { validVerdict, type DuplicateCheck } from '@mymada/common/dictionary-ai';
import {
  receipt as getReceipt,
  saveOperation,
  saveSuggestion,
  moderateOperation,
  publishOperation,
  publishDraft,
  publishRevision,
  publishTerm,
  supersedeSuggestions,
  resolveSuggestion,
  completeOperation,
  listTerms,
  listDirectory,
  detail,
  reviewDuplicates,
  edits,
  history,
  pageGeneration,
  listPending,
  listReview,
  listRetired,
  retireOperation,
  retireTerm,
  listRevisions,
} from '@mymada/db/dictionary';
import { Hono } from 'hono';
import { batch } from 'reylo';
import {
  authenticatedRoutes,
  fail,
  object,
  text,
  uuid,
  type ApiEnv,
  type ApiBindings,
} from './http.ts';
import { requireGrant } from './access.ts';
import { chatHash } from './chat.ts';

export type DictionaryCommand = {
  id: string;
  kind: 'save' | 'publish' | 'approve' | 'reject' | 'retire';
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
  if (
    typeof row.kind !== 'string' ||
    !['save', 'publish', 'approve', 'reject', 'retire'].includes(row.kind)
  )
    fail(400, 'invalid_kind');
  const kind = row.kind as DictionaryCommand['kind'];
  const optional = (key: string, max: number) => (row[key] == null ? null : text(row[key], max));
  const suggestion_id = optional('suggestion_id', 36);
  if (suggestion_id !== null && !uuid.test(suggestion_id)) fail(400, 'invalid_id');
  if (kind === 'retire') {
    if (
      suggestion_id ||
      row.suggestion_version != null ||
      row.name != null ||
      row.definition != null
    )
      fail(400, 'invalid_payload');
    return {
      id,
      kind,
      suggestion_id: null,
      suggestion_version: null,
      name: null,
      definition: null,
      term_id: text(row.term_id, 200),
      current_revision_id: text(row.current_revision_id, 200),
    };
  }
  if (kind === 'save' || kind === 'publish') {
    const term_id = optional('term_id', 200);
    const suggestion_version = optional('suggestion_version', 36);
    const current_revision_id = optional('current_revision_id', 200);
    if (kind === 'save' && (suggestion_version || current_revision_id))
      fail(400, 'invalid_payload');
    if (kind === 'publish') {
      if (!Object.hasOwn(row, 'current_revision_id') || !!term_id !== !!current_revision_id)
        fail(400, 'reviewed_revision_required');
      if (
        !!suggestion_id !== !!suggestion_version ||
        (suggestion_version && !uuid.test(suggestion_version))
      )
        fail(400, 'invalid_revision');
    }
    return {
      id,
      kind,
      suggestion_id,
      term_id,
      name: text(row.name, 200),
      definition: text(row.definition, 4000, { multiline: true }),
      suggestion_version,
      current_revision_id,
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

type Receipt = NonNullable<Awaited<ReturnType<typeof getReceipt.run>>>;

/** The reviewed versions, grants, receipt and every mutation share one D1 transaction. */
export async function applyDictionaryCommand(db: D1Database, uid: string, input: unknown) {
  const command = dictionaryCommand(input);
  const { id, kind } = command;
  const hash = await chatHash(JSON.stringify(command));
  const response = (row: Receipt) => {
    if (row.actor_uid !== uid || row.input_hash !== hash) fail(409, 'operation_conflict');
    return {
      id,
      result: row.result,
      suggestion_id: row.suggestion_id,
      revision_id: row.revision_id,
    };
  };
  if (kind !== 'publish') {
    await ensureUser.run(db, { uid });
    const previous = await getReceipt.run(db, { id });
    if (previous) return response(previous);
  }
  const now = Date.now();
  const identity = { id, uid, hash };
  const statements: Parameters<typeof batch>[1][number][] = [];
  if (kind === 'save') {
    statements.push(
      saveOperation.bindParams({
        ...identity,
        now,
        cutoff: now - 60_000,
        term_id: command.term_id,
        suggestion_id: command.suggestion_id,
      }),
    );
    statements.push(
      saveSuggestion.bindParams({
        ...identity,
        now,
        term_id: command.term_id,
        name: command.name!,
        definition: command.definition!,
      }),
    );
  } else if (kind === 'retire') {
    const target = { ...identity, term_id: command.term_id! };
    statements.push(
      retireOperation.bindParams({
        ...target,
        now,
        cutoff: now - 60_000,
        current_revision_id: command.current_revision_id!,
      }),
      retireTerm.bindParams(target),
    );
  } else {
    if (kind === 'publish') {
      statements.push(
        publishOperation.bindParams({
          ...identity,
          now,
          cutoff: now - 60_000,
          term_id: command.term_id,
          suggestion_id: command.suggestion_id,
          suggestion_version: command.suggestion_version,
          current_revision_id: command.current_revision_id,
        }),
      );
    } else
      statements.push(
        moderateOperation.bindParams({
          ...identity,
          now,
          cutoff: now - 60_000,
          kind,
          suggestion_id: command.suggestion_id!,
          suggestion_version: command.suggestion_version!,
          current_revision_id: command.current_revision_id,
        }),
      );
    if (kind !== 'reject') {
      statements.push(
        kind === 'publish'
          ? publishDraft.bindParams({
              ...identity,
              term_id: command.term_id,
              name: command.name!,
              definition: command.definition!,
            })
          : publishRevision.bindParams({ ...identity, now, suggestion_id: command.suggestion_id! }),
        publishTerm.bindParams(identity),
        supersedeSuggestions.bindParams({
          ...identity,
          now,
          suggestion_id: command.suggestion_id,
        }),
      );
    }
    if (command.suggestion_id)
      statements.push(
        resolveSuggestion.bindParams({
          ...identity,
          now,
          suggestion_id: command.suggestion_id,
          status: kind === 'reject' ? 'rejected' : 'approved',
          revision_id: kind === 'reject' ? null : id,
          reason: kind === 'reject' ? 'rejected' : 'approved',
        }),
      );
  }
  statements.push(
    completeOperation.bindParams({
      ...identity,
      revision_id: kind === 'approve' || kind === 'publish' ? id : null,
    }),
    getReceipt.bindParams({ id }),
  );
  const results = await batch(db, statements);
  return response(results.at(-1) as Receipt);
}

export async function publishedPage(
  { DB, PUBLISHED_DICTIONARY: cache }: Pick<ApiBindings, 'DB' | 'PUBLISHED_DICTIONARY'>,
  after: string,
  waitUntil: (task: Promise<unknown>) => void,
) {
  const page = cache && (await pageGeneration.run(DB, { after }));
  const key = page && `terms:v2:${String(page.generation)}:${await chatHash(after)}`;
  if (cache && key) {
    const hit = await cache.get(key).catch(() => null);
    if (hit !== null) return hit;
  }
  const results = await listTerms.run(DB, { after });
  const body = JSON.stringify({
    terms: results.slice(0, 100),
    next: results.length > 100 ? results[99]!.id : null,
  });
  if (cache && key)
    waitUntil(cache.put(key, body, { expirationTtl: 91 * 24 * 60 * 60 }).catch(() => {}));
  return body;
}

export const dictionary = new Hono<ApiEnv>();
dictionary.get('/terms', async (c) => {
  const after = c.req.query('after') ?? '';
  if (after.length > 200) fail(400, 'invalid_cursor');
  const body = await publishedPage(c.env, after, (task) => c.executionCtx.waitUntil(task));
  return c.body(body, 200, { 'Content-Type': 'application/json' });
});

const privateRoutes = authenticatedRoutes();
privateRoutes.use('*', async (c, next) => {
  c.header('Cache-Control', 'no-store');
  await next();
});
privateRoutes.post('/commands', async (c) =>
  c.json(await applyDictionaryCommand(c.env.DB, c.get('uid'), await c.req.json())),
);
privateRoutes.on(['QUERY', 'POST'], '/directory', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'dictionary:view');
  const input = object(await c.req.json(), ['filter', 'search', 'after']);
  const filter = text(input.filter, 16);
  if (!['all', 'creations', 'edits', 'retired', 'pending'].includes(filter))
    fail(400, 'invalid_filter');
  const search = input.search == null || input.search === '' ? '' : text(input.search, 200);
  const after = input.after == null ? null : object(input.after, ['name', 'id', 'source']);
  const source = after ? text(after.source, 16) : '';
  if (after && !['term', 'creation', 'retired'].includes(source)) fail(400, 'invalid_cursor');
  const rows = await listDirectory.run(c.env.DB, {
    uid,
    filter,
    search,
    name: after ? text(after.name, 200) : '',
    id: after ? text(after.id, 200) : '',
    source,
  });
  const last = rows[49];
  return c.json({
    entries: rows.slice(0, 50),
    next: last && rows.length > 50 ? { name: last.name, id: last.id, source: last.source } : null,
  });
});
function duplicateSummary(row: Awaited<ReturnType<typeof reviewDuplicates.run>>) {
  if (!row) return null;
  const { complete, matches } = JSON.parse(row.duplicates) as DuplicateCheck;
  const terms = row.candidates;
  if (terms.length !== matches.length || matches.length > 3) return null;
  const candidates = [];
  for (const { id, revision, exact, relation } of matches) {
    const term = terms.find((t) => t.id === id && t.current_revision_id === revision);
    if (!term) return null;
    candidates.push({ ...term, exact, relation });
  }
  return { complete, matches: candidates };
}

privateRoutes.on(['QUERY', 'POST'], '/detail', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'dictionary:view');
  const input = object(await c.req.json(), ['source', 'id', 'after']);
  const source = text(input.source, 16);
  const id = text(input.id, 200);
  const cursor = input.after == null ? null : object(input.after, ['id', 'time']);
  const after = cursor ? text(cursor.id, 200) : '';
  // Keep full definitions below the Admin client's 512 KiB response limit.
  if (source === 'history') {
    const time = cursor ? cursor.time : Number.MAX_SAFE_INTEGER;
    if (typeof time !== 'number' || !Number.isSafeInteger(time) || time < 0)
      fail(400, 'invalid_cursor');
    const rows = await history.run(c.env.DB, { uid, id, time, after });
    const last = rows[14];
    return c.json({
      items: rows.slice(0, 15),
      next: last && rows.length > 15 ? { time: last.published_at, id: last.id } : null,
    });
  }
  if (!['term', 'creation', 'retired'].includes(source)) fail(400, 'invalid_source');
  const query = detail.bindParams({ uid, id, source });
  let result;
  let rows: Awaited<ReturnType<typeof edits.run>> = [];
  let comparison = null;
  if (source === 'term') {
    [result, rows] = await batch(c.env.DB, [query, edits.bindParams({ uid, id, after })]);
  } else if (source === 'creation') {
    [result, comparison] = await batch(c.env.DB, [
      query,
      reviewDuplicates.bindParams({ suggestion: id }),
    ]);
  } else {
    result = await detail.run(c.env.DB, { uid, id, source });
  }
  if (!result) fail(404, 'not_found');
  const { verdict, evaluated_at, ...entry } = result;
  const review: unknown = verdict && JSON.parse(verdict);
  return c.json({
    entry,
    ai_review:
      validVerdict(review) && !(source === 'creation' && review.recommendation === 'keep')
        ? { ...review, evaluated_at }
        : null,
    ...(source === 'creation' && { duplicate_check: duplicateSummary(comparison) }),
    items: rows.slice(0, 15),
    next: rows.length > 15 ? { id: rows[14]!.id } : null,
  });
});
privateRoutes.get('/pending', async (c) => {
  const after = c.req.query('after') ?? '';
  if (after.length > 36) fail(400, 'invalid_cursor');
  const term = c.req.query('term_id');
  if (term !== undefined) text(term, 200);
  const results = await listPending.run(c.env.DB, {
    uid: c.get('uid'),
    after,
    term_id: term ?? null,
  });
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
  const results = await listReview.run(c.env.DB, { uid, after });
  return c.json({
    suggestions: results.slice(0, 50),
    next: results.length > 50 ? results[49]!.id : null,
  });
});
privateRoutes.get('/retired', async (c) => {
  const uid = c.get('uid');
  await requireGrant(c.env.DB, uid, 'dictionary:view');
  const after = c.req.query('after') ?? '';
  if (after.length > 200) fail(400, 'invalid_cursor');
  const results = await listRetired.run(c.env.DB, { uid, after });
  return c.json({
    terms: results.slice(0, 50),
    next: results.length > 50 ? results[49]!.id : null,
  });
});
privateRoutes.get('/revisions/:term', async (c) => {
  await requireGrant(c.env.DB, c.get('uid'), 'dictionary:view');
  const after = c.req.query('after') ?? '';
  if (after.length > 200) fail(400, 'invalid_cursor');
  const results = await listRevisions.run(c.env.DB, {
    term_id: text(c.req.param('term'), 200),
    after,
    uid: c.get('uid'),
  });
  return c.json({
    revisions: results.slice(0, 50),
    next: results.length > 50 ? results[49]!.id : null,
  });
});
dictionary.route('/', privateRoutes);
