DELETE FROM alert_fanout WHERE id IN (
  SELECT id FROM alert_fanout WHERE finished_at<=:cutoff ORDER BY finished_at,id LIMIT 25
);
