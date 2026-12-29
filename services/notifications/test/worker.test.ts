import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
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
  const database = '00000000-0000-4000-8000-000000000001';
  execFileSync('cf', ['build', '--mode', 'production'], {
    stdio: 'inherit',
    env: {
      ...process.env,
      ENABLE_ALERT_DELIVERY: 'true',
      CLOUDFLARE_ACCOUNT_ID: '0'.repeat(32),
      BACKEND_D1_ID: database,
      FIREBASE_PROJECT_ID: 'demo-mymada',
      BACKEND_URL: 'https://backend.invalid',
      ACTIVATION_LINK_URL: 'https://app.invalid/activate',
      ADMIN_INVITATION_LINK_URL: '',
    },
  });
  const output = '../.cloudflare/output/v1/workers/default';
  const config = JSON.parse(
    await readFile(new URL(`${output}/worker.config.json`, import.meta.url), 'utf8'),
  );
  assert.equal(config.workersDev, false);
  assert.equal(config.previewUrls, false);
  assert.deepEqual(config.env, {
    ENVIRONMENT: { type: 'text', value: 'production' },
    NOTIFICATIONS: { type: 'queue', name: 'mymada-notifications-production' },
    DB: { type: 'd1', name: 'mymada-backend-production-sync', id: database },
    FIREBASE_PROJECT_ID: { type: 'text', value: 'demo-mymada' },
    FIREBASE_SERVICE_ACCOUNT: { type: 'secret' },
    RESEND_API_KEY: { type: 'secret' },
    ACTIVATION_KEY: { type: 'secret' },
    ACTIVATION_LINK_URL: { type: 'text', value: 'https://app.invalid/activate' },
    ADMIN_INVITATION_LINK_URL: { type: 'text', value: 'https://backend.invalid/admin-invite' },
  });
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
