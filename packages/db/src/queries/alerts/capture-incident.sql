INSERT INTO alert_incidents
  (id,environment,target_key,channel,event,job_id,installation_id,first_at,last_at,notify_at)
SELECT :id,:environment,:target_key,:channel,:event,:job_id::nullable(text),:installation_id::nullable(text),:now,:now,:now
WHERE (:require_change=0 OR changes()=1)
  AND NOT EXISTS (SELECT 1 FROM alert_occurrences WHERE delivery_key=:delivery_key)
  AND (:require_due_email=0 OR
    (:event='activation' AND EXISTS (
      SELECT 1 FROM activation_emails e JOIN access_requests r ON r.id=e.request_id
      WHERE e.request_id=:job_id::nullable(text) AND e.sent_at IS NULL AND e.lease_until<=:now
        AND e.next_attempt_at<=:now AND (e.first_attempt_at IS NULL OR e.first_attempt_at>:now-82800000)
        AND r.status='approved' AND r.activated_at IS NULL AND r.expires_at>:now
    )) OR
    (:event='invitation' AND EXISTS (
      SELECT 1 FROM invitation_emails e JOIN admin_invitations i ON i.id=e.request_id
      WHERE e.request_id=:job_id::nullable(text) AND e.sent_at IS NULL AND e.lease_until<=:now
        AND e.next_attempt_at<=:now AND (e.first_attempt_at IS NULL OR e.first_attempt_at>:now-82800000)
        AND i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at>:now
    )))
ON CONFLICT(environment,target_key) WHERE state='open' DO UPDATE SET
  first_at=min(first_at,excluded.first_at),last_at=max(last_at,excluded.last_at),occurrences=occurrences+1
RETURNING occurrences;
