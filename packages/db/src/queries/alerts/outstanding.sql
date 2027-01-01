SELECT count(*) AS total FROM alert_incidents INDEXED BY alert_open
WHERE state='open' AND last_at>=0;
