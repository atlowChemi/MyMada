import { readFile, writeFile } from 'node:fs/promises';
import { URL } from 'node:url';
import { schema as current, supportedSchemas } from '../src/schema.ts';

// One schema contract for every native feature. Server validators never ship to the app.
for (const app of ['mymada', 'admin']) {
  const path = new URL(`../../../apps/${app}/src/main/assets/sync-schema.json`, import.meta.url);
  const existing = await readFile(path, 'utf8');
  const schema = process.argv.includes('--write')
    ? current
    : supportedSchemas.find((schema) => schema.version === JSON.parse(existing).version);
  if (!schema) throw new Error('Native sync schema version is no longer served by the backend');
  const client = {
    version: schema.version,
    tables: schema.tables.map(({ name, primaryKey, columns, scopes, indexes }) => ({
      name,
      primaryKey,
      columns,
      scopes: scopes.map((scope) => (typeof scope === 'string' ? { pattern: scope } : scope)),
      // Native schema IR requires this field even when the server defaults it.
      ...(indexes
        ? { indexes: indexes.map((index) => ({ ...index, unique: index.unique ?? false })) }
        : {}),
    })),
  };
  const output = JSON.stringify(client, null, 2) + '\n';
  if (process.argv.includes('--write')) await writeFile(path, output);
  else if (existing !== output)
    throw new Error(
      'Native sync schema is stale; run node --import reylo/register scripts/client-schema.ts --write',
    );
}
