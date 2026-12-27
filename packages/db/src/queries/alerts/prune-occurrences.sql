DELETE FROM alert_occurrences WHERE delivery_key IN (
  SELECT o.delivery_key FROM (
    SELECT id FROM alert_incidents WHERE resolved_at<=:cutoff ORDER BY resolved_at,id LIMIT 25
  ) expired CROSS JOIN alert_occurrences o ON o.incident_id=expired.id LIMIT 100
);
