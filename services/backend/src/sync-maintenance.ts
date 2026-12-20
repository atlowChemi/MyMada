import { compileSchema, StorageQueryError, type SyncServerConfig } from '@syncular/server';
import pending from './queries/sync/pending.sql';

export async function schemaReady({
  storage,
  schema,
  checkpoints,
}: Pick<SyncServerConfig, 'storage' | 'schema' | 'checkpoints'>) {
  try {
    // Reuse the host's verified layout. Syncular still checks the D1 version
    // and migration fence on every warm call, and migrates on cold start.
    await storage.ensureSchema(compileSchema(schema), checkpoints);
    return true;
  } catch (error) {
    if (
      error instanceof StorageQueryError &&
      error.code === 'sync.storage.schema_migration_pending'
    )
      return false;
    throw error;
  }
}

export async function scheduledSync(db: D1Database, scheduledTime: number) {
  // Reactions, pruning and interrupted admin revision fanout can need recovery
  // even when no application outbox row remains.
  if (Math.floor(scheduledTime / 60_000) % 5 === 0)
    return { access: true, chat: true, dictionary: true };
  return pending.run(db);
}
