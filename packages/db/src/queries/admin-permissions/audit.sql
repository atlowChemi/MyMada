INSERT INTO permission_audit(revision, actor_uid, target_uid, previous_permissions, permissions, changed_at)
SELECT :revision,:actor,:target,:previous,:permissions,unixepoch()*1000 WHERE EXISTS
  (SELECT 1 FROM users WHERE firebase_uid=:target AND permissions_revision=:revision);
