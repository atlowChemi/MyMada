SELECT id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at
FROM access_requests WHERE installation_uid=:uid AND id>:after ORDER BY id LIMIT 51;
