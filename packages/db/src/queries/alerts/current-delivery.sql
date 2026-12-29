SELECT id FROM alert_deliveries
WHERE id=:id AND lease=:lease AND due_at>:now
  AND (kind<>'incident' OR EXISTS (SELECT 1 FROM alert_incidents WHERE id=event_id AND state='open')
    OR EXISTS (SELECT 1 FROM alert_fanout f CROSS JOIN json_each(f.members) m
      CROSS JOIN alert_incidents i ON i.id=m.value WHERE f.id=event_id AND i.state='open'));
