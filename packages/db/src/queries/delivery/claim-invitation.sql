UPDATE invitation_emails SET lease_id=:lease, lease_until=:until, attempts=attempts+1,
  first_attempt_at=coalesce(first_attempt_at,:now)
WHERE request_id=:id AND sent_at IS NULL AND next_attempt_at<=:now AND lease_until<=:now
  AND (first_attempt_at IS NULL OR first_attempt_at>:cutoff)
  AND EXISTS (SELECT 1 FROM admin_invitations WHERE id=:id AND accepted_at IS NULL
    AND revoked_at IS NULL AND expires_at>unixepoch('subsec')*1000)
RETURNING encrypted_payload,resend_count,attempts,first_attempt_at;
