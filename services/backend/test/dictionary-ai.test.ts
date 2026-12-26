import assert from 'node:assert/strict';
import { test } from 'node:test';
import { migrationStatements } from '@mymada/db/migrations';
import { emptyD1 } from './database.ts';
import { outbox } from '@mymada/db/dictionary';
import { enqueueReviews, reviewStore } from '../src/dictionary-ai.ts';
import { applyDictionaryCommand } from '../src/dictionary.ts';

await test('dictionary AI claims are bounded, single-use and invalidated by edits and moderation', async (t) => {
  const db = await emptyD1(t);
  for (const sql of migrationStatements()) await db.prepare(sql).run();
  const store = reviewStore(db);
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
  const created = await save('admin', null);
  assert.deepEqual(await enqueue(), []);
  await db.prepare("INSERT INTO user_permissions VALUES ('admin','dictionary:view')").run();
  await db.prepare("INSERT INTO user_permissions VALUES ('admin','dictionary:approve')").run();
  const approved = await applyDictionaryCommand(db, 'admin', {
    kind: 'approve',
    id: crypto.randomUUID(),
    suggestion_id: created.suggestion_id,
    suggestion_version: created.id,
    current_revision_id: null,
  });
  const term = approved.revision_id!;
  assert.equal(await store.claim(term), null);
  await save('first', term);
  const a = await store.claim(term);
  assert.ok(a);
  assert.deepEqual(a.input.edits, [{ name: 'term', definition: 'definition' }]);
  assert.equal(await store.claim(term), null);
  const second = await save('second', term);
  assert.deepEqual(await enqueue(), [
    { body: { type: 'dictionary.evaluate', term }, delaySeconds: 60 },
  ]);
  const b = await store.claim(term);
  assert.equal(b?.input.edits.length, 2);
  const verdict = {
    recommendation: 'keep' as const,
    draft: null,
    reason: 'בדיקה',
    disagreement: false,
    suspicious: false,
  };
  const read = () =>
    db.prepare('SELECT verdict FROM dictionary_ai_reviews WHERE term_id=?').bind(term).first();
  await store.finish(term, a.claim, verdict);
  assert.deepEqual(await read(), { verdict: null });
  await store.finish(term, b!.claim, verdict);
  await store.finish(term, b!.claim, { ...verdict, reason: 'overwrite' });
  assert.deepEqual(await read(), { verdict: JSON.stringify(verdict) });
  await applyDictionaryCommand(db, 'admin', {
    kind: 'reject',
    id: crypto.randomUUID(),
    suggestion_id: second.suggestion_id,
    suggestion_version: second.id,
  });
  assert.equal(await read(), null);
  assert.ok(await store.claim(term));
  await save('first', term);
  assert.equal(await read(), null);
  assert.equal(await db.prepare('SELECT attempts FROM dictionary_ai_budget').first('attempts'), 3);
  await db.prepare('UPDATE dictionary_ai_budget SET attempts=20').run();
  assert.equal(await store.claim(term), null);
  await db.prepare('UPDATE dictionary_ai_budget SET day=day-1').run();
  assert.ok(await store.claim(term));
  for (let i = 0; i < 8; i++) await save(`extra-${i}`, term);
  assert.equal(await store.claim(term), null);
  assert.equal(await db.prepare('SELECT attempts FROM dictionary_ai_budget').first('attempts'), 1);
  await applyDictionaryCommand(db, 'admin', {
    kind: 'retire',
    id: crypto.randomUUID(),
    term_id: term,
    current_revision_id: approved.revision_id,
  });
  assert.equal(await read(), null);
  assert.equal(await store.claim(term), null);
  assert.deepEqual(await enqueue(), []);
});
