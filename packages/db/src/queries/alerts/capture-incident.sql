INSERT INTO alert_incidents
  (id,environment,target_key,channel,event,job_id,installation_id,first_at,last_at,notify_at)
SELECT :id,:environment,:target_key,:channel,:event,:job_id::nullable(text),:installation_id::nullable(text),:now,:now,:now
WHERE (:require_change=0 OR changes()=1)
  AND NOT EXISTS (SELECT 1 FROM alert_occurrences WHERE delivery_key=:delivery_key)
ON CONFLICT(environment,target_key) WHERE state='open' DO UPDATE SET
  first_at=min(first_at,excluded.first_at),last_at=max(last_at,excluded.last_at),occurrences=occurrences+1
RETURNING occurrences;
