import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { cp, mkdtemp, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { promisify } from 'node:util';

const exec = promisify(execFile);

await test('checked-in migration numbers are unique', async () => {
  const files = (await readdir(join(import.meta.dirname, '../migrations'))).filter((file) =>
    file.endsWith('.sql'),
  );
  const numbers = files.map((file) => {
    assert.match(file, /^\d{4}_.+\.sql$/);
    return Number(file.slice(0, 4));
  });
  assert.equal(
    new Set(numbers).size,
    numbers.length,
    `Duplicate migration numbers: ${files.join(', ')}`,
  );
});

await test('cf applies pending migrations once and does not record failed migrations', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'mymada-migrations-'));
  const migrations = join(directory, 'migrations');
  const run = () =>
    exec(
      'pnpm',
      [
        'exec',
        'cf',
        'd1',
        'migrations',
        'apply',
        '00000000-0000-4000-8000-000000000297',
        '--local',
        '--persist-to',
        join(directory, 'state'),
        '--dir',
        migrations,
      ],
      { cwd: join(import.meta.dirname, '..'), timeout: 30_000 },
    );
  try {
    await cp(join(import.meta.dirname, '../migrations'), migrations, { recursive: true });
    assert.match((await run()).stdout, /0001_access_requests\.sql/);
    assert.deepEqual(JSON.parse((await run()).stdout), []);

    // A later migration failing must fail deployment, roll back its earlier SQL,
    // and remain pending rather than being marked as successfully applied.
    const candidate = join(migrations, '9999_failure_probe.sql');
    await writeFile(candidate, 'CREATE TABLE migration_probe (id INTEGER); INVALID SQL;');
    await assert.rejects(run());
    await writeFile(candidate, 'CREATE TABLE migration_probe (id INTEGER);');
    assert.match((await run()).stdout, /9999_failure_probe\.sql/);
    assert.deepEqual(JSON.parse((await run()).stdout), []);
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
});
