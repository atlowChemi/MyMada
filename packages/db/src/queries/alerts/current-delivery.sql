SELECT id FROM alert_deliveries
WHERE id=:id AND lease=:lease AND due_at>:now
  AND (kind<>'incident' OR EXISTS (SELECT 1 FROM alert_incidents WHERE id=event_id AND state='open'));
