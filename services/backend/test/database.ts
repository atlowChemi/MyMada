import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { basename } from 'node:path';
import type { DatabaseSync } from 'node:sqlite';
import type { TestContext } from 'node:test';
import { migrationFiles } from '@mymada/db/migrations';
import { Miniflare } from 'miniflare';

export function emptyD1(t: TestContext) {
  const mf = new Miniflare({
    workers: [
      {
        config: {
          name: 'backend-test',
          compatibilityDate: '2026-12-08',
          env: { DB: { type: 'd1', name: 'backend-test' } },
          manifest: {
            mainModule: 'index.js',
            modules: { 'index.js': { type: 'esm', contents: 'export default {}' } },
          },
        },
      },
    ],
  });
  t.after(() => mf.dispose());
  return mf.getD1Database('DB');
}

export function migrationUnderTest(name: string) {
  const files = migrationFiles();
  const index = files.findIndex((file) => basename(file) === name);
  assert.ok(index >= 0, `Missing migration: ${name}`);
  const migrationFile = files[index]!;
  const preceding = files.slice(0, index);
  return {
    migrationFile,
    migration: readFileSync(migrationFile, 'utf8'),
    preceding,
    replayBefore: (db: DatabaseSync) => {
      db.exec('PRAGMA foreign_keys=ON');
      for (const file of preceding) db.exec(readFileSync(file, 'utf8'));
    },
  };
}
