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
  const run = (action: 'producer' | 'consumer' | 'provision') =>
    productionQueue('test', 'fake', action, request);
  assert.equal(await run('producer'), false);
  assert.equal(await run('consumer'), false);
  assert.equal(creates, 0);
  await run('provision');
  await run('provision');
  assert.equal(creates, 1);
  queue.consumers.push({ script: name });
  assert.equal(await run('consumer'), true);
  assert.equal(await run('producer'), false);
  queue.consumers.pop();
  queue.producers.push({ script: 'mymada-backend-production' });
  assert.equal(await run('producer'), true);
  assert.equal(await run('consumer'), false);
  queue.consumers.push({ script: 'another-worker' });
  await assert.rejects(run('provision'), /Unexpected consumer/);
  await assert.rejects(
    productionQueue('test', 'fake', 'provision', async () => new Response(null, { status: 403 })),
    /lookup failed/,
  );
});

await test('a concurrent create succeeds only after confirming the queue exists', async () => {
  let created = false;
  const request: typeof fetch = async (_, init) => {
    if (init?.method === 'POST') {
      created = true;
      return new Response(null, { status: 409 });
    }
    const queue = {
      queue_name: 'mymada-dictionary-ai-production',
      consumers: [],
      producers: [],
      settings: {},
    };
    return Response.json({ success: true, result: created ? [queue] : [] });
  };
  assert.equal(await productionQueue('test', 'fake', 'provision', request), true);
  await assert.rejects(
    productionQueue('test', 'fake', 'provision', async (_, init) =>
      init?.method === 'POST'
        ? new Response(null, { status: 403 })
        : Response.json({ success: true, result: [] }),
    ),
    /Failed to create/,
  );
});
