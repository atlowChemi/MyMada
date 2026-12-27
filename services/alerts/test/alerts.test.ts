import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { URL } from 'node:url';
import { Miniflare } from 'miniflare';
import { batch } from 'reylo';
import { migrationStatements } from '@mymada/db/migrations';
import { dueIncidents, openIncidents, pruneIncidents, pruneOccurrences } from '@mymada/db/alerts';
import type { Notification } from '@mymada/notification-types';
import { checkQueues } from '../provision.ts';
import { persist } from '../src/index.ts';

await test('only consume the existing DLQ and refuse competing consumers or loops', async () => {
  const main = 'mymada-notifications-production';
  const dlq = `${main}-dlq`;
  const consumers: {
    script: string;
    settings: { max_retries: number };
    dead_letter_queue?: string;
  }[] = [];
  const request: typeof fetch = async (url, options) => {
    assert.equal(options?.method, undefined);
    assert.equal(typeof url, 'string');
    const queue_name = new URL(url as string).searchParams.get('queue_name');
    return Response.json({
      success: true,
      result: [
        {
          queue_name,
          settings: {},
          consumers:
            queue_name === main
              ? [{ script: main, dead_letter_queue: dlq, settings: { max_retries: 3 } }]
              : consumers,
        },
      ],
    });
  };
  await checkQueues('test', 'test', 'check', request);
  await assert.rejects(checkQueues('test', 'test', 'verify', request));
  const consumer = { script: 'mymada-alerts-production', settings: { max_retries: 100 } };
  consumers.push(consumer);
  await checkQueues('test', 'test', 'verify', request);
  consumers.push(consumer);
  await assert.rejects(checkQueues('test', 'test', 'check', request));
  consumers.splice(0, 2, { ...consumer, dead_letter_queue: main });
  await assert.rejects(checkQueues('test', 'test', 'check', request));
});

