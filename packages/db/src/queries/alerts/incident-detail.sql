SELECT id,channel,event,first_at,last_at,occurrences,state,resolved_at
FROM alert_incidents WHERE id=:id LIMIT 1;
