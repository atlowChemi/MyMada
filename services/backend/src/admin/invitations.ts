import { batch } from 'reylo';
import { authenticatedRoutes, fail, object, text, uuid, type ApiBindings } from '../http.ts';
import { requireGrant, validatePermissions, type Permission } from '../access.ts';
import { adminPermissions } from './session.ts';
import { activationKeys, encrypt, linkVerifier } from '../activation.ts';
import { firebaseAuth } from '../auth.ts';
import listGrants from '../queries/permissions/list-grants.sql';
import list from '../queries/admin-invitations/list.sql';
import detail from '../queries/admin-invitations/detail.sql';
import getInvitation from '../queries/admin-invitations/get.sql';
import create from '../queries/admin-invitations/create.sql';
import queueEmail from '../queries/admin-invitations/queue-email.sql';
import recordOperation from '../queries/admin-invitations/record-operation.sql';
import getResend from '../queries/admin-invitations/get-resend.sql';
import resend from '../queries/admin-invitations/resend.sql';
import requeueEmail from '../queries/admin-invitations/requeue-email.sql';
import revoke from '../queries/admin-invitations/revoke.sql';
import recordRevocation from '../queries/admin-invitations/record-revocation.sql';
import getPending from '../queries/admin-invitations/get-pending.sql';
import claim from '../queries/admin-invitations/claim.sql';
import bindUser from '../queries/admin-invitations/bind-user.sql';
import auditIdentity from '../queries/admin-invitations/audit-identity.sql';
import relink from '../queries/admin-invitations/relink.sql';
import retireDuplicate from '../queries/admin-invitations/retire-duplicate.sql';
import accept from '../queries/admin-invitations/accept.sql';
import auditGrants from '../queries/admin-invitations/audit-grants.sql';
import addGrant from '../queries/admin-invitations/add-grant.sql';
import updateProfile from '../queries/admin-invitations/update-profile.sql';
import completeAudit from '../queries/admin-invitations/complete-audit.sql';

const lifetime = 72 * 60 * 60_000;
// Preserve local-part spelling, including case, dots and plus tags; only DNS domains are case-insensitive.
export function invitationEmail(value: unknown) {
  const email = text(value, 254);
  if (
    !/^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?\.[A-Za-z]{2,}$/.test(
      email,
    )
  )
    fail(400, 'invalid_email');
  const at = email.lastIndexOf('@');
  const local = email.slice(0, at);
  if (
    local.length > 64 ||
    local.startsWith('.') ||
    local.endsWith('.') ||
    local.includes('..') ||
    email
      .slice(at + 1)
      .split('.')
      .some((label) => label.length > 63 || label.startsWith('-') || label.endsWith('-'))
  )
    fail(400, 'invalid_email');
  return local + '@' + email.slice(at + 1).toLowerCase();
}
const requestId = (value: unknown) => {
  const id = text(value, 36).toLowerCase();
  if (!uuid.test(id)) fail(400, 'invalid_request_id');
  return id;
};

async function credentials(env: ApiBindings, id: string, email: string, expires: number) {
  if (!env.RESEND_API_KEY || !env.ADMIN_INVITATION_LINK_URL)
    fail(503, 'invitations_not_configured');
  const keys = await activationKeys(env.ACTIVATION_KEY);
  const link = new URL(env.ADMIN_INVITATION_LINK_URL);
  if (
    link.protocol !== 'https:' ||
    link.username ||
    link.password ||
    link.search ||
    link.hash ||
    link.pathname !== '/admin-invite'
  )
    fail(503, 'invitations_not_configured');
  const token = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))))
    .replaceAll('+', '-')
    .replaceAll('/', '_')
    .replaceAll('=', '');
  link.hash = new URLSearchParams({ id, token }).toString();
  const message = JSON.stringify({
    from: 'MyMada <noreply@mymada.atlow.dev>',
    to: [email],
    subject: 'MyMada Admin — הזמנה / Invitation',
    text: `הוזמנת לנהל ב־MyMada. יש לפתוח באפליקציית הניהול ולהתחבר עם חשבון Google של כתובת הדוא״ל שאליה נשלחה ההזמנה.
You are invited to MyMada Admin. Open in the admin app and sign in with the Google account for this email address. An account will be created at sign-in if needed.
${link.toString()}
בתוקף עד / Expires: ${new Date(expires).toISOString()}
If the admin app is not installed, ask your administrator for the approved installation, then reopen this email link. Opening the web page does not grant access.
אם לא ציפית להזמנה, ניתן להתעלם ממנה. If unexpected, ignore this invitation.`,
  });
  return { verifier: await linkVerifier(token), payload: await encrypt(keys.aes, id, { message }) };
}

