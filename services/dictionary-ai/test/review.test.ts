import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { DuplicateCheck, Verdict } from '@mymada/common/dictionary-ai';
import { processReview, retryDelay } from '../src/index.ts';
import config from '../cloudflare.config.ts';

const entry = { name: 'CPR', definition: 'החייאה' };
const draft = { name: 'CPR', definition: 'החייאת לב־ריאה' };
const event = { type: 'dictionary.evaluate', term: 'private-id' } as const;
const pick = { pick: 'a', suspicious: 'no', ...draft, reason: 'תיקון' };

await test('only daily exhaustion waits for UTC reset, never retrying inside the claim lease', () => {
  const exhausted = new Error('3036: Account limited');
  assert.equal(retryDelay(exhausted, Date.parse('2026-12-26T10:00:00Z')), 14 * 3600);
  assert.equal(retryDelay(exhausted, Date.parse('2026-12-26T23:59:55Z')), 180);
  assert.equal(retryDelay(new Error('3040: Out of Capacity')), 180);
  assert.equal(retryDelay(new Error('429: Too many requests')), 180);
});

async function run(
  answer: unknown,
  { flag = 'no', definition = entry.definition, creation = false } = {},
) {
  const saved: Verdict[] = [];
  const calls: string[] = [];
  const message = creation ? { type: event.type, suggestion: 'private-id' } : event;
  await processReview(message, {
    REVIEWS: {
      async claim(target) {
        assert.deepEqual(target, message);
        return {
          claim: 'opaque',
          input: { current: creation ? null : { ...entry, definition }, edits: [draft] },
        };
      },
      async finish(claim, result) {
        assert.equal(claim, 'opaque');
        saved.push(result);
      },
    },
    AI: {
      async run(model, body) {
        calls.push(model);
        assert.doesNotMatch(JSON.stringify(body), /private-id|opaque|"tools"/);
        if (creation) assert.doesNotMatch(JSON.stringify(body), /"keep"|"current"/);
        if (model === '@cf/cloudflare/clef-2')
          return {
            answers: { pick: { choice: creation ? 'a' : 'keep' }, suspicious: { choice: flag } },
          };
        assert.equal(model, '@cf/qwen/qwen3.8-27b');
        return {
          choices: [{ finish_reason: 'stop', message: { content: JSON.stringify(answer) } }],
        };
      },
    },
  });
  return { calls, saved };
}

await test('new entries can yield a draft or human review but never keep', async () => {
  const create = (choice: string) => run({ ...pick, pick: choice }, { creation: true });
  assert.deepEqual((await create('a')).saved[0]?.draft, draft);
  assert.equal((await create('review')).saved[0]?.recommendation, 'review');
  assert.deepEqual((await create('keep')).saved, []);
});

await test('duplicate selection accepts only published names, preserves exact matches and treats disagreement as uncertain', async () => {
  async function check(matches: string[], { name = 'החייאה', suspicious = 'no' } = {}) {
    const terms = [
      { ...entry, id: 'private-id', current_revision_id: 'private-revision' },
      {
        name: 'VF',
        definition: 'unselected text',
        id: 'other-id',
        current_revision_id: 'other-revision',
      },
    ];
    let result: { verdict: Verdict; duplicates?: DuplicateCheck } | undefined;
    await processReview(
      { type: event.type, suggestion: 'proposal-id' },
      {
        REVIEWS: {
          async claim() {
            return {
              claim: 'opaque',
              input: { current: null, edits: [{ ...draft, name }] },
              catalog: { generation: 5, terms },
            };
          },
          async finish(_, verdict, duplicates) {
            result = { verdict, duplicates };
          },
        },
        AI: {
          async run(model, body) {
            const text = JSON.stringify(body);
            assert.doesNotMatch(
              text,
              /private-id|private-revision|other-id|other-revision|unselected text|opaque|proposal-id/,
            );
            const candidate = text.includes('"matches"');
            const compare = text.includes('reference0');
            if (compare) {
              const choices = JSON.parse(text);
              if (model.includes('clef'))
                assert.deepEqual(Object.keys(choices.questions.pick.criteria), ['review', 'a']);
              else
                assert.deepEqual(choices.response_format.json_schema.schema.properties.pick.enum, [
                  'review',
                  'a',
                ]);
            }
            if (model.includes('clef'))
              return {
                answers: {
                  pick: { choice: 'a' },
                  suspicious: { choice: 'no' },
                  reference0: { choice: 'related' },
                },
              };
            const answer = candidate
              ? { matches, suspicious }
              : compare
                ? { ...pick, reference0: 'same' }
                : pick;
            return {
              choices: [{ finish_reason: 'stop', message: { content: JSON.stringify(answer) } }],
            };
          },
        },
      },
    );
    return result;
  }
  const match = await check(['CPR']);
  assert.equal(match?.verdict.disagreement, true);
  assert.deepEqual(match?.duplicates, {
    generation: 5,
    complete: true,
    matches: [
      { id: 'private-id', revision: 'private-revision', exact: false, relation: 'uncertain' },
    ],
  });
  assert.equal((await check([], { name: 'c.p.r.' }))?.duplicates?.matches[0]?.exact, true);
  assert.deepEqual((await check([]))?.duplicates, { generation: 5, complete: true, matches: [] });
  assert.equal((await check(['n123']))?.duplicates, undefined);
  const suspicious = await check(['CPR'], { suspicious: 'yes' });
  assert.equal(suspicious?.verdict.suspicious, true);
  assert.equal(suspicious?.verdict.draft, null);
  assert.equal(suspicious?.duplicates, undefined);
});

await test('queue only, no database, HTTP route or moderation bindings', () => {
  const { worker } = config({ mode: 'production', isPreview: false });
  assert.equal(worker.workersDev, false);
  assert.deepEqual(Object.keys(worker.env).sort(), ['AI', 'REVIEWS']);
  assert.equal(worker.env.REVIEWS.exportName, 'DictionaryReviewStore');
  assert.equal(worker.triggers[0]?.name, 'mymada-dictionary-ai-production');
});

await test('draft remains advisory and disagreement is retained', async () => {
  const { calls, saved } = await run(pick);
  assert.equal(calls.length, 2);
  assert.deepEqual(saved, [
    { recommendation: 'draft', draft, reason: 'תיקון', suspicious: false, disagreement: true },
  ]);
});

await test('either warning suppresses generated text, malformed choices and oversized inputs fail closed', async () => {
  for (const result of [
    await run(pick, { flag: 'yes' }),
    await run({ ...pick, suspicious: 'yes' }),
  ]) {
    assert.deepEqual(result.saved, [
      { recommendation: 'review', draft: null, reason: null, suspicious: true, disagreement: true },
    ]);
  }
  for (const bad of [
    { pick: 'b' },
    { pick: 'approve' },
    { reason: '\u202ehide' },
    { definition: 'https://invalid.example' },
    { sql: 'unexpected' },
  ]) {
    assert.deepEqual((await run({ ...pick, ...bad })).saved, []);
  }
  assert.deepEqual(await run(pick, { definition: 'א'.repeat(1500) }), { calls: [], saved: [] });
});
