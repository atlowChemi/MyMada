SELECT id,after_uid,after_installation,due_at,
  EXISTS (SELECT 1 FROM json_each(members) m CROSS JOIN alert_incidents i
    ON i.id=m.value WHERE i.state='open') AS active
FROM alert_fanout WHERE due_at<=:now ORDER BY due_at,id LIMIT 1;
