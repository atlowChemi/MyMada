export async function provision(account: string, token: string, request = fetch) {
  if (!account || !token) throw new Error('Missing Cloudflare account or API token');
  const url = `https://api.cloudflare.com/client/v4/accounts/${account}/queues`;
  const headers = { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' };
  const name = 'mymada-notifications-production';
  for (const queue_name of [`${name}-dlq`, name]) {
    const response = await request(`${url}?queue_name=${queue_name}`, { headers });
    if (!response.ok) throw new Error(`Queue lookup failed: ${response.status}`);
    const list = (await response.json()) as { success: boolean; result: { queue_name: string }[] };
    if (!list.success) throw new Error('Queue lookup failed');
    if (list.result.some((queue) => queue.queue_name === queue_name)) continue;
    const created = await request(url, {
      method: 'POST',
      headers,
      body: JSON.stringify({ queue_name }),
    });
    if (!created.ok || !((await created.json()) as { success: boolean }).success)
      throw new Error(`Failed to create ${queue_name}: ${created.status}`);
  }
}

if (import.meta.main)
  await provision(process.env.CLOUDFLARE_ACCOUNT_ID ?? '', process.env.CLOUDFLARE_API_TOKEN ?? '');
