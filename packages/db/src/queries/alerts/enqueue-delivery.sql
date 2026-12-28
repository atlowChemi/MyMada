INSERT INTO alert_deliveries(id,kind,event_id,channel,destination_key,user_uid,installation_id,created_at,due_at)
SELECT :id,:kind,:event,:channel,:key,:uid,:installation::nullable(text),:now,:now
WHERE :kind<>'incident' OR EXISTS (SELECT 1 FROM alert_incidents WHERE id=:event AND state='open')
ON CONFLICT(kind,event_id,channel,destination_key) DO NOTHING;
