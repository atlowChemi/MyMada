import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFile, mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const cli = join(dirname(fileURLToPath(import.meta.resolve('oxlint/package.json'))), 'bin/oxlint');

await test('raw D1 lint applies only to application sources', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'mymada-d1-'));
  try {
    for (const path of ['src/admin', 'test', 'scripts']) {
      await mkdir(join(directory, path), { recursive: true });
    }
    for (const path of ['.oxlintrc.json', 'scripts/lint-rules.mjs']) {
      await copyFile(path, join(directory, path));
    }
    for (const path of ['src', 'src/admin', 'test', 'scripts']) {
      await writeFile(
        join(directory, path, 'fixture.ts'),
        `
        import { batch } from 'reylo';
        import * as reylo from 'reylo';
        db.prepare(sql);
        env.DB['exec'](sql);
        session?.batch(items);
        const { prepare: make } = db;
        const method = 'prepare';
        const store = env.DB;
        store[method](sql);
        const { DB: client } = env;
        client.exec(sql);
        export function read(connection: D1Database) { return connection.prepare(sql); }
        db.withSession().batch(items);
        export const run = () => make(sql);
        /Bearer/.exec(header);
        const re = /Bearer/;
        re.exec(header);
        new RegExp(pattern).exec(header);
        reylo.batch(db, items);
        export const { batch: size } = config;
        export function example(flag = true) { return flag; }
        query.run(db, params);
        batch(db, [query.bindParams(params)]);
      `,
      );
    }
    const result = spawnSync(process.execPath, [cli, '--format', 'json', '.'], {
      cwd: directory,
      encoding: 'utf8',
    });
    assert.ifError(result.error);
    assert.equal(result.status, 1, result.stdout + result.stderr);
    const { diagnostics } = JSON.parse(result.stdout) as {
      diagnostics: { filename: string; code: string }[];
    };
    for (const path of ['src', 'src/admin', 'test', 'scripts']) {
      const errors = diagnostics.filter((entry) => entry.filename === `${path}/fixture.ts`);
      assert.equal(
        errors.filter((e) => e.code.includes('no-positional-boolean-defaults')).length,
        1,
        result.stdout,
      );
      assert.equal(
        errors.filter((e) => e.code.includes('no-raw-d1')).length,
        path.startsWith('src') ? 8 : 0,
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
            resolve('.oxlintrc.json'),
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
