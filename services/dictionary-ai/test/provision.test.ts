import assert from 'node:assert/strict';
import { test } from 'node:test';
import { productionQueue } from '../provision.ts';

await test('provision only the missing AI queue, verify without mutation and reject a competing consumer', async () => {
  const name = 'mymada-dictionary-ai-production';
  const queue = {
    queue_name: name,
    consumers: [] as { script: string }[],
    producers: [] as { script: string }[],
    settings: {},
  };
  let creates = 0;
  const request: typeof fetch = async (url, init) => {
    if (init?.method === 'POST') {
      assert.equal(url, 'https://api.cloudflare.com/client/v4/accounts/test/queues');
      assert.equal(init.body, JSON.stringify({ queue_name: name }));
      creates++;
      return Response.json({ success: true });
    }
    assert.equal(
      url,
      `https://api.cloudflare.com/client/v4/accounts/test/queues?queue_name=${name}`,
    );
    return Response.json({ success: true, result: creates ? [queue] : [] });
  };
  const run = (action: 'verify' | 'provision') => productionQueue('test', 'fake', action, request);
  assert.equal(await run('verify'), false);
  assert.equal(creates, 0);
  await run('provision');
  await run('provision');
  assert.equal(creates, 1);
  queue.consumers.push({ script: name });
  assert.equal(await run('verify'), false);
  queue.producers.push({ script: 'mymada-backend-production' });
  assert.equal(await run('verify'), true);
  queue.consumers[0]!.script = 'another-worker';
  await assert.rejects(run('provision'), /Unexpected consumer/);
  await assert.rejects(
    productionQueue('test', 'fake', 'provision', async () => new Response(null, { status: 403 })),
    /lookup failed/,
  );
});
