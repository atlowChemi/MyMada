WITH state AS (
  SELECT :done=1 AND :active=1 AND NOT EXISTS (
    SELECT 1 FROM alert_deliveries WHERE kind IN ('incident','outage','report') AND event_id=:id
  ) AS empty
)
UPDATE alert_fanout SET after_uid=:next_uid,after_installation=:next_installation,
  no_recipients=empty,
  due_at=CASE WHEN empty THEN :retry WHEN :done=0 THEN :now END,
  finished_at=CASE WHEN :done=1 AND NOT empty THEN :now END
FROM state WHERE id=:id AND after_uid=:uid AND after_installation=:installation AND due_at=:due;
