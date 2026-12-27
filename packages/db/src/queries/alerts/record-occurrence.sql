INSERT INTO alert_occurrences(delivery_key,incident_id,source,reason,occurred_at,attempts)
SELECT :delivery_key,id,:source,:reason,:now,:attempts::nullable(integer)
FROM alert_incidents WHERE environment=:environment AND target_key=:target_key AND state='open'
  AND changes()=1
ON CONFLICT(delivery_key) DO NOTHING;
