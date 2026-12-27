import {
  claimReview,
  finishReview,
  reviewInputs,
  reviewTarget,
  recordExact,
} from '@mymada/db/dictionary';
import type { ApiBindings } from './http.ts';
import {
  exactMatches,
  validVerdict,
  type ReviewStore,
  type Published,
  type DuplicateCheck,
} from '@mymada/common/dictionary-ai';
import { publishedPage } from './dictionary.ts';
import { batch } from 'reylo';

// The existing sync drain provides an ordered window of at most 100 committed changes.
export async function enqueueReviews(
  { DB, DICTIONARY_AI }: Pick<ApiBindings, 'DB' | 'DICTIONARY_AI'>,
  changes: readonly { seq: number; table_name: string }[],
) {
  if (!DICTIONARY_AI || !changes.some((row) => row.table_name === 'dictionary_suggestions')) return;
  try {
    const targets = await reviewTarget.run(DB, {
      first: changes[0]!.seq,
      last: changes.at(-1)!.seq,
    });
    if (targets.length)
      await DICTIONARY_AI.sendBatch(
        targets.map(({ term_id, suggestion_id }) => ({
          body: {
            type: 'dictionary.evaluate' as const,
            ...(term_id ? { term: term_id } : { suggestion: suggestion_id! }),
          },
        })),
      );
  } catch {
    // Best effort: AI availability must never block dictionary sync or notifications.
    console.warn('Dictionary review enqueue failed');
  }
}

type PageEnv = Pick<ApiBindings, 'DB' | 'PUBLISHED_DICTIONARY'>;
async function loadCatalog(
  env: PageEnv,
  generation: number,
  waitUntil: (task: Promise<unknown>) => void,
) {
  const terms: Published[] = [];
  let after = '';
  for (let i = 0; i < 5; i++) {
    const { terms: rows, next } = JSON.parse(await publishedPage(env, after, waitUntil)) as {
      terms: Published[];
      next: string | null;
    };
    if (
      !Array.isArray(rows) ||
      rows.length > 100 ||
      !rows.every((row) =>
        [row.id, row.current_revision_id, row.name, row.definition].every(
          (v) => typeof v === 'string' && v.length,
        ),
      )
    )
      return;
    terms.push(...rows);
    if (next === null) return { generation, terms };
    if (typeof next !== 'string' || next !== rows.at(-1)?.id || next === after) return;
    after = next;
  }
  // Never report a negative result for a partial dictionary.
}

export function reviewStore(
  env: PageEnv,
  waitUntil: (task: Promise<unknown>) => void,
): ReviewStore {
  const db = env.DB;
  return {
    async claim(target) {
      const now = Date.now();
      const claim = crypto.randomUUID();
      const key =
        'term' in target
          ? { term: target.term, suggestion: null }
          : { term: null, suggestion: target.suggestion };
      // Claim and load the complete snapshot in one transaction, even on redelivery.
      const [, rows] = await batch(db, [
        claimReview.bindParams({ ...key, claim, now, expired: now - 120_000 }),
        reviewInputs.bindParams({ claim }),
      ]);
      if (!rows.length) return null;
      const { name, definition, generation } = rows[0]!;
      const edits = rows.map((r) => ({ name: r.edit_name, definition: r.edit_definition }));
      const catalog =
        generation !== null
          ? await loadCatalog(env, generation, waitUntil).catch(() => undefined)
          : undefined;
      if (catalog) {
        const exact = exactMatches(catalog.terms, edits[0]!);
        if (exact.length) {
          // Preserve deterministic matches even if AI is unavailable or over quota.
          const check: DuplicateCheck = {
            generation: catalog.generation,
            complete: false,
            matches: exact.slice(0, 3).map((t) => ({
              id: t.id,
              revision: t.current_revision_id,
              exact: true,
              relation: 'unchecked',
            })),
          };
          await recordExact.run(db, { claim, duplicates: JSON.stringify(check) });
        }
      }
      return {
        claim,
        catalog,
        input: {
          current: name === null || definition === null ? null : { name, definition },
          edits,
        },
      };
    },
    async finish(claim, verdict, duplicates) {
      if (!validVerdict(verdict)) throw new Error('Invalid dictionary review');
      if (
        duplicates &&
        (verdict.suspicious ||
          !Number.isSafeInteger(duplicates.generation) ||
          typeof duplicates.complete !== 'boolean' ||
          Object.keys(duplicates).length !== 3 ||
          !Array.isArray(duplicates.matches) ||
          duplicates.matches.length > 3 ||
          !duplicates.matches.every(
            (m) =>
              Object.keys(m).length === 4 &&
              typeof m.exact === 'boolean' &&
              typeof m.id === 'string' &&
              m.id.length <= 200 &&
              typeof m.revision === 'string' &&
              m.revision.length <= 200 &&
              ['same', 'related', 'uncertain'].includes(m.relation),
          ))
      )
        throw new Error('Invalid duplicate check');
      await finishReview.run(db, {
        claim,
        duplicates: duplicates ? JSON.stringify(duplicates) : null,
        verdict: JSON.stringify(verdict),
        now: Date.now(),
      });
    },
  };
}
