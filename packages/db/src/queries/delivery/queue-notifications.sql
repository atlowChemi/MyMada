INSERT INTO activation_notifications(request_id,installation_id)
SELECT :id,installation_id FROM user_devices WHERE app='mymada' AND user_uid=(
  SELECT installation_uid FROM access_requests WHERE id=:id)
AND EXISTS (SELECT 1 FROM activation_emails WHERE request_id=:id AND lease_id=:lease AND sent_at IS NOT NULL)
ON CONFLICT DO NOTHING RETURNING installation_id;
