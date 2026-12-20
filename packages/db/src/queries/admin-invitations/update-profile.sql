UPDATE users SET permissions_revision=:revision,name=coalesce(name,:name::nullable(text)),email=coalesce(email,:email)
WHERE firebase_uid=:uid AND EXISTS (SELECT 1 FROM admin_invitations WHERE id=:id AND revision=:revision AND accepted_uid=:uid);
