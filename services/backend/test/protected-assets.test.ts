import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { promisify } from 'node:util';
import { validateDispatchConfig } from '../src/dispatch-config.ts';

const exec = promisify(execFile);

await test('protected asset validates and cf upload/readback preserves exact bytes in local R2', async () => {
  const content = await readFile(
    `${import.meta.dirname}/../../../protected-assets/dispatch-v1.json`,
    'utf8',
  );
  validateDispatchConfig(content);
  const directory = await mkdtemp(join(tmpdir(), 'mymada-protected-assets-'));
  const file = join(directory, 'fixture.json');
  const run = (...args: string[]) =>
    exec(
      'pnpm',
      [
        'exec',
        'cf',
        'r2',
        'objects',
        ...args,
        '--bucket-name',
        'private-fixture',
        '--local',
        '--persist-to',
        join(directory, 'state'),
      ],
      { cwd: join(import.meta.dirname, '..'), timeout: 30_000 },
    );
  try {
    const fixture = '{"fixture":"שלום"}\n';
    await writeFile(file, fixture);
    await run('put', 'dispatch-v1.json', '--content-type', 'application/json', '--file', file);
    assert.equal((await run('get', 'dispatch-v1.json')).stdout, fixture);
    const changed = '{"fixture":"updated"}\n';
    await writeFile(file, changed);
    await run('put', 'dispatch-v1.json', '--content-type', 'application/json', '--file', file);
    assert.equal((await run('get', 'dispatch-v1.json')).stdout, changed);
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
});
