import { seedMutations, type ServerSchema, type SyncServerConfig } from '@syncular/server';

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
  const revision = await db
    .prepare('SELECT revision FROM admin_request_generation WHERE id=1')
    .first<number>('revision');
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
      clientId: 'admin-request-revision',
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
