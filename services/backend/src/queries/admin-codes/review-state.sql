SELECT id, name, email, reason, status, created_at, reviewed_at, decision_reason, expires_at, activated_at,
  reviewed_by, (SELECT name FROM users WHERE firebase_uid=access_requests.reviewed_by) AS reviewer_name
FROM access_requests WHERE id=:id;
