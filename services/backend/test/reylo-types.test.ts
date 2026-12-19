import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { mkdtemp, readFile, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import { promisify } from 'node:util';

const exec = promisify(execFile);
const root = join(import.meta.dirname, '..');

await test('pinned Oxlint and tsrs check Reylo SQL imports with external code enabled', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'mymada-reylo-types-'));
  try {
    await symlink(join(root, 'node_modules'), join(directory, 'node_modules'), 'dir');
    await writeFile(join(directory, 'package.json'), '{"private":true,"type":"module"}');
    await writeFile(
      join(directory, 'tsconfig.json'),
      JSON.stringify({
        compilerOptions: {
          strict: true,
          target: 'ESNext',
          module: 'ESNext',
          moduleResolution: 'Bundler',
          noEmit: true,
          skipLibCheck: true,
        },
        contentMappers: [{ package: 'reylo' }],
        include: ['probe.ts'],
      }),
    );
    await writeFile(
      join(directory, '.reylo.yaml'),
      'direct_url: sqlite:./schema.sqlite\nenv: []\njs:\n  drivers: [d1]\n',
    );
    const db = new DatabaseSync(join(directory, 'schema.sqlite'));
    try {
      db.exec(await readFile(join(root, 'reylo/migrations/init.sql'), 'utf8'));
    } finally {
      db.close();
    }
    await writeFile(
      join(directory, 'profile.sql'),
      'SELECT firebase_uid AS uid, name FROM users WHERE firebase_uid = :uid',
    );
    const probe = join(directory, 'probe.ts');
    const lint = (env: NodeJS.ProcessEnv) =>
      exec(join(root, 'node_modules/.bin/oxlint'), ['--type-aware', '--type-check', 'probe.ts'], {
        cwd: directory,
        env,
        timeout: 30_000,
      });
    await writeFile(
      probe,
      "import profile from './profile.sql';\nprofile.bindParams({ uid: 'example' });\n",
    );
    await assert.rejects(lint({ ...process.env, TSRS_LINT_RUN_EXTERNAL_CODE: '0' }), {
      code: 1,
      stdout: /runExternalCode/,
    });
    const enabled = { ...process.env, TSRS_LINT_RUN_EXTERNAL_CODE: '1' };
    await lint(enabled);
    await writeFile(
      probe,
      "import profile from './profile.sql';\nprofile.bindParams({ uid: 123 });\n",
    );
    await assert.rejects(lint(enabled), { code: 1, stdout: /not assignable to type 'string'/ });
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
});
