SELECT source,reason,occurred_at,attempts FROM alert_occurrences
WHERE incident_id=:id ORDER BY occurred_at DESC,delivery_key DESC LIMIT 1;
