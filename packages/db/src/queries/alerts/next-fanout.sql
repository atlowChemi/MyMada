SELECT id,after_uid,after_installation,due_at,failed_channel,
  CASE WHEN report_end IS NOT NULL THEN report_end>:now-172800000
  WHEN failed_channel IS NULL THEN
    EXISTS (SELECT 1 FROM json_each(members) m CROSS JOIN alert_incidents i
      ON i.id=m.value WHERE i.state='open')
  ELSE EXISTS (SELECT 1 FROM alert_channel_health
    WHERE channel=failed_channel AND outage_id=alert_fanout.id AND notice_at>:now-82800000)
  END AS active
FROM alert_fanout WHERE due_at<=:now ORDER BY due_at,id LIMIT 1;
