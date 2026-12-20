UPDATE review_notifications SET lease_id=:lease,next_attempt_at=:until,attempts=attempts+1
WHERE id=(SELECT id FROM review_notifications WHERE event=:event AND next_attempt_at<=:now
  ORDER BY next_attempt_at,id LIMIT 1)
RETURNING id,attempts,owner_uid,installation_id;
