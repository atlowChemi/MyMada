-- No row means incomplete coverage. Only a fully observed quiet period yields zeroes.
SELECT coalesce(p.email,0) AS email,coalesce(p.email_retries,0) AS email_retries,
  CASE WHEN c.cleanup_at<=:start THEN coalesce(p.stale_removed,0) END AS stale_removed,
  coalesce(p.fcm,0) AS fcm,coalesce(p.fcm_retries,0) AS fcm_retries,
  coalesce(p.email_failures,0) AS email_failures,coalesce(p.fcm_failures,0) AS fcm_failures,
  coalesce(p.other_failures,0) AS other_failures,coalesce(p.dlq,0) AS dlq,
  coalesce(p.resolved,0) AS resolved,coalesce(p.dismissed,0) AS dismissed
FROM alert_report_clock c LEFT JOIN alert_periods p ON p.start_at=:start
WHERE c.id=1 AND c.started_at<=:start AND :start%172800000=0 AND :start+172800000<=:now
LIMIT 1;
