import assert from 'node:assert/strict';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { clientSchemas } from '../scripts/client-schema.ts';
import { schema } from '../src/schema.ts';

await test('native schemas check independent pins and regenerate only on explicit write', async (t) => {
  const root = await mkdtemp(join(tmpdir(), 'mymada-schemas-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  const assets = [
    'apps/mymada/src/main/assets/sync-schema.json',
    'apps/mymada/src/main/assets/dictionary-sync-schema.json',
    'apps/admin/src/main/assets/sync-schema.json',
  ];
  for (const asset of assets) {
    const path = join(root, asset);
    await mkdir(dirname(path), { recursive: true });
    await writeFile(path, await readFile(resolve(import.meta.dirname, '../../..', asset)));
  }
  await clientSchemas(root);
  for (const asset of assets) {
    const path = join(root, asset);
    const original = await readFile(path, 'utf8');
    const drift = original.replace('"type": "string"', '"type": "integer"');
    await writeFile(path, drift);
    await assert.rejects(clientSchemas(root), (error: Error) =>
      error.message.includes(`${asset}: native sync schema is stale`),
    );
    assert.equal(await readFile(path, 'utf8'), drift);
    await writeFile(path, original);
  }
  const dictionary = join(root, assets[1]);
  await writeFile(dictionary, '{"version":-1}');
  await assert.rejects(
    clientSchemas(root),
    /dictionary-sync-schema\.json: unsupported native sync schema version -1/,
  );
  assert.equal(await readFile(dictionary, 'utf8'), '{"version":-1}');

  await clientSchemas(root, { write: true });
  await clientSchemas(root);
  const generated = await readFile(dictionary, 'utf8');
  assert.equal(JSON.parse(generated).version, schema.version);
  await clientSchemas(root, { write: true });
  for (const asset of assets) assert.equal(await readFile(join(root, asset), 'utf8'), generated);
});
