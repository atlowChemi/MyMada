INSERT INTO user_identity_audit
  (revision,source_id,target_id,firebase_uid,invitation_id,actor_uid,changed_at)
SELECT :revision,user_id,(SELECT id FROM users WHERE firebase_uid=:uid AND state='active'),:uid,:id,inviter_uid,unixepoch()*1000
FROM admin_invitations WHERE id=:id AND revision=:revision;
