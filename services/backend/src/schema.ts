import { SyncError, type ResolveScopes, type ServerSchema } from '@syncular/server';
import { verifyIdentity, type AuthConfig } from './auth.ts';

export const schema: ServerSchema = {
  version: 1,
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
  ],
};

export const resolveScopes =
  (config: AuthConfig & { DB: D1Database }): ResolveScopes =>
  async ({ actorId, partition, context }) => {
    const session =
      context && /^[a-f0-9]{64}$/.test(context)
        ? await config.DB.prepare('SELECT token FROM auth_sessions WHERE id = ? AND expires_at > ?')
            .bind(context, Math.floor(Date.now() / 1000))
            .first<{ token: string }>()
        : null;
    const identity = session ? await verifyIdentity(session.token, config) : null;
    if (!identity || identity.actorId !== actorId || identity.partition !== partition) {
      throw new SyncError('sync.auth_required');
    }
    return { owner_id: [identity.actorId] };
  };
