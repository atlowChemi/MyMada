import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import { R2SegmentStore } from '@syncular/server-workers';
import { Miniflare } from 'miniflare';
import {
  expirationSeconds,
  reconcileRetention,
  retentionRules,
  retentionTarget,
} from '../scripts/segment-retention.ts';

const target = { accountId: 'a'.repeat(32), bucket: 'test-segments', token: 'offline-token' };
const multipart = {
  id: 'Default Multipart Abort Rule',
  enabled: true,
  conditions: {},
  abortMultipartUploadsTransition: { condition: { type: 'Age', maxAge: 604800 } },
};
const unrelated = {
  id: 'unrelated',
  enabled: true,
  conditions: { prefix: 'other/' },
  deleteObjectsTransition: { condition: { type: 'Age', maxAge: 2592000 } },
  storageClassTransitions: [
    { condition: { type: 'Age', maxAge: 86400 }, storageClass: 'InfrequentAccess' },
  ],
};
const before = { rules: [multipart, unrelated] };
const response = (result: unknown) => Response.json({ success: true, result });

await test('preserves all unrelated fields, repairs owned rules, and repeats without PUT', async () => {
  let policy: ReturnType<typeof retentionRules> = structuredClone(before);
  const calls: string[] = [];
  const fetcher: typeof fetch = async (url, options) => {
    assert.equal(
      url,
      `https://api.cloudflare.com/client/v4/accounts/${target.accountId}/r2/buckets/test-segments/lifecycle`,
    );
    assert.equal(new Headers(options?.headers).get('Authorization'), 'Bearer offline-token');
    calls.push(options!.method!);
    if (options?.method === 'PUT') {
      assert.equal(typeof options.body, 'string');
      policy = JSON.parse(options.body as string);
    }
    return response(policy);
  };
  assert.equal(await reconcileRetention(target, fetcher), 'updated');
  assert.deepEqual(calls, ['GET', 'GET', 'PUT', 'GET']);
  assert.deepEqual(policy.rules.slice(0, 2), before.rules);
  assert.deepEqual(
    policy.rules.slice(2).map((rule) => ({
      prefix: rule.conditions.prefix,
      expiration: rule.deleteObjectsTransition,
    })),
    ['seg/', 'rec/', 'find/'].map((prefix) => ({
      prefix,
      expiration: { condition: { type: 'Age', maxAge: 172800 } },
    })),
  );
  calls.length = 0;
  assert.equal(await reconcileRetention(target, fetcher), 'unchanged');
  assert.deepEqual(calls, ['GET']);
  assert.deepEqual(before, { rules: [multipart, unrelated] });
  const drifted = retentionRules(before);
  drifted.rules[2]!.enabled = false;
  drifted.rules[2]!.deleteObjectsTransition = { condition: { type: 'Age', maxAge: 86400 } };
  drifted.rules[2]!.abortMultipartUploadsTransition = multipart.abortMultipartUploadsTransition;
  const repaired = retentionRules(drifted);
  assert.equal(repaired.rules[2]!.enabled, true);
  assert.deepEqual(
    repaired.rules[2]!.abortMultipartUploadsTransition,
    multipart.abortMultipartUploadsTransition,
  );
  assert.deepEqual(repaired.rules[2]!.deleteObjectsTransition, {
    condition: { type: 'Age', maxAge: 172800 },
  });
});

await test('conflicting rules and malformed API policies fail before any PUT', async () => {
  const good = retentionRules(before);
  for (const bad of [
    null,
    {},
    { rules: null },
    { rules: [multipart, multipart] },
    { rules: [{ ...multipart, enabled: 'true' }] },
    { rules: [{ ...multipart, conditions: null }] },
    { rules: [{ ...unrelated, conditions: { prefix: 5 } }] },
    ...['', 'seg/', 'seg/nested/'].map((prefix) => ({
      rules: [{ ...unrelated, conditions: { prefix } }],
    })),
    { rules: [{ ...good.rules[2], conditions: { prefix: 'stats/' } }] },
    { rules: [{ ...good.rules[2], conditions: { prefix: 'seg/', extra: true } }] },
  ]) {
    const calls: string[] = [];
    await assert.rejects(
      reconcileRetention(target, async (_, options) => {
        calls.push(options!.method!);
        return response(bad);
      }),
    );
    assert.deepEqual(calls, ['GET']);
  }
});

