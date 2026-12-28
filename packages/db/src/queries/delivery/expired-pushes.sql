-- Bound the candidate scan even while the normal queue is unavailable.
SELECT n.request_id,n.installation_id,n.lease_id,n.attempts,n.last_error,
  CASE WHEN n.lease_until=0 AND n.outcome='retryable_failure' AND r.activated_at IS NULL
    AND EXISTS (SELECT 1 FROM user_devices d WHERE d.installation_id=n.installation_id
      AND d.app='mymada' AND d.user_uid=r.installation_uid)
    THEN 1 ELSE 0 END AS actionable
FROM (
  SELECT * FROM activation_notifications INDEXED BY activation_notifications_due
  WHERE completed_at IS NULL AND attempts<10 AND next_attempt_at<=:now
  ORDER BY next_attempt_at LIMIT 100
) n CROSS JOIN access_requests r ON r.id=n.request_id
WHERE n.lease_until<=:now AND (r.activated_at IS NOT NULL OR r.expires_at<=:now)
LIMIT 10;
