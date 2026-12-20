import type { BoundQuery } from 'reylo';

// Offline plans store positional SQLite bindings, never an executable query object.
export function planStatement<P>({ query, params }: BoundQuery<P, unknown, 'none', 'sqlite'>) {
  const statement = query['~standard'].query;
  return { sql: statement.text, params: statement.encode(params) };
}
