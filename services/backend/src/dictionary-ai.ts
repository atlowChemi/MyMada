import { chargeReview, claimReview, finishReview, reviewInputs } from '@mymada/db/dictionary';
import { validVerdict, type ReviewStore } from '@mymada/common/dictionary-ai';
import { batch } from 'reylo';

export function reviewStore(db: D1Database): ReviewStore {
  return {
    async claim(term) {
      const now = Date.now();
      const day = Math.floor(now / 86_400_000);
      const key = { term, claim: crypto.randomUUID() };
      // Reserve quota and load the complete snapshot in one transaction, even on redelivery.
      const [, , rows] = await batch(db, [
        claimReview.bindParams({ ...key, now, day, expired: now - 120_000 }),
        chargeReview.bindParams({ ...key, day }),
        reviewInputs.bindParams(key),
      ]);
      if (!rows.length) return null;
      const { name, definition } = rows[0]!;
      return {
        claim: key.claim,
        input: {
          current: { name, definition },
          edits: rows.map((r) => ({ name: r.edit_name, definition: r.edit_definition })),
        },
      };
    },
    async finish(term, claim, verdict) {
      if (!validVerdict(verdict)) throw new Error('Invalid dictionary review');
      await finishReview.run(db, {
        term,
        claim,
        verdict: JSON.stringify(verdict),
        now: Date.now(),
      });
    },
  };
}
