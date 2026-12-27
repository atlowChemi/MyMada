import { claimReview, finishReview, reviewInputs, reviewTarget } from '@mymada/db/dictionary';
import type { ApiBindings } from './http.ts';
import { validVerdict, type ReviewStore } from '@mymada/common/dictionary-ai';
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

export function reviewStore(db: D1Database): ReviewStore {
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
      const { name, definition } = rows[0]!;
      return {
        claim,
        input: {
          current: name === null || definition === null ? null : { name, definition },
          edits: rows.map((r) => ({ name: r.edit_name, definition: r.edit_definition })),
        },
      };
    },
    async finish(claim, verdict) {
      if (!validVerdict(verdict)) throw new Error('Invalid dictionary review');
      await finishReview.run(db, {
        claim,
        verdict: JSON.stringify(verdict),
        now: Date.now(),
      });
    },
  };
}
