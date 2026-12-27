DELETE FROM alert_incidents WHERE id IN (
  SELECT id FROM alert_incidents WHERE resolved_at<=:cutoff ORDER BY resolved_at,id LIMIT 25
) AND NOT EXISTS (SELECT 1 FROM alert_occurrences WHERE incident_id=alert_incidents.id);
