import assert from 'node:assert/strict';
import { test } from 'node:test';
import { migrationStatements } from '@mymada/db/migrations';
import { emptyD1 } from './database.ts';
import { outbox, reviewDuplicates } from '@mymada/db/dictionary';
import { enqueueReviews, reviewStore } from '../src/dictionary-ai.ts';
import { applyDictionaryCommand } from '../src/dictionary.ts';

await test('dictionary AI claims are bounded, single-use and invalidated by edits and moderation', async (t) => {
  const db = await emptyD1(t);
  for (const sql of migrationStatements()) await db.prepare(sql).run();
  const store = reviewStore({ DB: db }, () => {});
  const sent: unknown[] = [];
  const enqueue = async () => {
    sent.length = 0;
    await enqueueReviews(
      {
        DB: db,
        DICTIONARY_AI: {
          async sendBatch(messages) {
            sent.push(...messages);
            return { metadata: { metrics: { backlogBytes: 0, backlogCount: 0 } } };
          },
        },
      },
      await outbox.run(db),
    );
    return sent;
  };
  const save = (user: string, term_id: string | null) =>
    applyDictionaryCommand(db, user, {
      kind: 'save',
      id: crypto.randomUUID(),
      name: 'term',
      definition: 'definition',
      term_id,
    });
  const verdict = {
    recommendation: 'keep' as const,
    draft: null,
    reason: 'בדיקה',
    disagreement: false,
    suspicious: false,
  };
  const original = await save('admin', null);
  const suggestion = original.suggestion_id!;
  assert.deepEqual(await enqueue(), [{ body: { type: 'dictionary.evaluate', suggestion } }]);
  const initial = await store.claim({ suggestion });
  assert.ok(initial);
  assert.deepEqual(initial.input, {
    current: null,
    edits: [{ name: 'term', definition: 'definition' }],
  });
  assert.equal(await store.claim({ suggestion }), null);
  const created = await applyDictionaryCommand(db, 'admin', {
    kind: 'save',
    id: crypto.randomUUID(),
    suggestion_id: suggestion,
    term_id: null,
    name: 'term',
    definition: 'updated',
  });
  const revised = await store.claim({ suggestion });
  assert.ok(revised);
  assert.equal(revised.input.edits[0]?.definition, 'updated');
  const creationReview = () =>
    db
      .prepare('SELECT verdict FROM dictionary_ai_reviews WHERE suggestion_id=?')
      .bind(suggestion)
      .first();
  const draft = { ...verdict, recommendation: 'draft' as const, draft: revised.input.edits[0]! };
  await store.finish(initial.claim, draft);
  await store.finish(revised.claim, verdict);
  assert.deepEqual(await creationReview(), { verdict: null });
  await store.finish(revised.claim, draft);
  assert.deepEqual(await creationReview(), { verdict: JSON.stringify(draft) });
  await db.prepare("INSERT INTO user_permissions VALUES ('admin','dictionary:view')").run();
  await db.prepare("INSERT INTO user_permissions VALUES ('admin','dictionary:approve')").run();
  const other = await save('other', null);
  const otherTarget = { suggestion: other.suggestion_id! };
  assert.equal((await enqueue()).length, 2);
  const pending = await store.claim(otherTarget);
  assert.ok(pending);
  await applyDictionaryCommand(db, 'admin', {
    kind: 'reject',
    id: crypto.randomUUID(),
    suggestion_id: other.suggestion_id,
    suggestion_version: other.id,
  });
  await store.finish(pending.claim, draft);
  assert.equal(await store.claim(otherTarget), null);
  assert.deepEqual(await creationReview(), { verdict: JSON.stringify(draft) });
  assert.deepEqual(await enqueue(), [{ body: { type: 'dictionary.evaluate', suggestion } }]);
  const approved = await applyDictionaryCommand(db, 'admin', {
    kind: 'approve',
    id: crypto.randomUUID(),
    suggestion_id: created.suggestion_id,
    suggestion_version: created.id,
    current_revision_id: null,
  });
  const term = approved.revision_id!;
  assert.equal(await creationReview(), null);
  assert.equal(await store.claim({ suggestion }), null);
  assert.deepEqual(await enqueue(), []);
  assert.equal(await store.claim({ term }), null);
  await save('first', term);
  const a = await store.claim({ term });
  assert.ok(a);
  assert.equal(a.catalog, undefined);
  assert.deepEqual(a.input.edits, [{ name: 'term', definition: 'definition' }]);
  assert.deepEqual(a.input.current, { name: 'term', definition: 'updated' });
  assert.equal(await store.claim({ term }), null);
  const second = await save('second', term);
  assert.deepEqual(await enqueue(), [{ body: { type: 'dictionary.evaluate', term } }]);
  const b = await store.claim({ term });
  assert.equal(b?.input.edits.length, 2);
  const read = () =>
    db.prepare('SELECT verdict FROM dictionary_ai_reviews WHERE term_id=?').bind(term).first();
  await store.finish(a.claim, verdict);
  assert.deepEqual(await read(), { verdict: null });
  await store.finish(b!.claim, verdict);
  await store.finish(b!.claim, { ...verdict, reason: 'overwrite' });
  assert.deepEqual(await read(), { verdict: JSON.stringify(verdict) });
  await applyDictionaryCommand(db, 'admin', {
    kind: 'reject',
    id: crypto.randomUUID(),
    suggestion_id: second.suggestion_id,
    suggestion_version: second.id,
  });
  assert.equal(await read(), null);
  assert.ok(await store.claim({ term }));
  await save('first', term);
  assert.equal(await read(), null);
  assert.ok(await store.claim({ term }));
  for (let i = 0; i < 8; i++) await save(`extra-${i}`, term);
  assert.equal(await store.claim({ term }), null);
  const duplicate = (await save('proposer', null)).suggestion_id!;
  const check = async () => {
    const row = await reviewDuplicates.run(db, { suggestion: duplicate });
    return row?.duplicates ? JSON.parse(row.duplicates) : null;
  };
  const job = await store.claim({ suggestion: duplicate });
  assert.ok(job?.catalog);
  assert.deepEqual(job.catalog.terms, [
    { id: term, current_revision_id: term, name: 'term', definition: 'updated' },
  ]);
  const matches = [{ id: term, revision: term, exact: true, relation: 'unchecked' }];
  assert.deepEqual(await check(), { generation: job.catalog.generation, complete: false, matches });
  const result = {
    generation: job.catalog.generation,
    complete: true,
    matches: [{ id: term, revision: term, exact: true, relation: 'same' as const }],
  };
  await store.finish(job.claim, draft, result);
  assert.deepEqual(await check(), result);
  await applyDictionaryCommand(db, 'admin', {
    kind: 'retire',
    id: crypto.randomUUID(),
    term_id: term,
    current_revision_id: approved.revision_id,
  });
  assert.equal(await read(), null);
  assert.equal(await store.claim({ term }), null);
  assert.equal(await check(), null);
  await applyDictionaryCommand(db, 'admin', {
    kind: 'reject',
    id: crypto.randomUUID(),
    suggestion_id: duplicate,
    suggestion_version: duplicate,
  });
  assert.deepEqual(await enqueue(), []);
});
