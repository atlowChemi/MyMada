INSERT INTO installation_recovery(user_uid,installation_id,verifier,auth_time,expires_at)
SELECT :uid,:installation,:verifier,:authTime,:expires
WHERE NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=:uid AND permission NOT IN ('chat:view','dispatch:read')
)
ON CONFLICT(user_uid,installation_id) DO UPDATE SET
  verifier=excluded.verifier, auth_time=excluded.auth_time, expires_at=excluded.expires_at
RETURNING user_uid;
