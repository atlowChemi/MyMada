SELECT id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at,
  reviewed_by, (SELECT name FROM users WHERE firebase_uid=access_requests.reviewed_by) AS reviewer_name,
  legacy_key, EXISTS (SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='codes:approve') AS canApprove
FROM access_requests WHERE id=:id AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='codes:view'
);
