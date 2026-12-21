SELECT r.user_uid,r.auth_time,
  EXISTS (SELECT 1 FROM access_requests WHERE installation_uid=r.user_uid AND activated_at IS NOT NULL) AS activated
FROM installation_recovery r
JOIN users u ON u.firebase_uid=r.user_uid AND u.state='active'
WHERE r.verifier=:verifier AND r.expires_at>:now
AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=r.user_uid AND permission NOT IN ('chat:view','dispatch:read')
);
