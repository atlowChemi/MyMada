UPDATE alert_deliveries SET lease=:lease,due_at=:until,attempts=attempts+1
WHERE id IN (
  SELECT id FROM alert_deliveries WHERE channel=:channel AND due_at<=:now
  ORDER BY due_at,id LIMIT 2
)
RETURNING id,kind,event_id,user_uid,installation_id,destination_key,attempts,created_at;
