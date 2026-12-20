SELECT id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at, installation_uid
FROM access_requests WHERE id=:id;
