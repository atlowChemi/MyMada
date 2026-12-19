import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Miniflare } from 'miniflare';
import { migrationStatements } from '../scripts/migrations.ts';
import {
  applyDictionaryIngestion,
  dictionaryHash,
  inspectDictionary,
  prepareDictionaryIngestion,
} from '../scripts/prepare-dictionary-ingestion.ts';
import { applyDictionaryCommand } from '../src/dictionary.ts';

const project = 'dictionary-test';
const source = (entries: Record<string, Record<string, unknown>>) =>
  JSON.stringify({
    project,
    readTime: '2026-01-01T00:00:00.000Z',
    pages: [
      {
        documents: Object.entries(entries).map(([id, value]) => ({
          name: `projects/${project}/databases/(default)/documents/dictionary/${id}`,
          fields: Object.fromEntries(
            Object.entries({ key: id, ...value }).map(([key, value]) => [
              key,
              typeof value === 'boolean' ? { booleanValue: value } : { stringValue: value },
            ]),
          ),
        })),
      },
    ],
  });
const input = source({
  published: {
    approved: true,
    name: ' original ',
    definition: 'definition',
    newName: 'reviewed edit',
  },
  new: { approved: false, name: 'new term', definition: 'proposal' },
  excluded: { approved: false, name: 'not selected', definition: 'stay private' },
});
const planHash = (plan: unknown) => dictionaryHash(JSON.stringify(plan));

await test('dictionary planner preserves identity/text, excludes proposals by default and rejects ambiguous/stale review', () => {
  const inspected = inspectDictionary(input, project);
  assert.equal(inspected.summary.published, 1);
  assert.equal(inspected.summary.pendingNew, 2);
  assert.equal(inspected.summary.pendingName, 1);
  const plan = prepareDictionaryIngestion(input, project);
  assert.equal(plan.snapshots.length, 1);
  assert.equal(plan.snapshots[0]!.term_id, 'published');
  assert.equal(plan.snapshots[0]!.name, ' original ');
  assert.equal(plan.snapshots[0]!.approved_by, null);
  assert.equal(plan.summary.excludedProposals, 3);
  assert.throws(() => prepareDictionaryIngestion(input, 'wrong-project'), /Project mismatch/);
  assert.throws(
    () =>
      prepareDictionaryIngestion(input, project, {
        sourceSha256: 'stale',
        reviewedBy: 'reviewer',
        accepted: [],
      }),
    /Review source changed/,
  );
  assert.throws(
    () =>
      prepareDictionaryIngestion(input, project, {
        sourceSha256: plan.sourceSha256,
        reviewedBy: 'reviewer',
        accepted: [{ id: 'published', proposalHash: 'changed' }],
      }),
    /stale reviewed proposal/,
  );
  for (const fields of [
    { approved: true, name: '', definition: 'a' },
    { approved: true, name: 'a', definition: '\u0000' },
    { approved: true, name: 'a', definition: 'a', newName: 4 },
    { approved: false, name: 'a', definition: 'a', newName: 'ambiguous' },
    { approved: true, name: 'a', definition: 'a', owner: 'private metadata' },
  ]) {
    const malformed = source({ invalid: fields });
    assert.equal(inspectDictionary(malformed, project).summary.malformed, 1);
    assert.throws(() => prepareDictionaryIngestion(malformed, project), /malformed source/);
  }
  const keyMismatch = source({
    'document-id': { key: 'untrusted', approved: true, name: 'a', definition: 'b' },
  });
  assert.equal(inspectDictionary(keyMismatch, project).summary.keyMismatches, 1);
  assert.equal(
    prepareDictionaryIngestion(keyMismatch, project).snapshots[0]!.term_id,
    'document-id',
  );
});

