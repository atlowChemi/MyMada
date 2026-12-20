INSERT INTO invitation_operations(id,invitation_id,actor_uid,action,changed_at)
SELECT :op,:id,:actor,'revoke',unixepoch('subsec')*1000 WHERE changes()=1;
