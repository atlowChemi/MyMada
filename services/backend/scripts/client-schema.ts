import { readFile, writeFile } from 'node:fs/promises';
import { URL } from 'node:url';
import { schema } from '../src/schema.ts';

// One schema contract for every native feature. Server validators never ship to the app.
const client = {
  version: schema.version,
  tables: schema.tables.map(({ name, primaryKey, columns, scopes, indexes }) => ({
    name,
    primaryKey,
    columns,
    scopes: scopes.map((scope) => (typeof scope === 'string' ? { pattern: scope } : scope)),
    ...(indexes ? { indexes } : {}),
  })),
};
const path = new URL('../../../apps/mymada/src/main/assets/sync-schema.json', import.meta.url);
const output = JSON.stringify(client, null, 2) + '\n';
if (process.argv.includes('--write')) await writeFile(path, output);
else if ((await readFile(path, 'utf8')) !== output)
  throw new Error('Native sync schema is stale; run node scripts/client-schema.ts --write');
