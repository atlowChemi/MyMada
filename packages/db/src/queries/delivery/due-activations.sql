SELECT e.request_id FROM activation_emails e
JOIN access_requests r ON r.id=e.request_id WHERE e.sent_at IS NULL
  AND e.next_attempt_at<=:now AND e.lease_until<=:now
  AND (e.first_attempt_at IS NULL OR e.first_attempt_at>:cutoff)
  AND r.activated_at IS NULL AND r.expires_at>:now ORDER BY e.next_attempt_at,e.created_at LIMIT 10;
