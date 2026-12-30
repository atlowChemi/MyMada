import { digest } from '@mymada/common/alerts';
import type { AuthConfig } from '@mymada/common/firebase';
import {
  advanceFanout,
  clearSignals,
  groupIncidents,
  installations,
  nextFanout,
  queuePage,
  viewers,
} from '@mymada/db/alerts';
import { batch } from 'reylo';
import { activeAccount, type Lookup } from './recipients.ts';

export async function fanout(env: AuthConfig & { DB: D1Database }, lookup?: Lookup) {
  const { DB } = env;
  const now = Date.now();
  const id = crypto.randomUUID();
  // A crash after clearing the individual signals leaves a recoverable group.
  const [, , group] = await batch(DB, [
    groupIncidents.bindParams({ id, now }),
    clearSignals.bindParams({ id }),
    nextFanout.bindParams({ now }),
  ]);
  if (!group || group.due_at == null) return;
  const cursor = {
    id: group.id,
    uid: group.after_uid,
    installation: group.after_installation,
    due: group.due_at,
  };
  const targets = [];
  const page = group.active ? await viewers.run(DB, { after: cursor.uid }) : [];
  if (group.active && cursor.installation) page.unshift({ user_uid: cursor.uid });
  let next_uid = '';
  let next_installation = '';
  let unavailable = false;
  for (const { user_uid: uid } of page.slice(0, 4)) {
    next_uid = uid;
    const account = await activeAccount(env, uid, lookup).catch(() => {
      unavailable = true;
      return null;
    });
    if (!account) continue;
    const after = uid === cursor.uid ? cursor.installation : '';
    if (group.failed_channel !== 'email' && !after && account.email)
      targets.push({
        uid,
        id: crypto.randomUUID(),
        channel: 'email',
        key: await digest(['email', account.email]),
      });
    if (group.failed_channel === 'fcm') continue;
    const devices = await installations.run(DB, { uid, after });
    for (const { installation_id: installation } of devices) {
      targets.push({
        uid,
        installation,
        id: crypto.randomUUID(),
        channel: 'fcm',
        key: await digest(['fcm', uid, installation]),
      });
    }
    if (devices.length === 25) {
      next_installation = devices[24]!.installation_id;
      break;
    }
  }
  const done = !unavailable && page.length <= 4 && !next_installation;
  // Concurrent runs may inspect the same page. Only its current cursor can commit.
  await batch(DB, [
    queuePage.bindParams({ ...cursor, now, targets: JSON.stringify(targets) }),
    advanceFanout.bindParams({
      ...cursor,
      // Retry this page without blocking other groups or duplicating committed targets.
      now: unavailable ? now + 3_600_000 : now,
      active: Number(group.active),
      done: Number(done),
      next_uid: unavailable ? cursor.uid : done ? '' : next_uid,
      next_installation: unavailable ? cursor.installation : next_installation,
      retry: now + 3_600_000,
    }),
  ]);
}
