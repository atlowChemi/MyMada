import assert from 'node:assert/strict';
import type { TestContext } from 'node:test';
import type { Miniflare } from 'miniflare';
import { D1ServerStorage } from '@syncular/server';
import {
  decodeMessage,
  decodeRowsSegment,
  encodeMessage,
  encodeSparseRow,
  PROTOCOL_WIRE_VERSION,
  registrationDigest,
  unitId,
  type RequestFrame,
  type RowValue,
} from '@syncular/core';
import { schema } from '../src/schema.ts';
import { dictionaryPartition } from '../src/dictionary-sync.ts';
import { applyDictionaryCommand, dictionary } from '../src/dictionary.ts';
import { reviewStore } from '../src/dictionary-ai.ts';
import { chatHash } from '../src/chat.ts';
import { pageGeneration } from '@mymada/db/dictionary';

export async function testDictionary(
  t: TestContext,
  mf: Miniflare,
  token: (uid: string) => Promise<string>,
) {
  const DB = await mf.getD1Database('DB');
  const api = async (
    uid: string | null,
    path: string,
    input?: unknown,
    method = input ? 'POST' : 'GET',
  ) =>
    mf.dispatchFetch(`https://backend/api/dictionary${path}`, {
      method,
      headers: {
        ...(uid ? { authorization: `Bearer ${await token(uid)}` } : {}),
        'content-type': 'application/json',
      },
      ...(input ? { body: JSON.stringify(input) } : {}),
    });
  const command = async (uid: string, input: Record<string, unknown>) => {
    const response = await api(uid, '/commands', { id: crypto.randomUUID(), ...input });
    assert.equal(response.status, 200, await response.clone().text());
    return response.json() as Promise<{
      id: string;
      result: string;
      suggestion_id: string;
      revision_id: string | null;
    }>;
  };
  const save = (uid: string, fields: Record<string, unknown> = {}) =>
    command(uid, { kind: 'save', name: 'שם', definition: 'הגדרה\nfull text', ...fields });
  const grant = async (uid: string, permissions: string[]) => {
    await DB.prepare('INSERT INTO users(firebase_uid) VALUES (?) ON CONFLICT DO NOTHING')
      .bind(uid)
      .run();
    for (const permission of permissions)
      await DB.prepare('INSERT INTO user_permissions VALUES (?,?)').bind(uid, permission).run();
  };
  await grant('dict-admin', ['dictionary:view', 'dictionary:approve']);
  await grant('dict-reviewer', ['dictionary:view']);
  const approve = (
    suggestion_id: string,
    suggestion_version: string,
    current_revision_id: string | null,
    fields: Record<string, unknown> = {},
  ) =>
    command('dict-admin', {
      kind: 'approve',
      suggestion_id,
      suggestion_version,
      current_revision_id,
      ...fields,
    });
  const pending = async (uid: string, query = '') =>
    (await (await api(uid, `/pending${query}`)).json()) as {
      suggestions: { id: string; name: string; definition: string; version: string }[];
    };
  let term: string, revision: string;
  await t.test(
    'dictionary public reads, private ownership, validation and exact retry receipts',
    async () => {
      assert.equal((await api(null, '/terms')).status, 200);
      assert.equal((await api(null, '/pending')).status, 401);
      assert.equal((await api(null, '/commands', { kind: 'save' })).status, 401);
      for (const fields of [
        { owner_id: 'other' },
        { approved_by: 'dict-admin' },
        { status: 'approved' },
        { name: '' },
        { name: 'a'.repeat(201) },
        { definition: 'a'.repeat(4001) },
        { name: 'x\u0000' },
        { name: 7 },
        { definition: [] },
        { unexpected: true },
        { suggestion_version: crypto.randomUUID() },
      ])
        assert.equal(
          (
            await api('dict-owner', '/commands', {
              id: crypto.randomUUID(),
              kind: 'save',
              name: 'a',
              definition: 'b',
              ...fields,
            })
          ).status,
          400,
        );
      const input = {
        id: crypto.randomUUID(),
        kind: 'save',
        name: 'duplicate',
        definition: 'private',
      };
      const first = await command('dict-owner', input);
      assert.equal(first.result, 'accepted');
      assert.deepEqual(await command('dict-owner', input), first);
      assert.equal(
        (await api('dict-owner', '/commands', { ...input, definition: 'changed' })).status,
        409,
      );
      assert.equal((await api('dict-other', '/commands', input)).status, 409);
      const duplicate = await save('dict-owner', { name: 'duplicate' });
      assert.notEqual(first.suggestion_id, duplicate.suggestion_id);
      assert.equal((await pending('dict-other')).suggestions.length, 0);
      assert.equal(
        (await save('dict-other', { suggestion_id: first.suggestion_id })).result,
        'suggestion_conflict',
      );
      assert.equal((await api('dict-owner', '/review')).status, 403);
      assert.equal((await api('dict-reviewer', '/review')).status, 200);
      const review = {
        kind: 'approve',
        suggestion_id: first.suggestion_id,
        suggestion_version: first.id,
        current_revision_id: null,
      };
      for (const invalid of [
        { ...review, current_revision_id: undefined },
        { ...review, suggestion_version: undefined },
        { ...review, approved_by: 'spoofed' },
        { ...review, name: 'unreviewed changes' },
      ])
        assert.equal(
          (await api('dict-admin', '/commands', { id: crypto.randomUUID(), ...invalid })).status,
          400,
        );
      assert.equal((await command('dict-owner', review)).result, 'forbidden');
      assert.equal((await command('dict-reviewer', review)).result, 'forbidden');
      assert.equal(
        ((await (await api(null, '/terms')).json()) as { terms: unknown[] }).terms.length,
        0,
      );
      const accepted = await approve(first.suggestion_id, first.id, null);
      assert.equal(accepted.result, 'accepted');
      term = revision = accepted.revision_id!;
      const published = (await (await api(null, '/terms')).json()) as {
        terms: Record<string, unknown>[];
      };
      assert.deepEqual(published.terms, [
        { id: term, name: 'duplicate', definition: 'private', current_revision_id: revision },
      ]);
      const cache = await mf.getKVNamespace('PUBLISHED_DICTIONARY');
      const page = await pageGeneration.run(DB, { after: '' });
      const cacheKey = `terms:v2:${String(page!.generation)}:${await chatHash('')}`;
      assert.deepEqual(await cache.get(cacheKey, 'json'), published);
      const queries: string[] = [];
      const cached = await dictionary.request(
        '/terms',
        {},
        {
          DB: {
            batch: DB.batch.bind(DB),
            prepare(sql: string) {
              queries.push(sql);
              return DB.prepare(sql);
            },
          },
          PUBLISHED_DICTIONARY: cache,
        },
      );
      assert.deepEqual(await cached.json(), published);
      assert.equal(queries.length, 1);
      assert.match(queries[0]!, /dictionary_page_generation/);
      const snapshotForAI = await reviewStore(
        { DB, PUBLISHED_DICTIONARY: cache as unknown as KVNamespace },
        () => assert.fail('expected warm KV page'),
      ).claim({ suggestion: duplicate.suggestion_id });
      assert.deepEqual(snapshotForAI?.catalog?.terms, published.terms);
      assert.equal(await pageGeneration.run(DB, { after: 'not-a-term' }), null);
      assert.deepEqual(await (await api(null, `/terms?after=${term}`)).json(), {
        terms: [],
        next: null,
      });
      const snapshot = await DB.prepare('SELECT * FROM dictionary_revisions WHERE id=?')
        .bind(revision)
        .first();
      assert.equal(snapshot!.approved_by, 'dict-admin');
      assert.equal(snapshot!.suggestion_id, first.suggestion_id);
      assert.ok(Number(snapshot!.published_at) > Date.now() - 60_000);
      assert.equal(
        (await pending('dict-owner')).suggestions.some((s) => s.id === first.suggestion_id),
        false,
      );
      assert.equal((await api('dict-other', `/revisions/${term}`)).status, 403);
    },
  );
  await t.test(
    'dictionary replacement invalidates review and approval supersedes every other owner',
    async () => {
      const generation = () => pageGeneration.run(DB, { after: '' });
      const before = await generation();
      const first = await save('dict-editor', { term_id: term });
      const replacement = await save('dict-editor', {
        term_id: term,
        suggestion_id: first.suggestion_id,
        name: 'replacement',
      });
      assert.equal(replacement.suggestion_id, first.suggestion_id);
      const implicit = await save('dict-editor', { term_id: term, name: 'last save' });
      assert.equal(implicit.suggestion_id, first.suggestion_id);
      const values = (await pending('dict-editor', `?term_id=${term}`)).suggestions;
      assert.deepEqual(
        values.map((s) => [s.id, s.name, s.version]),
        [[first.suggestion_id, 'last save', implicit.id]],
      );
      assert.equal(
        (await approve(first.suggestion_id, first.id, revision)).result,
        'suggestion_conflict',
      );
      assert.equal(
        (await approve(first.suggestion_id, implicit.id, 'old-revision')).result,
        'revision_conflict',
      );
      const other = await save('dict-editor-other', { term_id: term, definition: 'other field' });
      const third = await save('dict-editor-third', { term_id: term, name: 'third owner' });
      assert.deepEqual(await generation(), before);
      const accepted = await approve(first.suggestion_id, implicit.id, revision);
      assert.notDeepEqual(await generation(), before);
      assert.equal(accepted.result, 'accepted');
      revision = accepted.revision_id!;
      const refreshed = (await (await api(null, '/terms')).json()) as {
        terms: { current_revision_id: string }[];
      };
      assert.equal(refreshed.terms[0]!.current_revision_id, revision);
      const decided = await DB.prepare(
        'SELECT status,reason,decided_by,decided_at,resolution_revision_id FROM dictionary_suggestions WHERE id=?',
      )
        .bind(other.suggestion_id)
        .first();
      assert.equal(decided!.status, 'rejected');
      assert.equal(decided!.reason, 'superseded');
      assert.equal(decided!.decided_by, 'dict-admin');
      assert.equal(decided!.resolution_revision_id, revision);
      assert.equal(
        (await DB.prepare('SELECT reason FROM dictionary_suggestions WHERE id=?')
          .bind(third.suggestion_id)
          .first())!.reason,
        'superseded',
      );
      assert.ok(Number(decided!.decided_at) > Date.now() - 60_000);
      assert.equal(
        (await save('dict-editor', { term_id: term, suggestion_id: first.suggestion_id })).result,
        'suggestion_conflict',
      );
      const beforeReject = await pageGeneration.run(DB, { after: '' });
      const explicit = await save('dict-reject');
      const rejected = await command('dict-admin', {
        kind: 'reject',
        suggestion_id: explicit.suggestion_id,
        suggestion_version: explicit.id,
      });
      assert.equal(rejected.result, 'accepted');
      assert.deepEqual(await pageGeneration.run(DB, { after: '' }), beforeReject);
      assert.equal(rejected.revision_id, null);
      const row = await DB.prepare('SELECT * FROM dictionary_suggestions WHERE id=?')
        .bind(explicit.suggestion_id)
        .first();
      assert.equal(row!.reason, 'rejected');
      assert.equal(row!.resolution_revision_id, null);
      assert.equal(row!.decided_by, 'dict-admin');
      assert.equal(
        await DB.prepare('SELECT id FROM dictionary_revisions WHERE suggestion_id=?')
          .bind(explicit.suggestion_id)
          .first(),
        null,
      );
    },
  );
  await t.test('dictionary atomic races, rollback and immutable permanent receipts', async () => {
    const a = await save('dict-race-a', { term_id: term });
    const b = await save('dict-race-b', { term_id: term });
    const results = await Promise.all([
      approve(a.suggestion_id, a.id, revision),
      approve(b.suggestion_id, b.id, revision),
    ]);
    assert.equal(results.filter((r) => r.result === 'accepted').length, 1);
    assert.equal(results.filter((r) => r.result === 'suggestion_conflict').length, 1);
    revision = results.find((r) => r.result === 'accepted')!.revision_id!;
    const pendingRace = await save('dict-save-race', { term_id: term });
    const [saving, moderating] = await Promise.all([
      save('dict-save-race', {
        term_id: term,
        suggestion_id: pendingRace.suggestion_id,
        name: 'race save',
      }),
      approve(pendingRace.suggestion_id, pendingRace.id, revision),
    ]);
    assert.equal([saving, moderating].filter((r) => r.result === 'accepted').length, 1);
    assert.equal([saving, moderating].filter((r) => r.result === 'suggestion_conflict').length, 1);
    const sameInput = { id: crypto.randomUUID(), kind: 'save', name: 'retry', definition: 'retry' };
    const same = await Promise.all([
      command('dict-retry', sameInput),
      command('dict-retry', sameInput),
    ]);
    assert.deepEqual(same[0], same[1]);
    const concurrentSaves = await Promise.all([
      save('dict-concurrent-owner', { term_id: term, name: 'save one' }),
      save('dict-concurrent-owner', { term_id: term, name: 'save two' }),
    ]);
    assert.ok(concurrentSaves.every((r) => r.result === 'accepted'));
    assert.equal(concurrentSaves[0]!.suggestion_id, concurrentSaves[1]!.suggestion_id);
    assert.equal((await pending('dict-concurrent-owner')).suggestions.length, 1);
    const retryApproval = {
      id: crypto.randomUUID(),
      kind: 'approve',
      suggestion_id: same[0]!.suggestion_id,
      suggestion_version: same[0]!.id,
      current_revision_id: null,
    };
    const approved = await Promise.all([
      command('dict-admin', retryApproval),
      command('dict-admin', retryApproval),
    ]);
    assert.deepEqual(approved[0], approved[1]);
    assert.equal(approved[0]!.result, 'accepted');
    const rollback = await save('dict-rollback');
    const attempt = {
      id: crypto.randomUUID(),
      kind: 'approve',
      suggestion_id: rollback.suggestion_id,
      suggestion_version: rollback.id,
      current_revision_id: null,
    };
    await DB.prepare(`CREATE TRIGGER dictionary_test_failure BEFORE UPDATE ON dictionary_suggestions
      WHEN NEW.id='${rollback.suggestion_id}' BEGIN SELECT RAISE(ABORT,'test_failure'); END`).run();
    try {
      assert.equal((await api('dict-admin', '/commands', attempt)).status, 500);
      assert.equal(
        await DB.prepare('SELECT id FROM dictionary_revisions WHERE id=?').bind(attempt.id).first(),
        null,
      );
      assert.equal(
        await DB.prepare('SELECT id FROM dictionary_terms WHERE id=?').bind(attempt.id).first(),
        null,
      );
      assert.equal(
        await DB.prepare('SELECT id FROM dictionary_operations WHERE id=?')
          .bind(attempt.id)
          .first(),
        null,
      );
    } finally {
      await DB.prepare('DROP TRIGGER dictionary_test_failure').run();
    }
    assert.equal((await command('dict-admin', attempt)).result, 'accepted');
    await assert.rejects(
      DB.prepare('UPDATE dictionary_revisions SET name=? WHERE id=?')
        .bind('changed', revision)
        .run(),
      /immutable_dictionary_revision/,
    );
    await assert.rejects(
      DB.prepare('DELETE FROM dictionary_revisions WHERE id=?').bind(revision).run(),
      /immutable_dictionary_revision/,
    );
    await assert.rejects(
      DB.prepare('UPDATE dictionary_terms SET name=? WHERE id=?').bind('changed', term).run(),
      /dictionary_snapshot_mismatch/,
    );
    const throttled = { id: crypto.randomUUID(), kind: 'save', name: 'rate', definition: 'rate' };
    for (let i = 0; i < 30; i++)
      assert.equal(
        (await applyDictionaryCommand(DB, 'dict-rate', { ...throttled, id: crypto.randomUUID() }))
          .result,
        'accepted',
      );
    assert.equal((await applyDictionaryCommand(DB, 'dict-rate', throttled)).result, 'rate_limited');
    await grant('dict-rate', ['dictionary:view', 'dictionary:approve']);
    assert.equal(
      (
        await command('dict-rate', {
          kind: 'publish',
          current_revision_id: null,
          name: 'limited',
          definition: 'limited',
        })
      ).result,
      'rate_limited',
    );
    await DB.prepare(
      "DELETE FROM user_permissions WHERE user_uid='dict-reviewer' AND permission='dictionary:view'",
    ).run();
    assert.equal((await api('dict-reviewer', '/review')).status, 403);
  });
  await t.test(
    'dictionary v6 local-first commands, scope isolation, publication and retirement',
    async () => {
      const storage = new D1ServerStorage(DB);
      const namespace = await mf.getDurableObjectNamespace('COORDINATOR');
      const drain = async () => {
        assert.equal(
          (
            await namespace
              .get(namespace.idFromName(dictionaryPartition))
              .fetch('https://coordinator/_internal/dictionary-drain')
          ).status,
          204,
        );
      };
      await drain();
      const wire = async (uid: string, frames: RequestFrame[], clientId = crypto.randomUUID()) => {
        const response = await mf.dispatchFetch('https://backend/dictionary/sync', {
          method: 'POST',
          headers: {
            authorization: `Bearer ${await token(uid)}`,
            'content-type': 'application/vnd.syncular.sync.v2',
          },
          body: encodeMessage({
            wireVersion: PROTOCOL_WIRE_VERSION,
            msgKind: 'request',
            frames: [
              {
                type: 'REQ_HEADER',
                clientId,
                schemaVersion: schema.version,
                logEpoch: (await storage.getPartitionLogEpoch(dictionaryPartition)) ?? '',
              },
              ...frames,
            ],
          }),
        });
        assert.equal(response.status, 200, await response.clone().text());
        return decodeMessage(new Uint8Array(await response.arrayBuffer())).frames;
      };
      const push = (tableName: string, values: Record<string, RowValue>): RequestFrame => {
        const table = schema.tables.find((table) => table.name === tableName)!;
        return {
          type: 'PUSH_COMMIT',
          clientCommitId: crypto.randomUUID(),
          clientSeq: 0,
          operations: [
            {
              table: tableName,
              rowId: String(values.id),
              op: 'upsert',
              payload: encodeSparseRow(
                table.columns,
                0,
                table.columns.map((col) => values[col.name] ?? null),
              ),
            },
          ],
        };
      };
      const pull = (uid: string, scopes: Record<string, string>) =>
        wire(uid, [
          {
            type: 'PULL_HEADER',
            limitCommits: 100,
            limitSnapshotRows: 100,
            maxSnapshotPages: 8,
            accept: 1,
            cursor: -1,
            registrationDigest: registrationDigest([scopes]),
            echoDigest: new Uint8Array(),
          },
          { type: 'UNIT', scopes },
          { type: 'PROGRESS', id: unitId(scopes), cursor: -1 },
        ]);
      const rows = (frames: Awaited<ReturnType<typeof wire>>) =>
        frames.flatMap((frame) =>
          frame.type === 'SEGMENT_INLINE'
            ? decodeRowsSegment(frame.payload)
                .blocks.flat()
                .map((row) => row.values)
            : [],
        );
      const id = crypto.randomUUID();
      const values = {
        id,
        owner_id: 'dict-sync',
        kind: 'save',
        name: 'sync name',
        definition: 'private sync proposal',
      };
      const frames = await wire('dict-sync', [push('dictionary_commands', values)]);
      assert.ok(frames.some((f) => f.type === 'PUSH_RESULT' && f.status === 'applied'));
      await drain();
      assert.equal(
        (await storage.getClientRecord(dictionaryPartition, 'dictionary-publisher'))?.actorId,
        'dictionary-publisher',
      );
      const ownFrames = await pull('dict-sync', { owner_id: 'dict-sync' });
      assert.ok(
        JSON.stringify(rows(ownFrames)).includes('private sync proposal'),
        JSON.stringify(rows(ownFrames)),
      );
      const forbidden = await pull('dict-intruder', { owner_id: 'dict-sync' });
      assert.ok(forbidden.some((f) => f.type === 'SUB_START' && f.status === 'revoked'));
      for (const [table, row] of [
        ['dictionary_commands', { ...values, id: crypto.randomUUID(), owner_id: 'dict-other' }],
        [
          'dictionary_term_rows',
          {
            id: term,
            public_scope: 'published',
            name: 'forged',
            definition: 'forged',
            current_revision_id: revision,
          },
        ],
        [
          'dictionary_pending_rows',
          {
            id,
            owner_id: 'dict-sync',
            name: 'forged',
            definition: 'forged',
            version: id,
            updated_at: 1,
          },
        ],
      ] as [string, Record<string, RowValue>][]) {
        const denied = await wire('dict-sync', [push(table, row)]);
        assert.ok(denied.some((f) => f.type === 'PUSH_RESULT' && f.status !== 'applied'));
      }
      const published = await approve(id, id, null);
      assert.equal(published.result, 'accepted');
      await drain();
      const own = JSON.stringify(rows(await pull('dict-sync', { owner_id: 'dict-sync' })));
      assert.ok(
        !own.includes('private sync proposal'),
        'decided text removed from private projection and receipt',
      );
      const publicRows = JSON.stringify(
        rows(await pull('dict-intruder', { public_scope: 'published' })),
      );
      assert.ok(publicRows.includes('private sync proposal'));
      assert.ok(!publicRows.includes('dict-sync'));
      const target = published.revision_id!;
      await grant('dict-reviewer', ['dictionary:view']);
      const change = await save('dict-sync', { term_id: target, definition: 'updated sync term' });
      const updated = await approve(change.suggestion_id, change.id, target);
      assert.equal(updated.result, 'accepted');
      const edit = await save('dict-owner', { term_id: target });
      const other = await save('dict-other', { term_id: target });
      const directory = async (filter: string, search = '') => {
        const response = await api('dict-reviewer', '/directory', { filter, search }, 'QUERY');
        assert.equal(response.status, 200, await response.clone().text());
        return ((await response.json()) as { entries: { id: string; state: string }[] }).entries;
      };
      assert.equal((await api('dict-owner', '/directory', { filter: 'all' }, 'QUERY')).status, 403);
      assert.equal((await api('dict-reviewer', '/directory', { filter: 'invalid' })).status, 400);
      const key = { source: 'term', id: target };
      assert.equal((await api('dict-owner', '/detail', key)).status, 403);
      const detail = (await (await api('dict-reviewer', '/detail', key, 'QUERY')).json()) as {
        entry: { definition: string; current_revision_id: string };
        items: { id: string; version: string }[];
      };
      assert.equal(detail.entry.definition, 'updated sync term');
      assert.equal(detail.entry.current_revision_id, updated.revision_id);
      assert.deepEqual(detail.items.map((row) => row.version).sort(), [edit.id, other.id].sort());
      assert.deepEqual(await (await api('dict-reviewer', '/detail', key)).json(), detail);
      assert.ok(!JSON.stringify(detail).includes('dict-owner'));
      for (const filter of ['all', 'edits', 'pending']) {
        const matches = (await directory(filter, 'FULL TEXT')).filter((row) => row.id === target);
        assert.deepEqual(
          matches.map((row) => row.state),
          ['edits'],
        );
      }
      const retire = { kind: 'retire', term_id: target, current_revision_id: updated.revision_id };
      for (const fields of [
        { current_revision_id: null },
        { term_id: '' },
        { suggestion_id: edit.suggestion_id },
      ])
        assert.equal(
          (await api('dict-admin', '/commands', { ...retire, id: crypto.randomUUID(), ...fields }))
            .status,
          400,
        );
      assert.equal((await command('dict-reviewer', retire)).result, 'forbidden');
      assert.equal((await api('dict-owner', '/retired')).status, 403);
      assert.equal(
        (await command('dict-admin', { ...retire, current_revision_id: target })).result,
        'revision_conflict',
      );
      assert.match(await (await api(null, '/terms')).text(), /updated sync term/);
      const beforeRetire = await pageGeneration.run(DB, { after: '' });
      const request = { ...retire, id: crypto.randomUUID() };
      const receipt = await command('dict-admin', request);
      assert.equal(receipt.result, 'accepted');
      assert.deepEqual(await command('dict-admin', request), receipt);
      assert.equal((await command('dict-admin', retire)).result, 'revision_conflict');
      assert.notDeepEqual(await pageGeneration.run(DB, { after: '' }), beforeRetire);
      assert.equal((await api('dict-reviewer', '/detail', key)).status, 404);
      const retired = (await (
        await api('dict-reviewer', '/detail', { ...key, source: 'retired' })
      ).json()) as { entry: { retired_at: number }; items: unknown[] };
      assert.ok(retired.entry.retired_at);
      assert.deepEqual(retired.items, []);
      const versions = (await (
        await api('dict-reviewer', '/detail', { ...key, source: 'history' })
      ).json()) as { items: { id: string; published_at: number }[] };
      assert.deepEqual(
        versions.items.map((row) => row.id),
        [updated.id, target],
      );
      const after = { id: updated.id, time: versions.items[0]!.published_at };
      assert.deepEqual(
        await (await api('dict-reviewer', '/detail', { ...key, source: 'history', after })).json(),
        { items: versions.items.slice(1), next: null },
      );
      assert.deepEqual(await directory('all', 'updated sync term'), []);
      assert.deepEqual(await directory('edits', 'updated sync term'), []);
      assert.deepEqual(
        (await directory('retired', 'updated sync term')).map((row) => row.id),
        [target],
      );
      assert.doesNotMatch(await (await api(null, '/terms')).text(), /updated sync term/);
      assert.match(await (await api('dict-reviewer', '/retired')).text(), /updated sync term/);
      const history = await (await api('dict-reviewer', `/revisions/${target}`)).text();
      assert.match(history, /private sync proposal/);
      assert.match(history, /updated sync term/);
      for (const proposal of [edit, other]) {
        const decision = await DB.prepare(
          'SELECT status,decided_by FROM dictionary_suggestions WHERE id=?',
        )
          .bind(proposal.suggestion_id)
          .first();
        assert.deepEqual(decision, { status: 'rejected', decided_by: 'dict-admin' });
      }
      assert.equal((await save('dict-owner', { term_id: target })).result, 'term_not_found');
      assert.equal(
        (await approve(edit.suggestion_id, edit.id, target)).result,
        'suggestion_conflict',
      );
      await drain();
      const remaining = JSON.stringify(
        rows(await pull('dict-intruder', { public_scope: 'published' })),
      );
      assert.ok(remaining.includes(term));
      assert.ok(!remaining.includes(target));
    },
  );
  await t.test('dictionary directory pages tied names and searches beyond previews', async () => {
    const ids = Array.from({ length: 51 }, () => crypto.randomUUID()).sort();
    await DB.batch(
      ids.map((id, i) =>
        DB.prepare(`INSERT INTO dictionary_suggestions
      (id,owner_id,name,definition,version,updated_at) VALUES (?,'dict-owner',?,?,?,1)`).bind(
          id,
          i % 2 ? 'Tie' : 'tie',
          'a'.repeat(210) + 'literal%_' + i,
          id,
        ),
      ),
    );
    const page = async (filter: string, search: string, after?: unknown) => {
      const response = await api('dict-reviewer', '/directory', { filter, search, after }, 'QUERY');
      assert.equal(response.status, 200, await response.clone().text());
      return (await response.json()) as {
        entries: { id: string; state: string; preview: string }[];
        next: unknown;
      };
    };
    const first = await page('all', 'literal%_');
    const creation = (await (
      await api('dict-reviewer', '/detail', { source: 'creation', id: ids[0] })
    ).json()) as {
      entry: { version: string; definition: string; current_revision_id: string | null };
    };
    assert.equal(creation.entry.version, ids[0]);
    assert.equal(creation.entry.current_revision_id, null);
    assert.ok(creation.entry.definition.endsWith('literal%_0'));
    const fallback = await api('dict-reviewer', '/directory', {
      filter: 'all',
      search: 'literal%_',
    });
    assert.deepEqual(await fallback.json(), first);
    assert.equal(first.entries.length, 50);
    assert.ok(first.entries.every((row) => row.state === 'creation' && row.preview.length === 200));
    const last = await page('all', 'literal%_', first.next);
    assert.deepEqual(
      [...first.entries, ...last.entries].map((row) => row.id),
      ids,
    );
    assert.equal(last.next, null);
    assert.deepEqual(
      (await page('creations', 'literal%_50')).entries.map((row) => row.id),
      [ids[50]],
    );
    assert.deepEqual((await page('creations', 'literal_')).entries, []);
  });
  await t.test(
    'dictionary publish checks the reviewed snapshot and resolves edits atomically',
    async () => {
      const create = {
        kind: 'publish',
        name: 'direct',
        definition: 'published',
        current_revision_id: null,
      };
      const publish = (fields: Record<string, unknown>) =>
        command('dict-admin', { ...create, ...fields });
      assert.equal((await command('dict-reviewer', create)).result, 'forbidden');
      for (const fields of [
        { current_revision_id: undefined },
        { term_id: term },
        { suggestion_id: crypto.randomUUID() },
      ])
        assert.equal(
          (await api('dict-admin', '/commands', { ...create, id: crypto.randomUUID(), ...fields }))
            .status,
          400,
        );
      const first = await publish({});
      assert.equal(first.result, 'accepted');
      assert.equal(first.suggestion_id, null);
      const term_id = first.id;
      const proposed = await save('dict-admin', { term_id, name: 'original' });
      const competing = await save('dict-editor', { term_id });
      const edit = {
        term_id,
        suggestion_id: proposed.suggestion_id,
        suggestion_version: proposed.id,
        current_revision_id: term_id,
        name: 'final',
      };
      assert.equal(
        (await publish({ ...edit, suggestion_version: crypto.randomUUID() })).result,
        'suggestion_conflict',
      );
      assert.equal(
        (await publish({ ...edit, current_revision_id: 'stale' })).result,
        'revision_conflict',
      );
      assert.equal(
        (await pending('dict-admin', `?term_id=${term_id}`)).suggestions[0]?.name,
        'original',
      );
      const request = { ...edit, id: crypto.randomUUID() };
      const accepted = await publish(request);
      assert.equal(accepted.revision_id, request.id);
      assert.deepEqual(await publish(request), accepted);
      assert.equal(
        (await api('dict-admin', '/commands', { ...create, ...request, name: 'changed' })).status,
        409,
      );
      assert.deepEqual(
        await DB.prepare(
          'SELECT name,approved_by,suggestion_id FROM dictionary_revisions WHERE id=?',
        )
          .bind(request.id)
          .first(),
        { name: 'final', approved_by: 'dict-admin', suggestion_id: proposed.suggestion_id },
      );
      for (const [id, reason] of [
        [proposed.suggestion_id, 'approved'],
        [competing.suggestion_id, 'superseded'],
      ])
        assert.deepEqual(
          await DB.prepare(
            'SELECT reason,resolution_revision_id FROM dictionary_suggestions WHERE id=?',
          )
            .bind(id)
            .first(),
          { reason, resolution_revision_id: request.id },
        );
    },
  );
  await t.test(
    'dictionary detail exposes advisory results independently of fresh duplicate checks',
    async () => {
      const store = reviewStore({ DB }, () => {});
      const reference = await command('dict-admin', {
        kind: 'publish',
        current_revision_id: null,
        name: 'reference',
        definition: 'original',
      });
      const proposal = await save('dict-owner', { name: 'reference' });
      const suggestion = proposal.suggestion_id;
      const detail = async (source = 'creation', id = suggestion) => {
        const response = await api('dict-reviewer', '/detail', { source, id }, 'QUERY');
        assert.equal(response.status, 200);
        return (await response.json()) as {
          ai_review: { evaluated_at: number } | null;
          duplicate_check: unknown;
        };
      };
      assert.equal((await detail()).duplicate_check, null);
      const job = await store.claim({ suggestion });
      assert.ok(job?.catalog);
      const candidate = job.catalog.terms.find((row) => row.id === reference.id)!;
      const exact = await detail();
      assert.equal(exact.ai_review, null);
      assert.deepEqual(exact.duplicate_check, {
        complete: false,
        matches: [{ ...candidate, exact: true, relation: 'unchecked' }],
      });
      const verdict = {
        recommendation: 'draft' as const,
        draft: { name: 'new', definition: 'draft' },
        reason: 'בדיקה',
        suspicious: false,
        disagreement: true,
      };
      await store.finish(job.claim, verdict, {
        generation: job.catalog.generation,
        complete: true,
        matches: [
          {
            id: candidate.id,
            revision: candidate.current_revision_id,
            exact: true,
            relation: 'uncertain',
          },
        ],
      });
      const ready = await detail();
      assert.ok(ready.ai_review?.evaluated_at);
      assert.deepEqual(ready.ai_review, { ...verdict, evaluated_at: ready.ai_review.evaluated_at });
      assert.deepEqual(ready.duplicate_check, {
        complete: true,
        matches: [{ ...candidate, exact: true, relation: 'uncertain' }],
      });
      assert.ok(!JSON.stringify(ready).includes(job.claim));
      const other = await save('dict-owner', { name: 'unrelated' });
      const otherJob = await store.claim({ suggestion: other.id });
      assert.ok(otherJob?.catalog);
      await store.finish(otherJob.claim, verdict, {
        generation: otherJob.catalog.generation,
        complete: true,
        matches: [],
      });
      assert.deepEqual((await detail('creation', other.id)).duplicate_check, {
        complete: true,
        matches: [],
      });
      await save('dict-owner', { term_id: candidate.id });
      const edits = await store.claim({ term: candidate.id });
      assert.ok(edits);
      await store.finish(edits.claim, verdict);
      assert.ok((await detail('term', candidate.id)).ai_review);
      const published = await command('dict-admin', {
        kind: 'publish',
        term_id: candidate.id,
        current_revision_id: candidate.current_revision_id,
        name: 'changed',
        definition: 'changed',
      });
      assert.equal(published.result, 'accepted');
      assert.equal((await detail('term', candidate.id)).ai_review, null);
      const stale = await detail();
      assert.equal(stale.duplicate_check, null);
      assert.deepEqual(stale.ai_review, ready.ai_review);
      const accepted = await command('dict-admin', {
        kind: 'publish',
        suggestion_id: suggestion,
        suggestion_version: proposal.id,
        current_revision_id: null,
        name: 'human',
        definition: 'edited',
      });
      assert.equal(accepted.result, 'accepted');
      assert.deepEqual(
        await DB.prepare('SELECT name,owner_id,status FROM dictionary_suggestions WHERE id=?')
          .bind(suggestion)
          .first(),
        { name: 'reference', owner_id: 'dict-owner', status: 'approved' },
      );
    },
  );
}
