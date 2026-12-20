INSERT INTO invitation_operations(id,invitation_id,actor_uid,action,changed_at)
SELECT :op,:id,:actor,:action,:now WHERE changes()=1;
