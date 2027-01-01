SELECT id,end_at,severity FROM alert_reports WHERE end_at<:before
ORDER BY end_at DESC LIMIT :size::integer;
