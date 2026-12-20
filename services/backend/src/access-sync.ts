import {
  compileSchema,
  D1ServerStorage,
  ReactionRunner,
  seedMutations,
  SeedMutationError,
  ValidationRejection,
  type ServerSchema,
  type ValidatorRegistry,
  type ReactionPlanner,
  type SyncServerConfig,
} from '@syncular/server';
import { text, uuid } from './http.ts';
import { submitRequest } from './requests.ts';
import { HTTPException } from 'hono/http-exception';

export const accessPartition = 'access-v1';

// Access submissions, request history changes and newly granted admin request scopes.
export function wakesAccessSync(path: string) {
  return (
    path.startsWith('/access/') ||
    path === '/api/requests' ||
    /^\/api\/requests\/[^/]+\/redeem$/.test(path) ||
    /^\/api\/admin\/codes\/[^/]+\/review$/.test(path) ||
    /^\/api\/admin\/invitations\/[^/]+\/accept$/.test(path)
  );
}

export const accessTables: ServerSchema['tables'] = [
  {
    name: 'access_submissions',
    primaryKey: 'id',
    scopes: ['owner:{owner_id}'],
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'owner_id', type: 'string', nullable: false },
      { name: 'name', type: 'string', nullable: false },
      { name: 'email', type: 'string', nullable: false },
      { name: 'reason', type: 'string', nullable: false },
      { name: 'result', type: 'string', nullable: true, serverOwned: true },
    ],
  },
  {
    name: 'access_history',
    primaryKey: 'id',
    scopes: ['owner:{owner_id}'],
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'owner_id', type: 'string', nullable: false },
      { name: 'revision', type: 'integer', nullable: false },
      { name: 'data', type: 'string', nullable: false },
    ],
  },
];

export const accessValidators: ValidatorRegistry = {
  admin_request_revision: () => {
    throw new ValidationRejection('access.read_only');
  },
  access_history: () => {
    throw new ValidationRejection('access.read_only');
  },
  access_submissions: (op, ctx) => {
    if (ctx.partition !== accessPartition || op.op !== 'upsert' || !op.row)
      throw new ValidationRejection('access.invalid_submission');
    const row = op.row;
    try {
      if (!uuid.test(text(row.id, 36)) || row.owner_id !== ctx.actorId) throw new Error();
      text(row.name, 200);
      text(row.reason, 2000, { multiline: true });
      if (!/^[^\s@<>,;:"\\]+@[^\s@<>,;:"\\]+\.[^\s@<>,;:"\\]+$/.test(text(row.email, 254)))
        throw new Error();
      if (
        op.stored &&
        ['id', 'owner_id', 'name', 'email', 'reason'].some((k) => row[k] !== op.stored![k])
      )
        throw new Error();
    } catch {
      throw new ValidationRejection('access.invalid_submission');
    }
  },
};

export const accessReactions: ReactionPlanner = ({ partition, operations }) =>
  partition === accessPartition
    ? operations
        .filter((op) => op.table === 'access_submissions' && !op.stored)
        .map((op) => ({
          key: op.rowId,
          type: 'access.submit',
          version: 1,
          payload: {
            id: String(op.row!.id),
            owner_id: String(op.row!.owner_id),
            name: String(op.row!.name),
            email: String(op.row!.email),
            reason: String(op.row!.reason),
          },
          maxAttempts: 100,
        }))
    : [];

/** D1 triggers durably capture HTTP/admin/redemption changes in the same transaction. */
export async function drainAccessSync(env: { DB: D1Database }, config: SyncServerConfig) {
  const { storage, schema } = config;
  if (
    storage instanceof D1ServerStorage &&
    !(await storage.migrateSchema(compileSchema(schema))).complete
  )
    return;
  // Only this server-local configuration may publish authority rows or submission receipts.
  const internal = {
    ...config,
    resolveScopes: () => ({ owner_id: ['*'] }),
    reactionPlanner: undefined,
    validators: {
      access_history: (op: Parameters<ValidatorRegistry[string]>[0]) => {
        if (op.stored && Number(op.row!.revision) < Number(op.stored.revision))
          throw new ValidationRejection('access.stale_projection');
      },
      access_submissions: (op: Parameters<ValidatorRegistry[string]>[0]) => ({
        result: op.row!.result,
      }),
    },
  };
  await new ReactionRunner<{
    'access.submit': { id: string; owner_id: string; name: string; email: string; reason: string };
  }>({
    storage,
    partition: accessPartition,
    workerId: 'access',
    handlers: {
      'access.submit': async ({ payload, idempotencyKey }) => {
        const { owner_id, ...input } = payload;
        await env.DB.prepare('INSERT INTO users(firebase_uid) VALUES (?) ON CONFLICT DO NOTHING')
          .bind(owner_id)
          .run();
        let receipt: string;
        try {
          const result = await submitRequest(env.DB, owner_id, input);
          receipt = result.status === 409 ? 'duplicate' : 'accepted';
        } catch (error) {
          if (!(error instanceof HTTPException) || error.status >= 500) throw error;
          receipt = 'invalid';
        }
        // serverOwned input is stripped by Syncular; materialize only from this trusted validator.
        await seedMutations(
          {
            ...internal,
            validators: {
              ...internal.validators,
              access_submissions: () => ({
                result: receipt,
              }),
            },
          },
          {
            partition: accessPartition,
            actorId: 'access-publisher',
            clientId: 'access-receipts',
            commitId: idempotencyKey,
          },
          [{ table: 'access_submissions', op: 'upsert', values: { ...payload, result: null } }],
        );
      },
    },
  }).runOnce();
  const { results } = await env.DB.prepare(
    'SELECT seq, request_id, owner_id, data FROM access_sync_outbox ORDER BY seq LIMIT 20',
  ).all<{
    seq: number;
    request_id: string;
    owner_id: string;
    data: string;
  }>();
  for (const row of results) {
    try {
      await seedMutations(
        internal,
        {
          partition: accessPartition,
          actorId: 'access-publisher',
          clientId: 'access-history',
          commitId: String(row.seq),
        },
        [
          {
            table: 'access_history',
            op: 'upsert',
            values: {
              id: row.request_id,
              owner_id: row.owner_id,
              revision: row.seq,
              data: row.data,
            },
          },
        ],
      );
    } catch (error) {
      if (!(error instanceof SeedMutationError) || error.code !== 'access.stale_projection')
        throw error;
    }
    await env.DB.prepare('DELETE FROM access_sync_outbox WHERE seq=?').bind(row.seq).run();
  }
}
