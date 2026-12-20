SELECT id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at
FROM access_requests WHERE installation_uid=:uid AND (status='pending' OR
  (status='approved' AND (activated_at IS NOT NULL OR expires_at>:now)))
LIMIT 1;
