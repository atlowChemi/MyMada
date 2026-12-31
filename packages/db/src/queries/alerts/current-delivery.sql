SELECT id FROM alert_deliveries
WHERE id=:id AND lease=:lease AND due_at>:now
  AND (kind<>'report' OR NOT EXISTS (SELECT 1 FROM alert_reports
    WHERE id=event_id AND end_at<=:now-172800000))
  AND (kind<>'outage' OR EXISTS (SELECT 1 FROM alert_channel_health h
    WHERE h.channel=CASE alert_deliveries.channel WHEN 'email' THEN 'fcm' ELSE 'email' END
      AND h.outage_id=event_id AND h.notice_at>:now-82800000))
  AND (kind<>'incident' OR EXISTS (SELECT 1 FROM alert_incidents WHERE id=event_id AND state='open')
    OR EXISTS (SELECT 1 FROM alert_fanout f CROSS JOIN json_each(f.members) m
      CROSS JOIN alert_incidents i ON i.id=m.value WHERE f.id=event_id AND i.state='open'));
