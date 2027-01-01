SELECT (SELECT end_at FROM alert_reports ORDER BY end_at DESC LIMIT 1) AS previous
WHERE NOT EXISTS (SELECT 1 FROM alert_reports WHERE end_at>=:end)
  AND NOT EXISTS (SELECT 1 FROM alert_report_clock WHERE id=1 AND started_at>=:end)
LIMIT 1;
