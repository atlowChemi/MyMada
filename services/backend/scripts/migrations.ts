import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';

// D1 keeps the original filenames. Reylo's schema-only baseline is never deployed.
export function migrationFiles(root = join(import.meta.dirname, '..')): string[] {
  return ['migrations', 'reylo/migrations'].flatMap((directory) =>
    readdirSync(join(root, directory))
      .filter((name) => name.endsWith('.sql') && name !== 'init.sql')
      .sort()
      .map((name) => join(root, directory, name)),
  );
}

// Let SQLite parse statements, including trigger bodies and generated SQL with
// no blank lines. Replaying a disposable schema lets it prepare later statements.
export function* migrationStatements(files = migrationFiles()): Generator<string> {
  const db = new DatabaseSync(':memory:');
  try {
    db.exec('PRAGMA foreign_keys=ON');
    for (const file of files) {
      let remaining = readFileSync(file, 'utf8');
      while (remaining.trim()) {
        let statement;
        try {
          statement = db.prepare(remaining);
        } catch (error) {
          if (
            error instanceof TypeError &&
            error.message === 'The SQL query contains no statements.'
          )
            break;
          throw error;
        }
        const sql = statement.sourceSQL;
        statement.run();
        yield sql;
        remaining = remaining.slice(sql.length);
      }
    }
  } finally {
    db.close();
  }
}
