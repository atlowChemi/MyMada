import { revision as requestRevision } from '@mymada/db/admin-codes';
import { revision as chatRevision } from '@mymada/db/admin-chats';
import { pending } from '@mymada/db/sync';
import { D1ServerStorage } from '@syncular/server';
import { batch } from 'reylo';
import { accessPartition } from './access-sync.ts';
import { adminChatPartition } from './admin/chat-sync.ts';
import { adminRequestPartition } from './admin/request-sync.ts';
import { chatPartition } from './chat-sync.ts';
import { dictionaryPartition } from './dictionary-sync.ts';
import { schema } from './schema.ts';
import { schemaReady } from './sync-maintenance.ts';
import { publisherClientIds } from './sync-publishers.ts';

// Only scheduled probes use this storage. Writes stay on each coordinator's FIFO.
const probes = new WeakMap<D1Database, D1ServerStorage>();

export async function scheduledSync(db: D1Database, scheduledTime: number) {
  const minute = Math.floor(scheduledTime / 60_000);
  const all = { access: true, chat: true, dictionary: true };
  if (minute % 60 === 0) return all; // Prune idle partitions and reconcile unconditionally.
  if (minute % 5 !== 0) return pending.run(db);

  // Check once rather than cold-starting five hosts to discover no work.
  const storage = probes.get(db) ?? new D1ServerStorage(db);
  // Syncular batches reads on the instance. Never share in-flight I/O across events.
  probes.delete(db);
  if (!(await schemaReady({ storage, schema }))) return all;
  const [work, requests, chats] = await batch(db, [
    pending.bindParams(),
    requestRevision.bindParams(),
    chatRevision.bindParams(),
  ]);
  const reactions = async (partition: string) => {
    const rows = await storage.listReactions(partition, {
      statuses: ['pending', 'leased'],
      limit: 1,
    });
    return rows.length > 0;
  };
  // An interrupted wake can leave the application outbox empty before the
  // admin publisher records its idempotent commit for the current revision.
  const [requestCommit, chatCommit, access, chat, dictionary] = await Promise.all([
    storage.getPushResult(
      adminRequestPartition,
      publisherClientIds.adminRequest,
      String(requests!.revision),
    ),
    storage.getPushResult(adminChatPartition, publisherClientIds.adminChat, String(chats.revision)),
    reactions(accessPartition),
    reactions(chatPartition),
    reactions(dictionaryPartition),
  ]);
  probes.set(db, storage);
  return {
    access: work.access || access || requestCommit?.status !== 'applied',
    chat: work.chat || chat || chatCommit?.status !== 'applied',
    dictionary: work.dictionary || dictionary,
  };
}
