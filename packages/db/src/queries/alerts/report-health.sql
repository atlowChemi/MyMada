SELECT channel,accepted_at,report_at,failed_at,failure,outage_id
FROM alert_channel_health WHERE channel IN ('email','fcm');
