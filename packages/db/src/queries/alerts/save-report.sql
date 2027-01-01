INSERT INTO alert_reports(end_at,id,severity,body)
SELECT :end,:id,:severity,:body
WHERE :end<=:now::integer AND NOT EXISTS (SELECT 1 FROM alert_reports WHERE end_at>=:end)
ON CONFLICT(end_at) DO NOTHING;
