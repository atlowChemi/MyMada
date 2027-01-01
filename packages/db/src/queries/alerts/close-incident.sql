INSERT INTO alert_closures(incident_id,command_id,actor_uid,version,closed_at,action,reason)
SELECT id,:command,:actor,occurrences,:now,:action,:reason
FROM alert_incidents WHERE id=:id AND state='open' AND occurrences=:version
  AND EXISTS (SELECT 1 FROM users WHERE firebase_uid=:actor AND state='active')
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=:actor AND permission='alert:view')
  AND EXISTS (SELECT 1 FROM user_permissions WHERE user_uid=:actor AND permission='alert:resolve')
ON CONFLICT DO NOTHING;
