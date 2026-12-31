INSERT INTO alert_deliveries(id,kind,event_id,channel,destination_key,user_uid,installation_id,created_at,due_at)
SELECT j.value->>'id',CASE WHEN f.report_end IS NOT NULL THEN 'report'
  WHEN f.failed_channel IS NULL THEN 'incident' ELSE 'outage' END,
  f.id,j.value->>'channel',j.value->>'key',
  j.value->>'uid',j.value->>'installation',:now,:now
FROM alert_fanout f CROSS JOIN json_each(:targets) j
WHERE f.id=:id AND f.after_uid=:uid AND f.after_installation=:installation AND f.due_at=:due
  AND (f.failed_channel IS NULL OR f.failed_channel<>(j.value->>'channel'))
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=(j.value->>'uid') AND permission='alert:view')
ON CONFLICT(kind,event_id,channel,destination_key) DO NOTHING;
