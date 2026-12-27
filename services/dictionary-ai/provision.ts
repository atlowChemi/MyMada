import { setTimeout } from 'node:timers/promises';

// Shared by the two deployment workflows. No Worker runtime dependencies.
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
  action: 'provision' | 'producer' | 'consumer',
  request = fetch,
) {
  if (!account || !token) throw new Error('Missing Cloudflare account or API token');
  const url = `https://api.cloudflare.com/client/v4/accounts/${account}/queues`;
  const headers = { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' };
  async function lookup() {
    const response = await request(`${url}?queue_name=${name}`, { headers });
    if (!response.ok) throw new Error(`Queue lookup failed: ${response.status}`);
    const list = (await response.json()) as { success: boolean; result: QueueInfo[] };
    if (!list.success) throw new Error('Queue lookup failed');
    const queue = list.result.find((q) => q.queue_name === name);
    if (
      queue &&
      (queue.consumers.some((c) => c.script !== name) ||
        queue.settings.delivery_paused ||
        queue.settings.delivery_delay)
    )
      throw new Error(`Unexpected consumer or delivery settings on ${name}`);
    return queue;
  }
  const queue = await lookup();
  if (action === 'producer')
    return !!queue?.producers.some((p) => p.script === 'mymada-backend-production');
  if (action === 'consumer') return queue?.consumers.length === 1;
  if (queue) return true;
  const created = await request(url, {
    method: 'POST',
    headers,
    body: JSON.stringify({ queue_name: name }),
  });
  if (!created.ok || !((await created.json()) as { success: boolean }).success) {
    // The other deployment may have created it between our lookup and POST.
    if (!(await lookup())) throw new Error(`Failed to create ${name}: ${created.status}`);
  }
  return true;
}

if (import.meta.main) {
  const account = process.env.CLOUDFLARE_ACCOUNT_ID ?? '';
  const token = process.env.CLOUDFLARE_API_TOKEN ?? '';
  const action = process.argv[2];
  if (action !== 'provision' && action !== 'producer' && action !== 'consumer')
    throw new Error('Expected provision, producer or consumer');
  for (let attempt = 0; !(await productionQueue(account, token, action)); attempt++) {
    if (attempt === 4) throw new Error(`Missing ${action} on ${name}`);
    await setTimeout(3000);
  }
}
