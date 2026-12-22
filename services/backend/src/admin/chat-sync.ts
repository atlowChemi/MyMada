import { revision as chatRevision } from '@mymada/db/admin-chats';
import { seedMutations, type ServerSchema, type SyncServerConfig } from '@syncular/server';
import { publisherClientIds } from '../sync-publishers.ts';

export const adminChatPartition = 'admin-chats-v1';
export const adminChatTable: ServerSchema['tables'][number] = {
  name: 'admin_chat_revision',
  primaryKey: 'id',
  scopes: ['admin:{admin_scope}'],
  columns: [
    { name: 'id', type: 'string', nullable: false },
    { name: 'admin_scope', type: 'string', nullable: false },
    { name: 'revision', type: 'integer', nullable: false },
  ],
};

export async function publishAdminChatRevision(db: D1Database, config: SyncServerConfig) {
  const { revision } = await chatRevision.run(db);
  await seedMutations(
    {
      ...config,
      resolveScopes: () => ({ admin_scope: ['chats'] }),
      validators: { admin_chat_revision: () => {} },
      reactionPlanner: undefined,
    },
    {
      partition: adminChatPartition,
      actorId: 'chat-publisher',
      clientId: publisherClientIds.adminChat,
      commitId: String(revision),
    },
    [
      {
        table: 'admin_chat_revision',
        op: 'upsert',
        values: { id: 'chats', admin_scope: 'chats', revision },
      },
    ],
  );
}
