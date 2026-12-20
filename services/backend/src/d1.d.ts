// These deprecation tags are program-wide. Oxlint enforces them only in src.
// Workers exposes both ambient and module versions of the D1 classes.
import '@cloudflare/workers-types';

declare global {
  interface D1Database {
    /** @deprecated Use a Reylo query from src/queries/<feature>/ with .run(). */
    prepare(query: string): D1PreparedStatement;
    /** @deprecated Use Reylo batch() with .bindParams(). */
    batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]>;
    /** @deprecated Use a Reylo query from src/queries/<feature>/ with .run(). */
    exec(query: string): Promise<D1ExecResult>;
  }
  interface D1DatabaseSession {
    /** @deprecated Use a Reylo query from src/queries/<feature>/ with .run(). */
    prepare(query: string): D1PreparedStatement;
    /** @deprecated Use Reylo batch() with .bindParams(). */
    batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]>;
  }
}

declare module '@cloudflare/workers-types' {
  interface D1Database {
    /** @deprecated Use a Reylo query from src/queries/<feature>/ with .run(). */
    prepare(query: string): D1PreparedStatement;
    /** @deprecated Use Reylo batch() with .bindParams(). */
    batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]>;
    /** @deprecated Use a Reylo query from src/queries/<feature>/ with .run(). */
    exec(query: string): Promise<D1ExecResult>;
  }
  interface D1DatabaseSession {
    /** @deprecated Use a Reylo query from src/queries/<feature>/ with .run(). */
    prepare(query: string): D1PreparedStatement;
    /** @deprecated Use Reylo batch() with .bindParams(). */
    batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]>;
  }
}
