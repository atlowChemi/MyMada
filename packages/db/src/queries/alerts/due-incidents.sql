SELECT id,channel,event,notify_at FROM alert_incidents
WHERE notify_at<=:now AND state='open' ORDER BY notify_at,id LIMIT 25;
