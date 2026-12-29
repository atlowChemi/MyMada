INSERT INTO alert_deliveries(id,kind,event_id,channel,destination_key,user_uid,installation_id,created_at,due_at)
SELECT j.value->>'id','incident',f.id,j.value->>'channel',j.value->>'key',
  j.value->>'uid',j.value->>'installation',:now,:now
FROM alert_fanout f CROSS JOIN json_each(:targets) j
WHERE f.id=:id AND f.after_uid=:uid AND f.after_installation=:installation AND f.due_at=:due
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=(j.value->>'uid') AND permission='alert:view')
ON CONFLICT(kind,event_id,channel,destination_key) DO NOTHING;
