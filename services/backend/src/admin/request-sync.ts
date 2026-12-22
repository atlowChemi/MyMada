import { revision as getRevision } from '@mymada/db/admin-codes';
import { seedMutations, type ServerSchema, type SyncServerConfig } from '@syncular/server';
import { publisherClientIds } from '../sync-publishers.ts';

export const adminRequestPartition = 'admin-requests-v1';
export const adminRequestTable: ServerSchema['tables'][number] = {
  name: 'admin_request_revision',
  primaryKey: 'id',
  scopes: ['admin:{admin_scope}'],
  columns: [
    { name: 'id', type: 'string', nullable: false },
    { name: 'admin_scope', type: 'string', nullable: false },
    { name: 'revision', type: 'integer', nullable: false },
  ],
};

/** Only one current revision is replicated; history/PII stays behind paginated HTTP. */
export async function publishAdminRequestRevision(db: D1Database, config: SyncServerConfig) {
  const { revision } = (await getRevision.run(db))!;
  await seedMutations(
    {
      ...config,
      resolveScopes: () => ({ admin_scope: ['requests'] }),
      validators: { admin_request_revision: () => {} },
      reactionPlanner: undefined,
    },
    {
      partition: adminRequestPartition,
      actorId: 'access-publisher',
      clientId: publisherClientIds.adminRequest,
      commitId: String(revision),
    },
    [
      {
        table: 'admin_request_revision',
        op: 'upsert',
        values: { id: 'requests', admin_scope: 'requests', revision },
      },
    ],
  );
}