// Acceptance provisions/binds the recipient only inside its verified transaction.
export const invitations = authenticatedRoutes({ provisionUser: false });
invitations.use('*', async (c, next) => {
  c.header('Cache-Control', 'no-store');
  await next();
});
invitations.get('/', async (c) => {
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const after = c.req.query('after');
  if (after !== undefined) requestId(after);
  const rows = await list.run(c.env.DB, { after: after ?? '' });
  const grants = await listGrants.run(c.env.DB, { uid: actor });
  return c.json({
    invitations: rows.slice(0, 50).map((r) => ({ ...r, permissions: JSON.parse(r.permissions) })),
    next: rows.length > 50 ? rows[49]!.id : null,
    actor_uid: actor,
    actor_permissions: grants.map((g) => g.permission),
  });
});
invitations.get('/:id', async (c) => {
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const row = await detail.run(c.env.DB, { id: requestId(c.req.param('id')), actor });
  if (!row) fail(404, 'invitation_not_found');
  const grants = await listGrants.run(c.env.DB, { uid: actor });
  return c.json({
    ...row,
    permissions: JSON.parse(row.permissions),
    actor_uid: actor,
    actor_permissions: grants.map((g) => g.permission),
  });
});
invitations.post('/', async (c) => {
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view', 'admin_permissions:invite');
  const body = object(await c.req.json(), ['id', 'email', 'permissions']);
  const id = requestId(body.id),
    email = invitationEmail(body.email);
  const grants = validatePermissions(body.permissions).sort();
  if (
    !grants.length ||
    grants.some((g) => !adminPermissions.includes(g as (typeof adminPermissions)[number]))
  )
    fail(400, 'invalid_permissions');
  const required: [Permission, ...Permission[]] = [
    'admin_permissions:view',
    'admin_permissions:invite',
    ...grants,
  ];
  await requireGrant(c.env.DB, actor, ...required);
  const permissions = JSON.stringify(grants);
  const existing = async () => {
    const row = await getInvitation.run(c.env.DB, { id });
    if (!row) return false;
    if (row.inviter_uid !== actor || row.email !== email || row.permissions !== permissions)
      fail(409, 'invitation_conflict');
    return true;
  };
  if (await existing()) return c.json({ id }, 202);
  const now = Date.now(),
    expires = now + lifetime;
  const secret = await credentials(c.env, id, email, expires);
  const [created] = await batch(c.env.DB, [
    create.bindParams({
      id,
      email,
      actor,
      authTime: c.get('authTime'),
      permissions,
      verifier: secret.verifier,
      now,
      expires,
      required: JSON.stringify(required),
    }),
    queueEmail.bindParams({ id, payload: secret.payload, now }),
    recordOperation.bindParams({ op: id, id, actor, action: 'create', now }),
  ]);
  if (!created && !(await existing())) fail(409, 'invitation_conflict');
  return c.json({ id }, 202);
});
invitations.post('/:id/resend', async (c) => {
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view', 'admin_permissions:invite');
  const id = requestId(c.req.param('id'));
  const op = requestId(object(await c.req.json(), ['id']).id);
  const row = await getInvitation.run(c.env.DB, { id });
  if (!row || row.inviter_uid !== actor) fail(403, 'forbidden');
  await requireGrant(
    c.env.DB,
    actor,
    'admin_permissions:view',
    'admin_permissions:invite',
    ...JSON.parse(row.permissions),
  );
  const receipt = () => getResend.run(c.env.DB, { id, op, actor });
  if (await receipt()) return c.json({ id }, 202);
  const now = Date.now(),
    expires = now + lifetime;
  const secret = await credentials(c.env, id, row.email, expires);
  const [rotated] = await batch(c.env.DB, [
    resend.bindParams({
      id,
      op,
      verifier: secret.verifier,
      expires,
      authTime: c.get('authTime'),
      previous: row.revision,
      now,
      cutoff: now - 60_000,
    }),
    requeueEmail.bindParams({ id, payload: secret.payload, now }),
    recordOperation.bindParams({ op, id, actor, action: 'resend', now }),
  ]);
  if (!rotated && !(await receipt())) fail(409, 'resend_unavailable');
  return c.json({ id }, 202);
});
invitations.post('/:id/revoke', async (c) => {
  const actor = c.get('uid');
  await requireGrant(
    c.env.DB,
    actor,
    'admin_permissions:view',
    'admin_permissions:invite',
    'admin_permissions:delete',
  );
  const id = requestId(c.req.param('id'));
  object(await c.req.json(), []);
  await batch(c.env.DB, [
    revoke.bindParams({ id, actor }),
    recordRevocation.bindParams({ op: crypto.randomUUID(), id, actor }),
  ]);
  const row = await getInvitation.run(c.env.DB, { id });
  if (!row?.revoked_at) fail(409, 'invitation_unavailable');
  return c.json({ revoked: true });
});

