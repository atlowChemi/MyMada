import { SyncError, type ResolveScopes, type ServerSchema } from '@syncular/server';
import { accountStillValid, firebaseAuth, type AuthConfig } from './auth.ts';
import { accessPartition, accessTables } from './access-sync.ts';
import { chatPartition, chatTables } from './chat-sync.ts';
import { ownRoom } from './chat.ts';

export const legacySchema: ServerSchema = {
  version: 2,
  tables: [
    {
      name: 'private_notes',
      primaryKey: 'id',
      columns: [
        { name: 'id', type: 'string', nullable: false },
        { name: 'owner_id', type: 'string', nullable: false },
        { name: 'text', type: 'string', nullable: false },
      ],
      scopes: ['owner:{owner_id}'],
    },
    ...accessTables,
  ],
};

// Additive chat rollout keeps the already-shipped access replica serving v2.
export const schema: ServerSchema = {
  version: 3,
  tables: [...legacySchema.tables, ...chatTables],
};
export const supportedSchemas = [schema, legacySchema] as const;

export const resolveScopes =
  (config: AuthConfig & { DB?: D1Database }): ResolveScopes =>
  async ({ actorId, partition, context, clientId }) => {
    if (
      clientId === 'access-receipts' ||
      clientId === 'access-history' ||
      clientId === 'chat-publisher' ||
      !['synthetic-v1', accessPartition, chatPartition].includes(partition) ||
      !(await accountStillValid(firebaseAuth(config), actorId, context))
    ) {
      throw new SyncError('sync.auth_required');
    }
    if (partition === chatPartition) {
      const db = config.DB;
      if (!db) throw new SyncError('sync.auth_required');
      await db
        .prepare('INSERT INTO users(firebase_uid) VALUES (?) ON CONFLICT DO NOTHING')
        .bind(actorId)
        .run();
      const { results } = await db
        .prepare('SELECT permission FROM user_permissions WHERE user_uid=?')
        .bind(actorId)
        .all<{ permission: string }>();
      const grants = new Set(results.map((row) => row.permission));
      return {
        owner_id: [actorId],
        room_id: grants.has('chat:view_all')
          ? ['*']
          : grants.has('chat:view')
            ? [ownRoom(actorId)]
            : [],
      };
    }
    return { owner_id: [actorId] } as Record<string, string[]>;
  };
