SELECT id,channel,event,first_at,last_at,occurrences,state,resolved_at FROM alert_incidents
WHERE resolved_at IS NOT NULL AND (resolved_at,id)<(:before,:id)
ORDER BY resolved_at DESC,id DESC LIMIT 26;
