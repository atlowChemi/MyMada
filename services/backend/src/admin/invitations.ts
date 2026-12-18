import { authenticatedRoutes, fail, object, text, uuid, type ApiBindings } from '../http.ts';
import { requireGrant, validatePermissions, type Permission } from '../access.ts';
import { adminPermissions } from './session.ts';
import { activationKeys, encrypt, linkVerifier } from '../activation.ts';
import { firebaseAuth } from '../auth.ts';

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
type Invitation = {
  id: string;
  email: string;
  inviter_uid: string;
  inviter_auth_time: number;
  permissions: string;
  revision: string;
  token_verifier: string;
  expires_at: number;
  accepted_uid: string | null;
  accepted_at: number | null;
  revoked_at: number | null;
  user_id: string;
};
// These predicates are re-evaluated inside every writing transaction, not just before it.
const authority = `EXISTS (SELECT 1 FROM users WHERE firebase_uid=inviter_uid AND state='active')
 AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission='admin_permissions:view')
 AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission='admin_permissions:invite')
 AND NOT EXISTS (SELECT 1 FROM json_each(admin_invitations.permissions) g WHERE NOT EXISTS
   (SELECT 1 FROM user_permissions WHERE user_uid=inviter_uid AND permission=g.value))`;
const pending = `accepted_at IS NULL AND revoked_at IS NULL AND expires_at>unixepoch('subsec')*1000`;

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
  const rows =
    await c.env.DB.prepare(`SELECT i.id,i.email,i.inviter_uid,i.permissions,i.expires_at,i.accepted_at,i.revoked_at,
    e.sent_at,e.last_error,e.resend_count,
    CASE WHEN i.revoked_at IS NOT NULL THEN 'revoked' WHEN i.accepted_at IS NOT NULL THEN 'accepted'
      WHEN i.expires_at<=unixepoch('subsec')*1000 THEN 'expired' ELSE 'pending' END AS status
    FROM admin_invitations i JOIN invitation_emails e ON e.request_id=i.id WHERE i.id>?
    ORDER BY i.id LIMIT 51`)
      .bind(after ?? '')
      .all<Record<string, unknown> & { id: string; permissions: string }>();
  const grants = await c.env.DB.prepare('SELECT permission FROM user_permissions WHERE user_uid=?')
    .bind(actor)
    .all<{ permission: Permission }>();
  return c.json({
    invitations: rows.results
      .slice(0, 50)
      .map((r) => ({ ...r, permissions: JSON.parse(r.permissions) })),
    next: rows.results.length > 50 ? rows.results[49]!.id : null,
    actor_uid: actor,
    actor_permissions: grants.results.map((g) => g.permission),
  });
});
invitations.get('/:id', async (c) => {
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view');
  const row = await c.env.DB.prepare(`SELECT i.id,i.email,i.inviter_uid,i.permissions,i.expires_at,
    e.sent_at,e.last_error,e.resend_count,
    CASE WHEN i.revoked_at IS NOT NULL THEN 'revoked' WHEN i.accepted_at IS NOT NULL THEN 'accepted'
      WHEN i.expires_at<=unixepoch('subsec')*1000 THEN 'expired' ELSE 'pending' END AS status
    FROM admin_invitations i JOIN invitation_emails e ON e.request_id=i.id WHERE i.id=?
    AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:view')`)
    .bind(requestId(c.req.param('id')), actor)
    .first<Record<string, unknown> & { permissions: string }>();
  if (!row) fail(404, 'invitation_not_found');
  const grants = await c.env.DB.prepare('SELECT permission FROM user_permissions WHERE user_uid=?')
    .bind(actor)
    .all<{ permission: Permission }>();
  return c.json({
    ...row,
    permissions: JSON.parse(row.permissions),
    actor_uid: actor,
    actor_permissions: grants.results.map((g) => g.permission),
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
  await requireGrant(
    c.env.DB,
    actor,
    'admin_permissions:view',
    'admin_permissions:invite',
    ...grants,
  );
  const old = await c.env.DB.prepare('SELECT * FROM admin_invitations WHERE id=?')
    .bind(id)
    .first<Invitation>();
  if (old) {
    if (
      old.inviter_uid !== actor ||
      old.email !== email ||
      old.permissions !== JSON.stringify(grants)
    )
      fail(409, 'invitation_conflict');
    return c.json({ id }, 202);
  }
  const now = Date.now(),
    expires = now + lifetime;
  const secret = await credentials(c.env, id, email, expires);
  const result = await c.env.DB.batch([
    c.env.DB.prepare(`INSERT INTO admin_invitations
      (id,email,inviter_uid,inviter_auth_time,permissions,token_verifier,created_at,expires_at,revision)
      SELECT ?,?,?,?,?,?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM json_each(?) g WHERE NOT EXISTS
      (SELECT 1 FROM user_permissions WHERE user_uid=? AND permission=g.value)) ON CONFLICT DO NOTHING`).bind(
      id,
      email,
      actor,
      c.get('authTime'),
      JSON.stringify(grants),
      secret.verifier,
      now,
      expires,
      id,
      JSON.stringify(['admin_permissions:view', 'admin_permissions:invite', ...grants]),
      actor,
    ),
    c.env.DB.prepare(`INSERT INTO invitation_emails(request_id,encrypted_payload,created_at,queued_at)
      SELECT ?,?,?,? WHERE changes()=1`).bind(id, secret.payload, now, now),
    c.env.DB.prepare(`INSERT INTO invitation_operations(id,invitation_id,actor_uid,action,changed_at)
      SELECT ?,?,?,'create',? WHERE changes()=1`).bind(id, id, actor, now),
  ]);
  if (result[0]!.meta.changes === 0) {
    const retry = await c.env.DB.prepare('SELECT * FROM admin_invitations WHERE id=?')
      .bind(id)
      .first<Invitation>();
    if (
      !retry ||
      retry.inviter_uid !== actor ||
      retry.email !== email ||
      retry.permissions !== JSON.stringify(grants)
    )
      fail(409, 'invitation_conflict');
  }
  return c.json({ id }, 202);
});
invitations.post('/:id/resend', async (c) => {
  const actor = c.get('uid');
  await requireGrant(c.env.DB, actor, 'admin_permissions:view', 'admin_permissions:invite');
  const id = requestId(c.req.param('id'));
  const op = requestId(object(await c.req.json(), ['id']).id);
  const row = await c.env.DB.prepare('SELECT * FROM admin_invitations WHERE id=?')
    .bind(id)
    .first<Invitation>();
  if (!row || row.inviter_uid !== actor) fail(403, 'forbidden');
  await requireGrant(
    c.env.DB,
    actor,
    'admin_permissions:view',
    'admin_permissions:invite',
    ...JSON.parse(row.permissions),
  );
  const previous = await c.env.DB.prepare(
    'SELECT id FROM invitation_operations WHERE invitation_id=? AND id=? AND action=? AND actor_uid=?',
  )
    .bind(id, op, 'resend', actor)
    .first();
  if (previous) return c.json({ id }, 202);
  const now = Date.now(),
    expires = now + lifetime;
  const secret = await credentials(c.env, id, row.email, expires);
  const result = await c.env.DB.batch([
    c.env.DB.prepare(`UPDATE admin_invitations SET token_verifier=?,expires_at=?,revision=?,inviter_auth_time=?
      WHERE id=? AND revision=? AND accepted_at IS NULL AND revoked_at IS NULL AND ${authority}
      AND EXISTS (SELECT 1 FROM invitation_emails WHERE request_id=id AND resend_count<3
        AND lease_until<=? AND queued_at<=?)
      AND NOT EXISTS (SELECT 1 FROM invitation_operations WHERE invitation_id=? AND id=?)`).bind(
      secret.verifier,
      expires,
      op,
      c.get('authTime'),
      id,
      row.revision,
      now,
      now - 60_000,
      id,
      op,
    ),
    c.env.DB.prepare(`UPDATE invitation_emails SET encrypted_payload=?,queued_at=?,resend_count=resend_count+1,
      attempts=0,first_attempt_at=NULL,next_attempt_at=0,lease_until=0,lease_id=NULL,sent_at=NULL,provider_id=NULL,last_error=NULL
      WHERE request_id=? AND changes()=1`).bind(secret.payload, now, id),
    c.env.DB.prepare(`INSERT INTO invitation_operations(id,invitation_id,actor_uid,action,changed_at)
      SELECT ?,?,?,'resend',? WHERE changes()=1`).bind(op, id, actor, now),
  ]);
  if (result[0]!.meta.changes === 0) {
    const retry = await c.env.DB.prepare(
      `SELECT id FROM invitation_operations WHERE invitation_id=? AND id=? AND action='resend' AND actor_uid=?`,
    )
      .bind(id, op, actor)
      .first();
    if (!retry) fail(409, 'resend_unavailable');
  }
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
  await c.env.DB.batch([
    c.env.DB.prepare(`UPDATE admin_invitations SET revoked_at=unixepoch('subsec')*1000
      WHERE id=? AND accepted_at IS NULL AND revoked_at IS NULL
      AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:view')
      AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:invite')
      AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=? AND permission='admin_permissions:delete')`).bind(
      id,
      actor,
      actor,
      actor,
    ),
    c.env.DB.prepare(`INSERT INTO invitation_operations(id,invitation_id,actor_uid,action,changed_at)
      SELECT ?,?,?,'revoke',unixepoch('subsec')*1000 WHERE changes()=1`).bind(
      crypto.randomUUID(),
      id,
      actor,
    ),
  ]);
  const row = await c.env.DB.prepare('SELECT revoked_at FROM admin_invitations WHERE id=?')
    .bind(id)
    .first();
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
  const row = await c.env.DB.prepare(`SELECT * FROM admin_invitations
    WHERE id=? AND token_verifier=? AND email=? AND ${pending}`)
    .bind(id, verifier, invitationEmail(email))
    .first<Invitation>();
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
  const result = await c.env.DB.batch([
    c.env.DB.prepare(`UPDATE admin_invitations SET revision=?
      WHERE id=? AND revision=? AND token_verifier=? AND email=? AND inviter_uid<>? AND ${pending} AND ${authority}
      AND EXISTS (SELECT 1 FROM users WHERE users.id=admin_invitations.user_id
        AND (state='pending' OR firebase_uid=?))`).bind(
      revision,
      id,
      row.revision,
      verifier,
      row.email,
      uid,
      uid,
    ),
    // Bind the pending identity only when this UID has no existing account. No
    // editable contact email participates in ownership or reconciliation.
    c.env.DB.prepare(`UPDATE users SET firebase_uid=?,state='active'
      WHERE state='pending' AND id=(SELECT user_id FROM admin_invitations WHERE id=? AND revision=?)
      AND NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=?)`).bind(uid, id, revision, uid),
    c.env.DB.prepare(`INSERT INTO user_identity_audit
      (revision,source_id,target_id,firebase_uid,invitation_id,actor_uid,changed_at)
      SELECT ?,user_id,(SELECT id FROM users WHERE firebase_uid=? AND state='active'),?,?,?,unixepoch()*1000
      FROM admin_invitations WHERE id=? AND revision=?`).bind(
      revision,
      uid,
      uid,
      id,
      row.inviter_uid,
      id,
      revision,
    ),
    // Existing authenticated accounts keep their ID, profile, grants and all UID
    // ownership. Relink every invitation before retiring the unclaimed duplicate.
    c.env.DB.prepare(`UPDATE admin_invitations SET user_id=(SELECT target_id FROM user_identity_audit WHERE revision=?)
      WHERE user_id=(SELECT source_id FROM user_identity_audit WHERE revision=?)
      AND user_id<>(SELECT target_id FROM user_identity_audit WHERE revision=?)`).bind(
      revision,
      revision,
      revision,
    ),
    c.env.DB.prepare(`DELETE FROM users WHERE state='pending'
      AND id=(SELECT source_id FROM user_identity_audit WHERE revision=?)
      AND id<>(SELECT target_id FROM user_identity_audit WHERE revision=?)`).bind(
      revision,
      revision,
    ),
    c.env.DB.prepare(`UPDATE admin_invitations SET accepted_uid=?,accepted_at=unixepoch('subsec')*1000
      WHERE id=? AND revision=? AND user_id=(SELECT id FROM users WHERE firebase_uid=? AND state='active')`).bind(
      uid,
      id,
      revision,
      uid,
    ),
    c.env.DB.prepare(`INSERT INTO permission_audit(revision,actor_uid,target_uid,previous_permissions,permissions,changed_at)
      SELECT ?,?,?,(SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=?),'[]',unixepoch()*1000
      WHERE changes()=1`).bind(revision, row.inviter_uid, uid, uid),
    ...grants
      .sort((a, b) => Number(!a.endsWith(':view')) - Number(!b.endsWith(':view')))
      .map((grant) =>
        c.env.DB.prepare(`INSERT INTO user_permissions(user_uid,permission) SELECT ?,?
        WHERE EXISTS (SELECT 1 FROM admin_invitations WHERE id=? AND revision=? AND accepted_uid=?)
        ON CONFLICT DO NOTHING`).bind(uid, grant, id, revision, uid),
      ),
    c.env.DB.prepare(`UPDATE users SET permissions_revision=?,name=coalesce(name,?),email=coalesce(email,?)
      WHERE firebase_uid=? AND EXISTS (SELECT 1 FROM admin_invitations WHERE id=? AND revision=? AND accepted_uid=?)`).bind(
      revision,
      c.get('displayName'),
      row.email,
      uid,
      id,
      revision,
      uid,
    ),
    c.env.DB.prepare(`UPDATE permission_audit SET permissions=(SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=?)
      WHERE revision=?`).bind(uid, revision),
  ]);
  if (result[5]!.meta.changes === 0) fail(409, 'invitation_unavailable');
  return c.json({ accepted: true });
});
