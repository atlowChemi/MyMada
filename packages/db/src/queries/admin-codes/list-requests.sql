SELECT id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at,
  CASE WHEN activated_at IS NOT NULL THEN 'activated'
    WHEN status='approved' AND expires_at<=:at THEN 'expired' ELSE status END AS state
FROM access_requests WHERE (:filter='all' OR state=:filter)
  AND (:after::nullable(text) IS NULL OR (coalesce(created_at,0),id)<(:time,:after::nullable(text)))
  AND EXISTS (SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='codes:view')
ORDER BY coalesce(created_at,0) DESC, id DESC LIMIT 51;
