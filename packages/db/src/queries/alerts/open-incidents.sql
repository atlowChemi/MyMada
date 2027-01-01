SELECT id,channel,event,first_at,last_at,occurrences,state,resolved_at FROM alert_incidents
WHERE state='open' AND (last_at,id)<(:before,:id)
ORDER BY last_at DESC,id DESC LIMIT 26;
