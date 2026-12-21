-- All: one row per active admin or pending user's latest invitation.
-- History: one row per linked invitation. Immutable keys bound live pagination.
WITH entries AS (
  SELECT u.id||':'||CASE WHEN :filter IN ('all','users') THEN '' ELSE coalesce(i.id,'') END AS key,
    u.id AS user_id, u.state AS user_state,
    CASE WHEN i.id IS NULL THEN 'user' ELSE 'invitation' END AS kind,
    CASE WHEN i.revoked_at IS NOT NULL THEN 'revoked'
      WHEN i.accepted_at IS NOT NULL THEN 'accepted' WHEN i.expires_at<=:at THEN 'expired' ELSE 'pending' END AS invitation_state,
    CASE WHEN i.id IS NULL THEN
      json_object('id',u.id,'uid',u.firebase_uid,'name',u.name,'email',u.email,'revision',u.permissions_revision,
        'permissions',json(u.directory_permissions))
    ELSE json_object('id',i.id,'email',i.email,'inviter_uid',i.inviter_uid,'permissions',json(i.permissions),
      'expires_at',i.expires_at,'sent_at',e.sent_at,'last_error',e.last_error,'resend_count',e.resend_count) END AS payload
  FROM users u LEFT JOIN admin_invitations i ON i.user_id=u.id AND
    (:filter NOT IN ('all','users') OR (u.state='pending' AND :filter='all' AND
      i.id=(SELECT id FROM admin_invitations WHERE user_id=u.id ORDER BY created_at DESC,id DESC LIMIT 1)))
  LEFT JOIN invitation_emails e ON e.request_id=i.id
  WHERE u.id IN (
    SELECT id FROM users WHERE :filter IN ('all','users') AND (directory_permissions IS NOT NULL OR state='pending')
    UNION ALL
    SELECT user_id FROM admin_invitations WHERE :filter NOT IN ('all','users')
  ) AND (
    (:filter='all' AND u.state='pending' AND i.id IS NOT NULL)
    OR (:filter IN ('all','users') AND u.state='active' AND u.directory_permissions IS NOT NULL)
    OR (:filter NOT IN ('all','users') AND i.id IS NOT NULL AND invitation_state=:filter)
  )
)
SELECT * FROM entries WHERE key>:after AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:actor AND permission='admin_permissions:view'
) ORDER BY key LIMIT 51;
