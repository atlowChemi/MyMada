UPDATE access_requests SET status=:decision, reviewed_at=:now, reviewed_by=:uid,
  decision_reason=:reason, issued_at=:issued, expires_at=:expires
WHERE id=:id AND status='pending' AND EXISTS (
  SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
  WHERE user_uid=:uid AND permission='codes:approve'
) RETURNING id;
