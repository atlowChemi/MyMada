INSERT INTO user_permissions(user_uid,permission) SELECT :uid,:grant
WHERE EXISTS (SELECT 1 FROM admin_invitations WHERE id=:id AND revision=:revision AND accepted_uid=:uid)
ON CONFLICT DO NOTHING;
