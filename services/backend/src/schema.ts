import { SyncError, type ResolveScopes, type ServerSchema } from '@syncular/server';
import { accountStillValid, firebaseAuth, type AuthConfig } from './auth.ts';
import { accessPartition, accessTables } from './access-sync.ts';

export const schema: ServerSchema = {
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

export const resolveScopes =
  (config: AuthConfig): ResolveScopes =>
  async ({ actorId, partition, context, clientId }) => {
    if (
      clientId === 'access-receipts' ||
      clientId === 'access-history' ||
      !['synthetic-v1', accessPartition].includes(partition) ||
      !(await accountStillValid(firebaseAuth(config), actorId, context))
    ) {
      throw new SyncError('sync.auth_required');
    }
    return { owner_id: [actorId] };
  };
