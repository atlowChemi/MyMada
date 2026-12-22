import { outbox, projectRoom, projectMessage, ackEvent } from '@mymada/db/chat';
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
  type CommandMutation,
} from '@syncular/server';
import type { RowValue } from '@syncular/core';
import { HTTPException } from 'hono/http-exception';
import { applyChatCommand, chatCommand, purgeChat, type ChatCommand } from './chat.ts';
import { newCommandRow } from './sync-command.ts';
import { schemaReady } from './sync-maintenance.ts';
import { publishMessage, type NotificationBindings } from './notifications.ts';
import { publisherClientIds } from './sync-publishers.ts';

export const chatPartition = 'chat-v1';
export const chatTables: ServerSchema['tables'] = [
  {
    name: 'chat_commands',
    primaryKey: 'id',
    scopes: ['owner:{owner_id}'],
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'owner_id', type: 'string', nullable: false },
      { name: 'kind', type: 'string', nullable: false },
      { name: 'room_id', type: 'string', nullable: true },
      { name: 'text', type: 'string', nullable: true },
      { name: 'name', type: 'string', nullable: true },
      { name: 'legacy_id', type: 'string', nullable: true },
      { name: 'result', type: 'string', nullable: true, serverOwned: true },
    ],
  },
  {
    name: 'chat_room_rows',
    primaryKey: 'id',
    scopes: [{ pattern: 'chat:{room_id}', column: 'id' }],
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'name', type: 'string', nullable: true },
      { name: 'created_at', type: 'integer', nullable: false },
      { name: 'last_sent_at', type: 'integer', nullable: true },
      { name: 'seen_by_admin', type: 'integer', nullable: true },
    ],
  },
  {
    name: 'chat_message_rows',
    primaryKey: 'id',
    scopes: ['chat:{room_id}'],
    columns: [
      { name: 'id', type: 'string', nullable: false },
      { name: 'room_id', type: 'string', nullable: false },
      { name: 'text', type: 'string', nullable: false },
      // installation | admin; imported authors have no authenticated historical UID.
      { name: 'sender_kind', type: 'string', nullable: false },
      { name: 'sender_uid', type: 'string', nullable: true },
      { name: 'sent_at', type: 'integer', nullable: true },
      { name: 'legacy_sender', type: 'string', nullable: true },
    ],
    indexes: [{ name: 'chat_room_time', columns: ['room_id', 'sent_at', 'id'] }],
  },
];

export const chatValidators: ValidatorRegistry = {
  admin_chat_revision: () => {
    throw new ValidationRejection('chat.read_only');
  },
  chat_room_rows: () => {
    throw new ValidationRejection('chat.read_only');
  },
  chat_message_rows: () => {
    throw new ValidationRejection('chat.read_only');
  },
  chat_commands: (op, ctx) => {
    const row = newCommandRow(op, ctx, chatPartition);
    if (!row) throw new ValidationRejection('chat.invalid_command');
    try {
      const { owner_id: _owner, result: _result, ...input } = row;
      chatCommand(input);
    } catch {
      throw new ValidationRejection('chat.invalid_command');
    }
  },
};

export const chatReactions: ReactionPlanner = ({ partition, operations }) =>
  partition === chatPartition
    ? operations
        .filter((op) => op.table === 'chat_commands' && !op.stored)
        .map((op) => ({
          key: op.rowId,
          type: 'chat.command',
          version: 1,
          payload: {
            ...chatCommand({
              id: op.row!.id,
              kind: op.row!.kind,
              room_id: op.row!.room_id,
              text: op.row!.text,
              name: op.row!.name,
              legacy_id: op.row!.legacy_id,
            }),
            owner_id: String(op.row!.owner_id),
            result: null,
          },
          maxAttempts: 100,
        }))
    : [];

