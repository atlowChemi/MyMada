INSERT INTO admin_invitations
  (id,email,inviter_uid,inviter_auth_time,permissions,token_verifier,created_at,expires_at,revision)
SELECT :id,:email,:actor,:authTime,:permissions,:verifier,:now,:expires,:id
WHERE NOT EXISTS (SELECT 1 FROM json_each(:required) g WHERE NOT EXISTS
  (SELECT 1 FROM user_permissions WHERE user_uid=:actor AND permission=g.value))
ON CONFLICT DO NOTHING RETURNING id;
