-- Limit each queue independently so an email backlog cannot starve pushes.
-- Drive the invitation join from the retry index, not all unexpired invitations.
WITH invitations AS (
  SELECT e.request_id FROM invitation_emails e
  CROSS JOIN admin_invitations i ON i.id=e.request_id WHERE e.sent_at IS NULL
    AND e.last_error IS NOT 'retry_window_elapsed'
    AND e.next_attempt_at<=:now AND e.lease_until<=:now
    AND (e.first_attempt_at IS NULL OR e.first_attempt_at>:cutoff)
    AND i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at>:now
  ORDER BY e.next_attempt_at,e.created_at LIMIT 100
), activations AS (
  SELECT e.request_id FROM activation_emails e
  JOIN access_requests r ON r.id=e.request_id WHERE e.sent_at IS NULL
    AND e.last_error IS NOT 'retry_window_elapsed'
    AND e.next_attempt_at<=:now AND e.lease_until<=:now
    AND (e.first_attempt_at IS NULL OR e.first_attempt_at>:cutoff)
    AND r.activated_at IS NULL AND r.expires_at>:now
  ORDER BY e.next_attempt_at,e.created_at LIMIT 100
), pushes AS (
  SELECT n.request_id,n.installation_id FROM activation_notifications n
  JOIN access_requests r ON r.id=n.request_id
  WHERE n.completed_at IS NULL AND n.attempts<10 AND n.next_attempt_at<=:now AND n.lease_until<=:now
    AND r.activated_at IS NULL AND r.expires_at>:now
  ORDER BY n.next_attempt_at LIMIT 100
)
SELECT 'invitation' AS event,request_id,NULL AS installation_id FROM invitations
UNION ALL
SELECT 'activation',request_id,NULL FROM activations
UNION ALL
SELECT 'activation_approved',request_id,installation_id FROM pushes;
