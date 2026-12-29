import { normalizedEmail } from '@mymada/common/email';
import { digest } from '@mymada/common/alerts';
import { firebaseAuth, type AuthConfig } from '@mymada/common/firebase';
import { recipient } from '@mymada/db/alerts';

export type AlertTarget = { uid: string; destinationKey?: string } & (
  | { channel: 'email' }
  | { channel: 'fcm'; installation: string }
);

type Account = { uid: string; disabled: boolean; email?: string; emailVerified: boolean };
export type Lookup = (uid: string) => Promise<Account>;

export async function activeAccount(
  env: AuthConfig,
  uid: string,
  lookup: Lookup = (uid) => firebaseAuth(env).getUser(uid),
) {
  let account: Account;
  try {
    account = await lookup(uid);
  } catch (error) {
    if (error instanceof Error && 'code' in error && error.code === 'auth/user-not-found')
      return null;
    throw new Error('Alert account lookup unavailable');
  }
  if (account.uid !== uid || account.disabled !== false) return null;
  return {
    email: account.emailVerified === true && account.email ? normalizedEmail(account.email) : null,
  };
}

// Resolve immediately before each submission. Only the caller handling the
// provider request may see the destination; never persist or log this result.
export async function resolveTarget(
  env: AuthConfig & { DB: D1Database },
  target: AlertTarget,
  lookup?: Lookup,
) {
  const { uid } = target;
  const account = await activeAccount(env, uid, lookup);
  if (!account) return null;
  // Check the grant after the network call, including on retries.
  const row = await recipient.run(env.DB, {
    uid,
    installation: target.channel === 'fcm' ? target.installation : null,
  });
  if (!row) return null;
  const destination = target.channel === 'fcm' ? row.fcm_token : account.email;
  if (!destination) return null;
  // Pin email retries to the original address. Token rotation preserves the
  // installation identity, while a change of owner invalidates the old intent.
  const destinationKey = await digest(
    target.channel === 'fcm' ? ['fcm', uid, target.installation] : ['email', destination],
  );
  if (target.destinationKey !== undefined && target.destinationKey !== destinationKey) return null;
  return { destination, destinationKey };
}
