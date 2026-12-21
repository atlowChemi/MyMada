import { compileSchema, StorageQueryError, type SyncServerConfig } from '@syncular/server';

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
