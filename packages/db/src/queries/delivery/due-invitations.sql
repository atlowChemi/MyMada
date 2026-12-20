SELECT e.request_id FROM invitation_emails e
JOIN admin_invitations i ON i.id=e.request_id WHERE e.sent_at IS NULL
  AND e.next_attempt_at<=:now AND e.lease_until<=:now
  AND (e.first_attempt_at IS NULL OR e.first_attempt_at>:cutoff)
  AND i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at>:now
ORDER BY e.next_attempt_at,e.created_at LIMIT 10;
