import assert from 'node:assert/strict';
import { isDeepStrictEqual, parseArgs } from 'node:util';
import { loadEnv } from 'vite';
import backendConfig from '../cloudflare.config.ts';

export const expirationSeconds = 2 * 24 * 60 * 60;
const prefixes = ['seg/', 'rec/', 'find/'];
type Rule = {
  id: string;
  enabled: boolean;
  conditions: { prefix?: string; [key: string]: unknown };
  [key: string]: unknown;
};
type Lifecycle = { rules: Rule[]; [key: string]: unknown };

function lifecycle(value: unknown): Lifecycle {
  assert.ok(value && typeof value === 'object' && !Array.isArray(value), 'Invalid lifecycle');
  const config = value as Lifecycle;
  assert.ok(Array.isArray(config.rules), 'Missing lifecycle rules');
  const ids = new Set<string>();
  for (const rule of config.rules) {
    assert.ok(rule && typeof rule === 'object' && !Array.isArray(rule), 'Invalid rule');
    assert.ok(
      typeof rule.id === 'string' && rule.id.length > 0 && !ids.has(rule.id),
      'Invalid rule ID',
    );
    ids.add(rule.id);
    assert.equal(typeof rule.enabled, 'boolean', 'Invalid rule enabled flag');
    assert.ok(
      rule.conditions && typeof rule.conditions === 'object' && !Array.isArray(rule.conditions),
      'Invalid rule conditions',
    );
    assert.ok(
      rule.conditions.prefix === undefined || typeof rule.conditions.prefix === 'string',
      'Invalid rule prefix',
    );
  }
  return config;
}

export function retentionRules(input: unknown): Lifecycle {
  const config = structuredClone(lifecycle(input));
  for (const prefix of prefixes) {
    const id = `syncular-cache-${prefix.slice(0, -1)}-expire-2-days`;
    for (const rule of config.rules) {
      if (rule.id === id) {
        assert.ok(isDeepStrictEqual(rule.conditions, { prefix }), 'Owned lifecycle rule conflict');
      } else if (rule.enabled && rule.deleteObjectsTransition !== undefined) {
        const other = rule.conditions.prefix ?? '';
        assert.ok(
          !prefix.startsWith(other) && !other.startsWith(prefix),
          'Overlapping lifecycle expiration; resolve manually',
        );
      }
    }
    const existing = config.rules.find((rule) => rule.id === id);
    const replacement = {
      ...existing,
      id,
      enabled: true,
      conditions: { prefix },
      deleteObjectsTransition: { condition: { type: 'Age', maxAge: expirationSeconds } },
    };
    if (existing) Object.assign(existing, replacement);
    else config.rules.push(replacement);
  }
  return config;
}

// Compare independent of API rule ordering, while retaining every field.
function same(left: Lifecycle, right: Lifecycle) {
  const ordered = (config: Lifecycle) => ({
    ...config,
    rules: [...config.rules].sort((a, b) => a.id.localeCompare(b.id)),
  });
  return isDeepStrictEqual(ordered(left), ordered(right));
}

export async function reconcileRetention(
  { accountId, bucket, token }: { accountId: string; bucket: string; token: string },
  fetcher: typeof fetch = fetch,
) {
  assert.match(accountId, /^[a-f0-9]{32}$/i, 'Invalid Cloudflare account');
  assert.ok(bucket.length > 0 && token.length > 0, 'Missing bucket or API token');
  const url = `https://api.cloudflare.com/client/v4/accounts/${accountId}/r2/buckets/${encodeURIComponent(bucket)}/lifecycle`;
  async function request(method: 'GET' | 'PUT', body?: Lifecycle) {
    const response = await fetcher(url, {
      method,
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      ...(body ? { body: JSON.stringify(body) } : {}),
      signal: AbortSignal.timeout(30_000),
    });
    assert.ok(response.ok, `Lifecycle ${method} failed: HTTP ${response.status}`);
    const data = (await response.json()) as { success?: boolean; result?: unknown };
    assert.equal(data?.success, true, `Lifecycle ${method} API failure`);
    return data.result;
  }
  const before = lifecycle(await request('GET'));
  const desired = retentionRules(before);
  if (same(before, desired)) return 'unchanged';
  // The API replaces the whole policy and offers no conditional PUT. Deployment
  // serialization + this reread detect drift; operators must serialize edits too.
  assert.ok(
    same(before, lifecycle(await request('GET'))),
    'Lifecycle changed during reconciliation',
  );
  // Never retry an ambiguous PUT. A later invocation starts with a fresh GET.
  await request('PUT', desired);
  assert.ok(same(desired, lifecycle(await request('GET'))), 'Lifecycle readback mismatch');
  return 'updated';
}

export function retentionTarget(mode: string) {
  assert.ok(['staging', 'production'].includes(mode), 'Explicit staging/production mode required');
  const config = backendConfig({ mode, isPreview: false });
  const env = loadEnv(mode, `${import.meta.dirname}/..`, '');
  return {
    accountId: config.accountId ?? '',
    bucket: config.worker.env.SEGMENTS.name ?? '',
    token: env.CLOUDFLARE_API_TOKEN ?? '',
  };
}

if (import.meta.main) {
  try {
    const { values } = parseArgs({ options: { mode: { type: 'string' } } });
    console.log(
      `Segment retention: ${await reconcileRetention(retentionTarget(values.mode ?? ''))}`,
    );
  } catch {
    // API payloads and environment values must not enter deployment logs.
    console.error(
      'Segment retention failed; deployment stopped. Inspect policy/auth before rerunning.',
    );
    process.exitCode = 1;
  }
}