// Authenticated identity only: deliberately no admin-session requirement for a first-time invitee.
invitations.post('/:id/accept', async (c) => {
  const id = requestId(c.req.param('id'));
  const token = text(object(await c.req.json(), ['token']).token, 43);
  if (!/^[A-Za-z0-9_-]{43}$/.test(token)) fail(400, 'invalid_payload');
  const email = c.get('verifiedEmail');
  if (!email) fail(403, 'verified_google_email_required');
  const verifier = await linkVerifier(token);
  const row = await getPending.run(c.env.DB, { id, verifier, email: invitationEmail(email) });
  if (!row) fail(409, 'invitation_unavailable');
  const uid = c.get('uid');
  if (row.inviter_uid === uid) fail(403, 'self_modification_forbidden');
  try {
    const auth = firebaseAuth(c.env);
    const [inviter, recipient] = await Promise.all([
      auth.getUser(row.inviter_uid),
      auth.getUser(uid),
    ]);
    const validAfter = inviter.tokensValidAfterTime
      ? Date.parse(inviter.tokensValidAfterTime) / 1000
      : 0;
    if (
      inviter.disabled ||
      !Number.isFinite(validAfter) ||
      validAfter > row.inviter_auth_time ||
      recipient.disabled ||
      !recipient.emailVerified ||
      !recipient.email ||
      invitationEmail(recipient.email) !== row.email
    )
      fail(403, 'invitation_authority_unavailable');
  } catch {
    fail(403, 'invitation_authority_unavailable');
  }
  const revision = crypto.randomUUID();
  const grants: Permission[] = JSON.parse(row.permissions);
  const identity = { id, uid, revision };
  const [, , , , , accepted] = await batch(c.env.DB, [
    claim.bindParams({ ...identity, previous: row.revision, verifier, email: row.email }),
    // Bind only when the UID has no account; editable contact email is never proof of ownership.
    bindUser.bindParams(identity),
    auditIdentity.bindParams(identity),
    // Relink every invitation before retiring an unclaimed duplicate.
    relink.bindParams({ revision }),
    retireDuplicate.bindParams({ revision }),
    accept.bindParams(identity),
    auditGrants.bindParams({ revision, actor: row.inviter_uid, uid }),
    ...grants
      .sort((a, b) => Number(!a.endsWith(':view')) - Number(!b.endsWith(':view')))
      .map((grant) => addGrant.bindParams({ ...identity, grant })),
    updateProfile.bindParams({ ...identity, name: c.get('displayName'), email: row.email }),
    completeAudit.bindParams({ uid, revision }),
  ]);
  if (!accepted) fail(409, 'invitation_unavailable');
  return c.json({ accepted: true });
});
