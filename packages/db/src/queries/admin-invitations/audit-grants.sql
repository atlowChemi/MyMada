INSERT INTO permission_audit(revision,actor_uid,target_uid,previous_permissions,permissions,changed_at)
SELECT :revision,:actor,:uid,(SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=:uid),'[]',unixepoch()*1000
WHERE changes()=1;
