UPDATE alert_incidents SET notify_at=NULL WHERE id IN (
  SELECT m.value FROM alert_fanout f CROSS JOIN json_each(f.members) m WHERE f.id=:id
);