await test('auth, API/schema errors, concurrent drift, ambiguous PUT and bad readback fail closed', async () => {
  const desired = retentionRules(before);
  for (const replies of [
    [new Response('', { status: 403 })],
    [Response.json({ success: false, result: before })],
    [new Response('not json')],
    [response(before), response({ rules: [] })],
    [response(before), response(before), new Response('', { status: 403 })],
    [response(before), response(before), Response.json({ success: false })],
    [response(before), response(before), new Error('lost PUT response')],
    [response(before), response(before), response(desired), response(before)],
    [response(before), response(before), response(desired), response({})],
  ]) {
    let puts = 0;
    await assert.rejects(
      reconcileRetention(target, async (_, options) => {
        if (options!.method === 'PUT') puts++;
        const next = replies.shift();
        assert.ok(next, 'Unexpected retry');
        if (next instanceof Error) throw next;
        return next;
      }),
    );
    assert.ok(puts <= 1, 'Never blindly retry writes');
  }
  await assert.rejects(
    reconcileRetention({ ...target, token: '' }, async () => {
      assert.fail('Missing auth must not make requests');
    }),
  );
});

await test('target uses the same per-mode account and SEGMENTS binding as deployment', () => {
  const names = [
    'CLOUDFLARE_ACCOUNT_ID',
    'CLOUDFLARE_API_TOKEN',
    'FIREBASE_PROJECT_ID',
    'BACKEND_D1_ID',
  ];
  const saved = names.map((name) => process.env[name]);
  try {
    for (const name of names) process.env[name] = 'offline-fixture';
    for (const mode of ['staging', 'production']) {
      assert.deepEqual(retentionTarget(mode), {
        accountId: 'offline-fixture',
        token: 'offline-fixture',
        bucket: `mymada-backend-${mode}-segments`,
      });
    }
    for (const mode of ['', 'development', 'unknown']) assert.throws(() => retentionTarget(mode));
  } finally {
    names.forEach((name, index) => {
      if (saved[index] === undefined) delete process.env[name];
      else process.env[name] = saved[index];
    });
  }
});

await test('real R2 segment default TTL and key layout fit the two-day lifecycle', async () => {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'retention-offline',
          compatibilityDate: '2026-12-08',
          env: { SEGMENTS: { type: 'r2', name: 'offline-segments' } },
          manifest: {
            mainModule: 'index.js',
            modules: {
              'index.js': {
                type: 'esm',
                contents: 'export default {fetch() { return new Response("offline"); }}',
              },
            },
          },
        },
      },
    ],
  });
  try {
    const bucket = await mf.getR2Bucket('SEGMENTS');
    // Materialize proxy bodies once: accessing Miniflare's remote body stream
    // otherwise consumes it before the SDK calls text().
    const store = new R2SegmentStore({
      get: async (key) => {
        const object = await bucket.get(key);
        if (!object) return null;
        const bytes = await object.arrayBuffer();
        return {
          key,
          etag: object.etag,
          size: object.size,
          uploaded: object.uploaded,
          body: new Response(bytes).body!,
          arrayBuffer: async () => bytes,
          text: async () => new TextDecoder().decode(bytes),
        };
      },
      head: (key) => bucket.head(key),
      put: (key, bytes, options) => bucket.put(key, bytes, options),
      delete: (key) => bucket.delete(key),
      list: (options) => bucket.list(options),
    });
    const record = await store.put(
      {
        partition: 'offline',
        logEpoch: 'offline',
        table: 'chat_message_rows',
        schemaVersion: 4,
        mediaType: 'rows',
        scopeDigest: 'a'.repeat(64),
        asOfCommitSeq: 0,
        rowCount: 0,
        rowCursor: null,
        nextRowCursor: null,
      },
      new Uint8Array([1, 2, 3]),
      1000,
    );
    assert.equal(record.expiresAtMs - record.createdAtMs, 86400000);
    assert.ok(expirationSeconds * 1000 > record.expiresAtMs - record.createdAtMs);
    const keys = (await bucket.list()).objects.map((object) => object.key);
    for (const prefix of ['seg/', 'rec/', 'find/'])
      assert.ok(keys.some((key) => key.startsWith(prefix)));
    assert.ok(keys.includes('stats/segments.json'));
    const worker = await readFile(`${import.meta.dirname}/../src/index.ts`, 'utf8');
    assert.ok(
      worker.includes('new R2SegmentStore(env.SEGMENTS)'),
      'Recheck lifecycle TTL/prefix assumptions when Worker store options change',
    );
  } finally {
    await mf.dispose();
  }
});

await test('production deployment always reconciles before cf, forwarding deploy arguments', async () => {
  const pkg = JSON.parse(await readFile(`${import.meta.dirname}/../package.json`, 'utf8'));
  assert.equal(
    pkg.scripts['deploy:production'],
    'pnpm migrations:prepare && node scripts/segment-retention.ts --mode production && cf deploy --mode production',
  );
  const workflow = await readFile(
    `${import.meta.dirname}/../../../.github/workflows/backend.yml`,
    'utf8',
  );
  assert.ok(
    workflow.includes('deploy:production --secrets-file "$RUNNER_TEMP/backend-secrets.json"'),
  );
});
