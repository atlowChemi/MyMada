import { readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { schema as current, supportedSchemas } from '../src/schema.ts';

// One schema contract for every native feature. Server validators never ship to the app.
export async function clientSchemas(root: string, { write = false } = {}) {
  for (const asset of [
    'apps/mymada/src/main/assets/sync-schema.json',
    'apps/mymada/src/main/assets/dictionary-sync-schema.json',
    'apps/admin/src/main/assets/sync-schema.json',
  ]) {
    await clientSchema(resolve(root, asset), { write });
  }
}

async function clientSchema(path: string, { write }: { write: boolean }) {
  const existing = await readFile(path, 'utf8');
  // --write targets latest. Don't ship a bulk rewrite: MyMada v4 and Admin v5
  // have separate rollout windows from the dictionary's v6 replica.
  let schema = current;
  if (!write) {
    let version: unknown;
    try {
      version = JSON.parse(existing)?.version;
    } catch (cause) {
      throw new Error(`${path}: invalid native sync schema JSON`, { cause });
    }
    const supported = supportedSchemas.find((candidate) => candidate.version === version);
    if (!supported)
      throw new Error(`${path}: unsupported native sync schema version ${JSON.stringify(version)}`);
    schema = supported;
  }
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
  if (write) await writeFile(path, output);
  else if (existing !== output)
    throw new Error(
      `${path}: native sync schema is stale; --write regenerates ALL assets at the latest version`,
    );
}

if (import.meta.main) {
  await clientSchemas(resolve(import.meta.dirname, '../../..'), {
    write: process.argv.includes('--write'),
  });
}