// Invoked only in-process by the serialized publisher, never registered on HTTP.
const publishChatRow = registerRemoteCommand(
  remoteCommand<{
    table: string;
    rowId: string;
    row: Record<string, RowValue> | null;
  }>('chat.publish'),
  {
    authorize: ({ actorId, partition, clientId }) =>
      actorId === 'chat-publisher' &&
      clientId === publisherClientIds.chat &&
      partition === chatPartition,
    run: async (context, { table, rowId, row }) => {
      if (!row) return [{ table, op: 'delete', rowId }];
      const stored = await context.getRow(table, rowId);
      const mutations: CommandMutation[] = [];
      if (table === 'chat_message_rows' && stored && stored.room_id !== row.room_id)
        mutations.push({
          table,
          op: 'rescope',
          values: { ...stored, room_id: row.room_id! },
        });
      // Rescope can change only scopes; apply any newer content in the same commit.
      mutations.push({ table, op: 'upsert', values: row });
      return mutations;
    },
  },
);

export async function drainChatSync(env: NotificationBindings, config: SyncServerConfig) {
  const { storage } = config;
  if (!(await schemaReady(config))) return;
  // In-process commands do not perform the wire handshake that seeds used to do.
  await storage.touchPartition(chatPartition, Date.now(), crypto.randomUUID());
  const internal: SyncServerConfig = {
    ...config,
    resolveScopes: () => ({ owner_id: ['*'], room_id: ['*'] }),
    reactionPlanner: undefined,
    validators: {},
  };
  await new ReactionRunner<{
    'chat.command': ChatCommand & { owner_id: string; result: string | null };
  }>({
    storage,
    partition: chatPartition,
    workerId: 'chat',
    handlers: {
      'chat.command': async ({ payload, idempotencyKey }) => {
        const { owner_id, result: _result, ...command } = payload;
        let result: string;
        try {
          result = (await applyChatCommand(env.DB, owner_id, command)).result;
        } catch (error) {
          if (!(error instanceof HTTPException) || error.status >= 500) throw error;
          result = 'invalid';
        }
        await seedMutations(
          {
            ...internal,
            validators: { chat_commands: () => ({ result }) },
          },
          {
            partition: chatPartition,
            actorId: 'chat-publisher',
            clientId: publisherClientIds.chat,
            commitId: idempotencyKey,
          },
          [
            {
              table: 'chat_commands',
              op: 'upsert',
              values: { ...payload, text: null, name: null, legacy_id: null, result: null },
            },
          ],
        );
      },
    },
  }).runOnce();
  await purgeChat(env.DB);
  const results = await outbox.run(env.DB);
  for (const event of results) {
    const room = event.table_name === 'chat_rooms';
    if (!room && event.table_name !== 'chat_messages') throw new Error('Unknown chat outbox table');
    // Read current state rather than a historical snapshot: a delayed pre-delete
    // outbox event cannot resurrect data after a later soft/physical deletion.
    const row = room
      ? await projectRoom.run(env.DB, { id: event.row_id })
      : await projectMessage.run(env.DB, { id: event.row_id });
    // A stable event ID makes retry after publication/before outbox deletion a no-op.
    const published = await publishChatRow.run(
      { ...internal, partition: chatPartition, actorId: 'chat-publisher' },
      publisherClientIds.chat,
      `projection:${event.seq}`,
      { table: room ? 'chat_room_rows' : 'chat_message_rows', rowId: event.row_id, row },
    );
    if (published.kind !== 'command' || published.status === 'rejected')
      throw new Error('Chat projection rejected');
    if (!room && row) {
      try {
        await publishMessage(env, event.row_id);
      } catch {
        console.error('Chat notification publish failed; retaining sync event');
        continue;
      }
    }
    await ackEvent.run(env.DB, { seq: event.seq });
  }
  await pruneReactions({ storage, partition: chatPartition, nowMs: Date.now() });
  if (await storage.getPartitionLogEpoch(chatPartition)) {
    await pruneCommitLog({
      storage,
      partition: chatPartition,
      nowMs: Date.now(),
      retention: { minRetainedCommits: 0 },
    });
  }
}
