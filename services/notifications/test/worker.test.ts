import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import { URL } from 'node:url';
import { provision } from '../provision.ts';

await test('provisioning resumes after partial setup and does not publish', async () => {
  const queues = [{ queue_name: 'mymada-notifications-production-dlq' }];
  const request: typeof fetch = async (url, options) => {
    if (!options?.method) return Response.json({ success: true, result: queues });
    assert.equal(options.method, 'POST');
    assert.equal(url, 'https://api.cloudflare.com/client/v4/accounts/test/queues');
    assert.ok(typeof options.body === 'string');
    queues.push(JSON.parse(options.body));
    return Response.json({ success: true });
  };
  await provision('test', 'mock', request);
  await provision('test', 'mock', request);
  assert.deepEqual(queues.slice(1), [{ queue_name: 'mymada-notifications-production' }]);
});

await test('the built consumer isolates unexpected work without acknowledging delivery', async () => {
  const output = '../.cloudflare/output/v1/workers/default';
  const config = JSON.parse(
    await readFile(new URL(`${output}/worker.config.json`, import.meta.url), 'utf8'),
  );
  assert.equal(config.workersDev, false);
  assert.equal(config.previewUrls, false);
  assert.equal(config.triggers.length, 1);
  const [trigger] = config.triggers;
  assert.equal(trigger.type, 'queue');
  assert.equal(trigger.name, 'mymada-notifications-production');
  assert.equal(trigger.deadLetterQueue, `${trigger.name}-dlq`);
  assert.equal(trigger.maxBatchTimeout, 0);
  assert.ok(trigger.maxRetries > 0 && trigger.retryDelay > 0);

  const { default: worker } = await import(`${output}/bundle/${config.manifest.mainModule}`);
  assert.equal(worker.fetch, undefined);
  let retried = false;
  await worker.queue(
    {
      messages: [
        {
          body: { type: 'email', event: 'activation', requestId: 'id' },
          retry() {
            retried = true;
          },
          ack: assert.fail,
        },
      ],
    },
    {},
  );
  assert.ok(retried);
});
