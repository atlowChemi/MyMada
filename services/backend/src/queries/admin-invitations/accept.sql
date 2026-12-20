UPDATE admin_invitations SET accepted_uid=:uid,accepted_at=unixepoch('subsec')*1000
WHERE id=:id AND revision=:revision AND user_id=(SELECT id FROM users WHERE firebase_uid=:uid AND state='active')
RETURNING id;
