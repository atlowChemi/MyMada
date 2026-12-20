UPDATE admin_invitations SET revoked_at=unixepoch('subsec')*1000
WHERE id=:id AND accepted_at IS NULL AND revoked_at IS NULL
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=:actor AND permission='admin_permissions:view')
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=:actor AND permission='admin_permissions:invite')
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=:actor AND permission='admin_permissions:delete');
