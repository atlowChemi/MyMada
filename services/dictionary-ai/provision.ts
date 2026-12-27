import { setTimeout } from 'node:timers/promises';

const name = 'mymada-dictionary-ai-production';
type QueueInfo = {
  queue_name: string;
  consumers: { script?: string }[];
  producers: { script?: string }[];
  settings: { delivery_delay?: number; delivery_paused?: boolean };
};

export async function productionQueue(
  account: string,
  token: string,
  action: 'provision' | 'verify',
  request = fetch,
) {
  if (!account || !token) throw new Error('Missing Cloudflare account or API token');
  const url = `https://api.cloudflare.com/client/v4/accounts/${account}/queues`;
  const headers = { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' };
  const response = await request(`${url}?queue_name=${name}`, { headers });
  if (!response.ok) throw new Error(`Queue lookup failed: ${response.status}`);
  const list = (await response.json()) as { success: boolean; result: QueueInfo[] };
  if (!list.success) throw new Error('Queue lookup failed');
  const queue = list.result.find((q) => q.queue_name === name);
  if (action === 'verify') {
    return (
      !!queue &&
      queue.consumers.length === 1 &&
      queue.consumers[0]?.script === name &&
      queue.producers.some((p) => p.script === 'mymada-backend-production') &&
      !queue.settings.delivery_paused &&
      !queue.settings.delivery_delay
    );
  }
  if (queue) {
    if (
      queue.consumers.some((c) => c.script !== name) ||
      queue.settings.delivery_paused ||
      queue.settings.delivery_delay
    )
      throw new Error(`Unexpected consumer or delivery settings on ${name}`);
    return true;
  }
  const created = await request(url, {
    method: 'POST',
    headers,
    body: JSON.stringify({ queue_name: name }),
  });
  if (!created.ok || !((await created.json()) as { success: boolean }).success)
    throw new Error(`Failed to create ${name}: ${created.status}`);
  return true;
}

if (import.meta.main) {
  const account = process.env.CLOUDFLARE_ACCOUNT_ID ?? '';
  const token = process.env.CLOUDFLARE_API_TOKEN ?? '';
  if (process.argv[2] === '--verify') {
    for (let attempt = 0; !(await productionQueue(account, token, 'verify')); attempt++) {
      if (attempt === 4)
        throw new Error(`Missing producer, consumer or immediate delivery on ${name}`);
      await setTimeout(3000);
    }
  } else await productionQueue(account, token, 'provision');
}
