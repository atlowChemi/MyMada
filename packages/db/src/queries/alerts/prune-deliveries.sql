DELETE FROM alert_deliveries WHERE id IN (
  SELECT id FROM alert_deliveries WHERE finished_at<=:cutoff ORDER BY finished_at,id LIMIT 50
);
