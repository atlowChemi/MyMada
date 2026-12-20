import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import { URL } from 'node:url';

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
  assert.equal(trigger.name, 'mymada-notifications-development');
  assert.equal(trigger.deadLetterQueue, `${trigger.name}-dlq`);
  assert.equal(trigger.maxBatchTimeout, 0);
  assert.ok(trigger.maxRetries > 0 && trigger.retryDelay > 0);

  const { default: worker } = await import(`${output}/bundle/${config.manifest.mainModule}`);
  assert.equal(worker.fetch, undefined);
  let retried = false;
  await worker.queue({
    retryAll() {
      retried = true;
    },
  });
  assert.ok(retried);
});
