import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFile, mkdir, mkdtemp, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const cli = join(dirname(fileURLToPath(import.meta.resolve('oxlint/package.json'))), 'bin/oxlint');

await test('raw D1 lint applies only to application sources', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'mymada-d1-'));
  try {
    await symlink(resolve('../../node_modules'), join(directory, 'node_modules'), 'junction');
    const paths = [
      'services/backend/src',
      'services/backend/src/admin',
      'services/backend/test',
      'services/backend/scripts',
      'services/notifications/src',
    ];
    for (const path of ['scripts', ...paths]) {
      await mkdir(join(directory, path), { recursive: true });
    }
    await symlink(resolve('node_modules'), join(directory, 'services/node_modules'), 'junction');
    for (const path of [
      '.oxlintrc.json',
      'scripts/lint-rules.mjs',
      'services/backend/src/d1.d.ts',
    ]) {
      await copyFile(resolve('../..', path), join(directory, path));
    }
    await writeFile(
      join(directory, 'services/tsconfig.json'),
      JSON.stringify({
        compilerOptions: {
          strict: true,
          types: ['@cloudflare/workers-types'],
          module: 'ESNext',
          moduleResolution: 'Bundler',
          skipLibCheck: true,
        },
      }),
    );
    const source = `
        import '../../notifications/src/index.ts';
        export * from '@mymada/backend';
        import '@mymada/db/users';
        import * as reylo from 'reylo';
        declare const env: { DB: D1Database };
        declare const imported: import('@cloudflare/workers-types').D1Database;
        export function read() { return store.prepare('sql'); } // raw
        const store = env.DB;
        const method = 'prepare' as const;
        store[method]('sql'); // raw
        void env.DB['exec']('sql'); // raw
        void store.batch([]); // raw
        void store.withSession().batch([]); // raw
        imported.withSession().prepare('sql'); // raw
        export const { DB: { prepare } } = env; // raw
        export function nullable(c: D1Database | null) { return c?.prepare('sql'); } // raw
        export class Example {
          constructor(private db: D1Database) {}
          run() { return this.db.prepare('sql'); } // raw
        }
        [store].map(c => c.prepare('sql')); // raw
        const session = /Bearer/;
        session.exec('header');
        export function match(db: RegExp) { return db.exec('header'); }
        void reylo.batch(store, []);
        export function example(flag = true) { return flag; }
      `;
    for (const path of paths) {
      await writeFile(join(directory, path, 'fixture.ts'), source);
    }
    const result = spawnSync(process.execPath, [cli, '--type-aware', '--format', 'json', '.'], {
      cwd: directory,
      encoding: 'utf8',
    });
    assert.ifError(result.error);
    assert.equal(result.status, 1, result.stdout + result.stderr);
    assert.ok(result.stdout.trimStart().startsWith('{'), result.stdout + result.stderr);
    const { diagnostics } = JSON.parse(result.stdout) as {
      diagnostics: { filename: string; code: string; labels: { span: { line: number } }[] }[];
    };
    const rawLines = source
      .split('\n')
      .flatMap((line, i) => (line.endsWith('// raw') ? [i + 1] : []));
    for (const path of paths) {
      const errors = diagnostics.filter((entry) => entry.filename === `${path}/fixture.ts`);
      assert.equal(
        errors.filter((e) => e.code.includes('no-restricted-imports')).length,
        2,
        result.stdout,
      );
      assert.equal(
        errors.filter((e) => e.code.includes('no-positional-boolean-defaults')).length,
        1,
        result.stdout,
      );
      assert.deepEqual(
        errors
          .filter((e) => e.code.includes('no-deprecated'))
          .map((e) => e.labels[0]!.span.line)
          .sort((a, b) => a - b),
        path.startsWith('services/backend/src') ? rawLines : [],
        result.stdout,
      );
    }
  } finally {
    await rm(directory, { recursive: true, force: true });
  }
});

await test('named boolean options lint enforcement', { concurrency: true }, async (t) => {
  const cases: Promise<void>[] = [];
  for (const [name, source, expected] of [
    [
      'rejects positional defaults in functions, arrows, methods and constructor properties',
      `
export function declaration(value: string, multiline = false) { return [value, multiline]; }
export const expression = function (enabled = true) { return enabled; };
export const arrow = (enabled: boolean = false) => enabled;
export const object = { method(enabled = false) { return enabled; } };
export class Example {
  constructor(public enabled = false) {}
  static method(enabled = true) { return enabled; }
}
`,
      6,
    ],
    [
      'allows destructured options, boolean data and non-boolean defaults',
      `
export function options(value: string, { multiline = false }: { multiline?: boolean } = {}) {
  return [value, multiline];
}
export const arrow = ({ enabled = true } = {}) => enabled;
export function data(enabled: boolean) { return enabled; }
export function otherDefaults(count = 0, label = 'false') { return [count, label]; }
export const settings = { enabled: false };
`,
      0,
    ],
  ] as const) {
    cases[cases.length] = t.test(name, { concurrency: true }, async () => {
      const directory = await mkdtemp(join(tmpdir(), 'mymada-lint-'));
      try {
        const fixture = join(directory, 'fixture.ts');
        await writeFile(fixture, source);
        const result = spawnSync(
          process.execPath,
          [
            cli,
            '--config',
            resolve('../../.oxlintrc.json'),
            '--disable-nested-config',
            '--format',
            'json',
            fixture,
          ],
          { encoding: 'utf8' },
        );
        assert.ifError(result.error);
        assert.equal(result.status, expected ? 1 : 0, result.stdout + result.stderr);
        const output = JSON.parse(result.stdout) as { diagnostics: { message: string }[] };
        assert.equal(
          output.diagnostics.filter(
            (entry) => entry.message === 'Prefer named options over a positional boolean default.',
          ).length,
          expected,
          result.stdout,
        );
      } finally {
        await rm(directory, { recursive: true, force: true });
      }
    });
  }
  await Promise.all(cases);
});
