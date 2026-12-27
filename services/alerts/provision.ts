// Notifications owns both queues. Never create a disconnected DLQ or replace another consumer.
const main = 'mymada-notifications-production';
const dlq = `${main}-dlq`;
type Queue = {
  queue_name: string;
  consumers: { script?: string; dead_letter_queue?: string; settings?: { max_retries?: number } }[];
  settings: { delivery_paused?: boolean };
};

export async function checkQueues(
  account: string,
  token: string,
  stage: 'check' | 'verify',
  request = fetch,
) {
  if (!account || !token) throw new Error('Missing Cloudflare credentials');
  async function lookup(name: string) {
    const response = await request(
      `https://api.cloudflare.com/client/v4/accounts/${account}/queues?queue_name=${name}`,
      {
        headers: { Authorization: `Bearer ${token}` },
      },
    );
    if (!response.ok) throw new Error(`Queue lookup failed: ${response.status}`);
    const list = (await response.json()) as { success: boolean; result: Queue[] };
    const queue = list.result.find((q) => q.queue_name === name);
    if (!list.success || !queue || queue.settings.delivery_paused)
      throw new Error(`Unavailable queue: ${name}`);
    return queue.consumers;
  }
  const [transport, alerts] = await Promise.all([lookup(main), lookup(dlq)]);
  if (
    transport.length !== 1 ||
    transport[0]?.script !== main ||
    transport[0].dead_letter_queue !== dlq ||
    transport[0].settings?.max_retries !== 3
  )
    throw new Error('Unexpected notification routing');
  if (alerts.length === 0 && stage === 'check') return;
  if (
    alerts.length !== 1 ||
    alerts[0]?.script !== 'mymada-alerts-production' ||
    alerts[0].dead_letter_queue ||
    (stage === 'verify' && alerts[0].settings?.max_retries !== 100)
  )
    throw new Error('Unexpected Alerts consumer');
}

if (import.meta.main) {
  const stage = process.argv[2];
  if (stage !== 'check' && stage !== 'verify') throw new Error('Expected check or verify');
  await checkQueues(
    process.env.CLOUDFLARE_ACCOUNT_ID ?? '',
    process.env.CLOUDFLARE_API_TOKEN ?? '',
    stage,
  );
}
