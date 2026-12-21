SELECT revision,
  EXISTS (SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='codes:view') AS can_view,
  EXISTS (SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission='codes:approve') AS can_approve,
  (SELECT MIN(expires_at) FROM access_requests INDEXED BY access_requests_next_expiry
    WHERE status='approved' AND activated_at IS NULL AND expires_at>:at) AS next_expiry
FROM admin_request_generation WHERE id=1;
