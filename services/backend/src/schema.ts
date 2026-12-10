import type { ResolveScopes, ServerSchema } from '@syncular/server';

export const schema: ServerSchema = {
  version: 1,
  tables: [{
    name: 'private_notes',
    primaryKey: 'id',
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'owner_id', type: 'string', nullable: false },
      { name: 'text', type: 'string', nullable: false },
    ],
    scopes: ['owner:{owner_id}'],
  }],
};

export const resolveScopes: ResolveScopes = ({ actorId, partition, context }) => {
  if (partition !== 'synthetic-v1' || !actorId || actorId === '*' ||
    !context || !Number.isFinite(Number(context)) || Number(context) <= Date.now() / 1000) {
    throw new Error('Authentication expired');
  }
  return { owner_id: [actorId] };
};
