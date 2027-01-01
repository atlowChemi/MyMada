SELECT command_id,actor_uid,version,closed_at,action,reason
FROM alert_closures WHERE incident_id=:id LIMIT 1;
