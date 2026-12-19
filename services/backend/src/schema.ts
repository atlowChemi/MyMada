import { SyncError, type ResolveScopes, type ServerSchema } from '@syncular/server';
import { accountStillValid, firebaseAuth, type AuthConfig } from './auth.ts';
import { accessPartition, accessTables } from './access-sync.ts';
import { chatPartition, chatTables } from './chat-sync.ts';
import { ownRoom } from './chat.ts';
import { adminRequestPartition, adminRequestTable } from './admin/request-sync.ts';
import { adminChatPartition, adminChatTable } from './admin/chat-sync.ts';
import { dictionaryPartition, dictionaryTables } from './dictionary-sync.ts';
import ensureDictionaryUser from './queries/dictionary/ensure-user.sql';
import activeDictionaryUser from './queries/dictionary/active-user.sql';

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
export const chatSchema: ServerSchema = {
  version: 3,
  tables: [...legacySchema.tables, ...chatTables],
};
export const requestSchema: ServerSchema = {
  version: 4,
  tables: [...chatSchema.tables, adminRequestTable],
};
export const adminChatSchema: ServerSchema = {
  version: 5,
  tables: [...requestSchema.tables, adminChatTable],
};
export const schema: ServerSchema = {
  version: 6,
  tables: [...adminChatSchema.tables, ...dictionaryTables],
};
export const supportedSchemas = [
  schema,
  adminChatSchema,
  requestSchema,
  chatSchema,
  legacySchema,
] as const;

export const resolveScopes =
  (config: AuthConfig & { DB?: D1Database }): ResolveScopes =>
  async ({ actorId, partition, context, clientId }) => {
    if (
      clientId === 'access-receipts' ||
      clientId === 'access-history' ||
      clientId === 'chat-publisher' ||
      clientId === 'admin-request-revision' ||
      clientId === 'admin-chat-revision' ||
      clientId === 'dictionary-publisher' ||
      ![
        'synthetic-v1',
        accessPartition,
        chatPartition,
        adminRequestPartition,
        adminChatPartition,
        dictionaryPartition,
      ].includes(partition) ||
      !(await accountStillValid(firebaseAuth(config), actorId, context))
    ) {
      throw new SyncError('sync.auth_required');
    }
    if (partition === dictionaryPartition) {
      if (!config.DB) throw new SyncError('sync.auth_required');
      await ensureDictionaryUser.run(config.DB, { uid: actorId });
      const active = await activeDictionaryUser.run(config.DB, { uid: actorId });
      if (!active) throw new SyncError('sync.auth_required');
      return { owner_id: [actorId], public_scope: ['published'] };
    }
    if (partition === chatPartition) {
      const db = config.DB;
      if (!db) throw new SyncError('sync.auth_required');
      await db
        .prepare('INSERT INTO users(firebase_uid) VALUES (?) ON CONFLICT DO NOTHING')
        .bind(actorId)
        .run();
      const { results } = await db
        .prepare(`SELECT permission FROM user_permissions
          JOIN users ON users.firebase_uid=user_uid AND users.state='active' WHERE user_uid=?`)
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
    if (partition === adminRequestPartition || partition === adminChatPartition) {
      if (!config.DB) throw new SyncError('sync.auth_required');
      const granted = await config.DB.prepare(
        `SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
         WHERE user_uid=? AND permission=?`,
      )
        .bind(actorId, partition === adminChatPartition ? 'chat:view_all' : 'codes:view')
        .first();
      return {
        admin_scope: granted ? [partition === adminChatPartition ? 'chats' : 'requests'] : [],
        owner_id: [],
      };
    }
    return { owner_id: [actorId] } as Record<string, string[]>;
  };