await test('dictionary D1 import is atomic, idempotent and never overwrites live publication or fabricates legacy identities', async () => {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'dictionary-import',
          compatibilityDate: '2026-12-08',
          env: { DB: { type: 'd1', name: 'dictionary-import' } },
          manifest: {
            mainModule: 'index.js',
            modules: {
              'index.js': {
                type: 'esm',
                contents: 'export default {fetch(){return new Response("ok")}}',
              },
            },
          },
        },
      },
    ],
  });
  try {
    const db = await mf.getD1Database('DB');
    for (const sql of migrationStatements()) await db.prepare(sql).run();
    const published = prepareDictionaryIngestion(input, project);
    const apply = (plan: typeof published) => applyDictionaryIngestion(db, plan, planHash(plan));
    await assert.rejects(
      applyDictionaryIngestion(db, published, 'changed'),
      /Reviewed plan changed/,
    );
    await Promise.all([apply(published), apply(published)]);
    assert.equal((await db.prepare('SELECT count(*) n FROM dictionary_terms').first())!.n, 1);
    assert.equal((await db.prepare('SELECT count(*) n FROM dictionary_revisions').first())!.n, 1);
    assert.equal((await db.prepare('SELECT count(*) n FROM dictionary_suggestions').first())!.n, 0);
    assert.equal((await db.prepare('SELECT count(*) n FROM users').first())!.n, 0);
    assert.equal((await db.prepare('SELECT count(*) n FROM dictionary_sync_outbox').first())!.n, 1);
    const conflicting = prepareDictionaryIngestion(
      source({
        published: { approved: true, name: 'changed source', definition: 'definition' },
      }),
      project,
    );
    await assert.rejects(apply(conflicting), /immutable_dictionary_revision/);
    const review = inspectDictionary(input, project);
    const selected = prepareDictionaryIngestion(input, project, {
      sourceSha256: published.sourceSha256,
      reviewedBy: 'reviewer',
      accepted: review.rows
        .filter((r) => r.id !== 'excluded')
        .map((r) => ({ id: r.id, proposalHash: r.proposalHash! })),
    });
    await assert.rejects(apply(selected), /NOT NULL/);
    assert.equal((await db.prepare('SELECT count(*) n FROM dictionary_terms').first())!.n, 1);
    await db.prepare("INSERT INTO users(firebase_uid) VALUES('reviewer')").run();
    await db.prepare("INSERT INTO user_permissions VALUES('reviewer','dictionary:view')").run();
    await assert.rejects(apply(selected), /NOT NULL/);
    await db.prepare("INSERT INTO user_permissions VALUES('reviewer','dictionary:approve')").run();
    await apply(selected);
    const snapshots = await db.prepare('SELECT * FROM dictionary_revisions ORDER BY id').all();
    const outbox = await db.prepare('SELECT * FROM dictionary_sync_outbox ORDER BY seq').all();
    await apply(selected);
    assert.deepEqual(
      await db.prepare('SELECT * FROM dictionary_revisions ORDER BY id').all(),
      snapshots,
    );
    assert.deepEqual(
      await db.prepare('SELECT * FROM dictionary_sync_outbox ORDER BY seq').all(),
      outbox,
    );
    assert.equal((await db.prepare('SELECT count(*) n FROM dictionary_terms').first())!.n, 2);
    assert.equal(
      (await db
        .prepare('SELECT count(*) n FROM dictionary_revisions WHERE approved_by IS NULL')
        .first())!.n,
      1,
    );
    assert.equal(
      (await db
        .prepare(
          'SELECT count(*) n FROM dictionary_revisions WHERE approved_by=? AND suggestion_id IS NULL',
        )
        .bind('reviewer')
        .first())!.n,
      2,
    );
    assert.equal(
      await db.prepare("SELECT id FROM dictionary_terms WHERE id='excluded'").first(),
      null,
    );
    const save = await applyDictionaryCommand(db, 'installation', {
      id: crypto.randomUUID(),
      kind: 'save',
      term_id: 'published',
      name: 'live update',
      definition: 'live',
    });
    const current = await db
      .prepare("SELECT current_revision_id FROM dictionary_terms WHERE id='published'")
      .first<{ current_revision_id: string }>();
    assert.equal(
      (
        await applyDictionaryCommand(db, 'reviewer', {
          id: crypto.randomUUID(),
          kind: 'approve',
          suggestion_id: save.suggestion_id,
          suggestion_version: save.id,
          current_revision_id: current!.current_revision_id,
        })
      ).result,
      'accepted',
    );
    await apply(selected);
    assert.equal(
      (await db.prepare("SELECT name FROM dictionary_terms WHERE id='published'").first())!.name,
      'live update',
    );
    // A newly selected historical edit cannot replace an intervening live revision.
    const lateSource = source({
      late: { approved: true, name: 'initial', definition: 'base', newName: 'old proposal' },
    });
    await apply(prepareDictionaryIngestion(lateSource, project));
    const lateSave = await applyDictionaryCommand(db, 'installation', {
      id: crypto.randomUUID(),
      kind: 'save',
      term_id: 'late',
      name: 'newer',
      definition: 'newer',
    });
    const lateCurrent = await db
      .prepare("SELECT current_revision_id FROM dictionary_terms WHERE id='late'")
      .first<{ current_revision_id: string }>();
    await applyDictionaryCommand(db, 'reviewer', {
      id: crypto.randomUUID(),
      kind: 'approve',
      suggestion_id: lateSave.suggestion_id,
      suggestion_version: lateSave.id,
      current_revision_id: lateCurrent!.current_revision_id,
    });
    const lateReview = inspectDictionary(lateSource, project);
    await assert.rejects(
      apply(
        prepareDictionaryIngestion(lateSource, project, {
          sourceSha256: lateReview.sourceSha256,
          reviewedBy: 'reviewer',
          accepted: [{ id: 'late', proposalHash: lateReview.rows[0]!.proposalHash! }],
        }),
      ),
      /NOT NULL/,
    );
    assert.equal(
      (await db.prepare("SELECT name FROM dictionary_terms WHERE id='late'").first())!.name,
      'newer',
    );
    // Existing unrelated publication with the same ID rolls back the complete import.
    const collision = prepareDictionaryIngestion(
      source({
        'a-before-collision': { approved: true, name: 'a', definition: 'b' },
        new: { approved: true, name: 'collision', definition: 'b' },
      }),
      project,
    );
    await assert.rejects(apply(collision), /NOT NULL/);
    assert.equal(
      await db.prepare("SELECT id FROM dictionary_terms WHERE id='a-before-collision'").first(),
      null,
    );
    assert.deepEqual((await db.prepare('PRAGMA foreign_key_check').all()).results, []);
  } finally {
    await mf.dispose();
  }
});