await test('built DLQ consumer retains sanitized evidence, deduplicates and prunes bounded history', async (t) => {
  const output = '../.cloudflare/output/v1/workers/default';
  const config = JSON.parse(
    readFileSync(new URL(`${output}/worker.config.json`, import.meta.url), 'utf8'),
  );
  assert.equal(config.workersDev, false);
  assert.equal(config.previewUrls, false);
  assert.deepEqual(Object.keys(config.env).sort(), ['DB', 'ENVIRONMENT']);
  assert.deepEqual(config.triggers, [
    {
      type: 'queue',
      name: 'mymada-notifications-development-dlq',
      maxBatchSize: 10,
      maxRetries: 100,
      retryDelay: 900,
    },
  ]);
  const { default: worker } = await import(`${output}/bundle/${config.manifest.mainModule}`);
  assert.equal(worker.fetch, undefined);
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'local-fixture',
          compatibilityDate: '2026-12-08',
          env: { DB: config.env.DB },
          manifest: {
            mainModule: 'index.js',
            modules: { 'index.js': { type: 'esm', contents: 'export default {}' } },
          },
        },
      },
    ],
  });
  t.after(() => mf.dispose());
  const DB = await mf.getD1Database('DB');
  for (const sql of migrationStatements()) await DB.prepare(sql).run();
  const environment = 'development';
  const day = 86_400_000;
  const now = Date.now();
  t.mock.timers.enable({ apis: ['Date'], now });
  const installationId = crypto.randomUUID();
  const requestId = crypto.randomUUID();
  const ownerUid = 'private-owner';
  const activation = { type: 'email', event: 'activation', requestId } as const;
  const jobs: Notification[] = [
    activation,
    { type: 'email', event: 'invitation', invitationId: crypto.randomUUID() },
    { type: 'fcm', event: 'activation_approved', requestId, installationId },
    { type: 'fcm', event: 'chat_message', messageId: crypto.randomUUID(), installationId },
    { type: 'fcm', event: 'activation_request', requestId, installationId, ownerUid },
    {
      type: 'fcm',
      event: 'dictionary_submission',
      suggestionId: crypto.randomUUID(),
      installationId,
      ownerUid,
    },
  ];
  const acknowledged: string[] = [];
  const retries: number[] = [];
  function message(body: unknown, id: string = crypto.randomUUID()) {
    return {
      body,
      id,
      attempts: 1,
      ack: () => acknowledged.push(id),
      retry: ({ delaySeconds }: { delaySeconds: number }) => retries.push(delaySeconds),
    };
  }
  const send = (...messages: ReturnType<typeof message>[]) =>
    worker.queue({ messages }, { DB, ENVIRONMENT: environment });
  const messages = jobs.map((job) => message(job));
  const first = messages[0]!;
  await DB.prepare(`CREATE TRIGGER inject BEFORE INSERT ON alert_occurrences
    WHEN NEW.incident_id IN (SELECT id FROM alert_incidents WHERE event='activation')
    BEGIN SELECT RAISE(ABORT,'private-error'); END`).run();
  await send(...messages);
  assert.deepEqual(retries, [60]);
  assert.deepEqual(
    acknowledged,
    messages.slice(1).map((m) => m.id),
  );
  const open = () => openIncidents.run(DB, { before: Number.MAX_SAFE_INTEGER, id: '' });
  assert.equal((await open()).length, 5);
  await DB.prepare('DROP TRIGGER inject').run();
  await assert.rejects(
    send({
      ...first,
      ack: () => {
        throw new Error('crash');
      },
    }),
    /crash/,
  );
  await Promise.all([send(first), send(first)]);
  const rows = await open();
  assert.deepEqual(rows.map((r) => r.event).sort(), jobs.map((j) => j.event).sort());
  assert.ok(rows.every((r) => r.occurrences === 1));
  assert.equal((await dueIncidents.run(DB, { now })).length, 6);
  const id = rows.find((r) => r.event === 'activation')!.id;
  await persist(DB, {
    environment,
    source: 'provider',
    body: activation,
    reason: 'exhausted',
    deliveryId: 'attempt-10',
    attempts: 10,
    occurredAt: now + 1,
  });
  assert.equal((await open()).find((r) => r.id === id)?.occurrences, 2);
  assert.equal((await dueIncidents.run(DB, { now })).length, 6);
  const secret = 'private-body@example.test';
  const malformed = [
    null,
    { type: 'other', event: secret },
    { ...activation, token: secret },
    { ...activation, requestId: secret.repeat(2000) },
    { ...jobs[3], installationId: secret },
  ];
  await send(...malformed.map((body) => message(body)));
  const unknown = (await DB.prepare("SELECT * FROM alert_incidents WHERE event='unknown'").all())
    .results;
  assert.equal(unknown.length, malformed.length);
  assert.ok(unknown.every((r) => r.job_id === null && r.installation_id === null));
  const evidence = JSON.stringify(
    (
      await DB.prepare(
        'SELECT * FROM alert_incidents JOIN alert_occurrences ON incident_id=id',
      ).all()
    ).results,
  );
  for (const privateValue of [ownerUid, secret, first.id, 'private-error'])
    assert.ok(!evidence.includes(privateValue));
  assert.ok(evidence.includes('malformed'));
  assert.ok(evidence.includes('exhausted'));
  const prune = async () => {
    const params = { cutoff: Date.now() - 30 * day };
    await batch(DB, [pruneOccurrences.bindParams(params), pruneIncidents.bindParams(params)]);
  };
  t.mock.timers.tick(31 * day);
  await prune();
  assert.equal((await open()).length, 6 + malformed.length);
  const resolved = Date.now();
  await DB.prepare(`UPDATE alert_incidents SET state=CASE WHEN event='unknown' THEN 'dismissed' ELSE 'resolved' END,
    resolved_at=?,notify_at=NULL WHERE id=? OR event='unknown'`)
    .bind(resolved, id)
    .run();
  await send(first);
  assert.equal((await open()).length, 5);
  await send(message(activation));
  assert.equal((await open()).length, 6);
  assert.notEqual((await open()).find((r) => r.event === 'activation')!.id, id);
  await DB.prepare(`WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<105)
    INSERT INTO alert_occurrences SELECT printf('%064d',i),?,'dlq','unknown',1,1 FROM n`)
    .bind(id)
    .run();
  const count = () =>
    DB.prepare('SELECT count(*) AS n FROM alert_occurrences WHERE incident_id=?')
      .bind(id)
      .first<number>('n');
  t.mock.timers.tick(30 * day - 1);
  await prune();
  assert.equal(await count(), 107);
  t.mock.timers.tick(1);
  await prune();
  assert.ok((await count())! >= 7);
  await prune();
  assert.equal(await count(), 0);
  assert.equal(
    await DB.prepare("SELECT id FROM alert_incidents WHERE state<>'open'").first(),
    null,
  );
  assert.equal((await open()).length, 6);
});
