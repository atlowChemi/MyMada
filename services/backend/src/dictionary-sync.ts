import { outbox, projectTerm, projectSuggestion, ackEvent } from '@mymada/db/dictionary';
import { enqueueReviews } from './dictionary-ai.ts';
import type { ApiBindings } from './http.ts';
import {
  ReactionRunner,
  seedMutations,
  registerRemoteCommand,
  remoteCommand,
  ValidationRejection,
  pruneReactions,
  pruneCommitLog,
  type ServerSchema,
  type ValidatorRegistry,
  type ReactionPlanner,
  type SyncServerConfig,
} from '@syncular/server';
import type { RowValue } from '@syncular/core';
import { HTTPException } from 'hono/http-exception';
import { applyDictionaryCommand, dictionaryCommand, type DictionaryCommand } from './dictionary.ts';
import { newCommandRow } from './sync-command.ts';
import { schemaReady } from './sync-maintenance.ts';
import { publisherClientIds } from './sync-publishers.ts';
import { publishReview } from './review-notifications.ts';
import type { NotificationBindings } from './notifications.ts';

export const dictionaryPartition = 'dictionary-v1';
export const dictionaryTables: ServerSchema['tables'] = [
  {
    name: 'dictionary_commands',
    primaryKey: 'id',
    scopes: ['owner:{owner_id}'],
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'owner_id', type: 'string', nullable: false },
      { name: 'kind', type: 'string', nullable: false },
      ...[
        'suggestion_id',
        'term_id',
        'name',
        'definition',
        'suggestion_version',
        'current_revision_id',
      ].map((name) => ({ name, type: 'string' as const, nullable: true })),
      { name: 'result', type: 'string', nullable: true, serverOwned: true },
    ],
  },
  {
    name: 'dictionary_term_rows',
    primaryKey: 'id',
    scopes: ['dictionary:{public_scope}'],
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'public_scope', type: 'string', nullable: false },
      { name: 'name', type: 'string', nullable: false },
      { name: 'definition', type: 'string', nullable: false },
      { name: 'current_revision_id', type: 'string', nullable: false },
    ],
  },
  {
    name: 'dictionary_pending_rows',
    primaryKey: 'id',
    scopes: ['owner:{owner_id}'],
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'owner_id', type: 'string', nullable: false },
      { name: 'term_id', type: 'string', nullable: true },
      { name: 'name', type: 'string', nullable: false },
      { name: 'definition', type: 'string', nullable: false },
      { name: 'version', type: 'string', nullable: false },
      { name: 'updated_at', type: 'integer', nullable: false },
    ],
  },
];

const readOnly = () => {
  throw new ValidationRejection('dictionary.read_only');
};
export const dictionaryValidators: ValidatorRegistry = {
  dictionary_term_rows: readOnly,
  dictionary_pending_rows: readOnly,
  dictionary_commands: (op, ctx) => {
    const row = newCommandRow(op, ctx, dictionaryPartition);
    if (!row) throw new ValidationRejection('dictionary.invalid_command');
    try {
      const { owner_id: _owner, result: _result, ...input } = row;
      dictionaryCommand(input);
    } catch {
      throw new ValidationRejection('dictionary.invalid_command');
    }
  },
};

export const dictionaryReactions: ReactionPlanner = ({ partition, operations }) =>
  partition === dictionaryPartition
    ? operations
        .filter((op) => op.table === 'dictionary_commands' && !op.stored)
        .map((op) => {
          const { owner_id, result: _result, ...input } = op.row!;
          return {
            key: op.rowId,
            type: 'dictionary.command',
            version: 1,
            payload: { ...dictionaryCommand(input), owner_id: String(owner_id), result: null },
            maxAttempts: 100,
          };
        })
    : [];

// Private in-process publication; never registered on the wire.
const publish = registerRemoteCommand(
  remoteCommand<{
    table: string;
    rowId: string;
    row: Record<string, RowValue> | null;
  }>('dictionary.publish'),
  {
    authorize: ({ actorId, partition, clientId }) =>
      actorId === 'dictionary-publisher' &&
      clientId === publisherClientIds.dictionary &&
      partition === dictionaryPartition,
    run: async (_context, { table, rowId, row }) =>
      row ? [{ table, op: 'upsert', values: row }] : [{ table, op: 'delete', rowId }],
  },
);

export async function drainDictionarySync(
  env: NotificationBindings & Pick<ApiBindings, 'DICTIONARY_AI'>,
  config: SyncServerConfig,
) {
  const { storage } = config;
  if (!(await schemaReady(config))) return;
  await storage.touchPartition(dictionaryPartition, Date.now(), crypto.randomUUID());
  const internal: SyncServerConfig = {
    ...config,
    resolveScopes: () => ({ owner_id: ['*'], public_scope: ['published'] }),
    reactionPlanner: undefined,
    validators: {},
  };
  await new ReactionRunner<{
    'dictionary.command': DictionaryCommand & { owner_id: string; result: string | null };
  }>({
    storage,
    partition: dictionaryPartition,
    workerId: 'dictionary',
    handlers: {
      'dictionary.command': async ({ payload, idempotencyKey }) => {
        const { owner_id, result: _result, ...command } = payload;
        let result: string;
        try {
          result = JSON.stringify(await applyDictionaryCommand(env.DB, owner_id, command));
        } catch (error) {
          if (!(error instanceof HTTPException) || error.status >= 500) throw error;
          result = JSON.stringify({ id: command.id, result: 'invalid' });
        }
        await seedMutations(
          { ...internal, validators: { dictionary_commands: () => ({ result }) } },
          {
            partition: dictionaryPartition,
            actorId: 'dictionary-publisher',
            clientId: publisherClientIds.dictionary,
            commitId: idempotencyKey,
          },
          [
            {
              table: 'dictionary_commands',
              op: 'upsert',
              values: { ...payload, name: null, definition: null, result: null },
            },
          ],
        );
      },
    },
  }).runOnce();
  const results = await outbox.run(env.DB);
  const notified = new Set<string>();
  await enqueueReviews(env, results);
  for (const event of results) {
    const term = event.table_name === 'dictionary_terms';
    const table = term ? 'dictionary_term_rows' : 'dictionary_pending_rows';
    // Current authority prevents delayed events from resurrecting decided proposals.
    const row = term
      ? await projectTerm.run(env.DB, { id: event.row_id })
      : await projectSuggestion.run(env.DB, { id: event.row_id });
    const result = await publish.run(
      { ...internal, partition: dictionaryPartition, actorId: 'dictionary-publisher' },
      publisherClientIds.dictionary,
      `projection:${event.seq}`,
      { table, rowId: event.row_id, row },
    );
    if (result.kind !== 'command' || result.status === 'rejected')
      throw new Error('Dictionary projection rejected');
    if (!term && row && !notified.has(event.row_id)) {
      notified.add(event.row_id);
      if (!(await publishReview(env, 'dictionary_submission', event.row_id))) continue;
    }
    await ackEvent.run(env.DB, { seq: event.seq });
  }
  await pruneReactions({ storage, partition: dictionaryPartition, nowMs: Date.now() });
  if (await storage.getPartitionLogEpoch(dictionaryPartition))
    await pruneCommitLog({
      storage,
      partition: dictionaryPartition,
      nowMs: Date.now(),
      retention: { minRetainedCommits: 0 },
    });
}
