SELECT n.request_id,n.installation_id FROM activation_notifications n JOIN access_requests r ON r.id=n.request_id
WHERE n.completed_at IS NULL AND n.attempts<10 AND n.next_attempt_at<=:now AND n.lease_until<=:now
  AND r.activated_at IS NULL AND r.expires_at>:now ORDER BY n.next_attempt_at LIMIT 10;
