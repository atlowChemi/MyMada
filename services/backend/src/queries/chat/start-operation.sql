INSERT INTO chat_operations(id,actor_uid,input_hash,result,created_at)
VALUES (:id,:uid,:hash,CASE
  WHEN NOT EXISTS (SELECT 1 FROM user_permissions JOIN users ON users.firebase_uid=user_uid AND users.state='active'
    WHERE user_uid=:uid AND permission=:permission) THEN 'forbidden'
  WHEN (SELECT count(*) FROM chat_operations WHERE actor_uid=:uid AND created_at>:cutoff)>=30 THEN 'rate_limited'
  WHEN :kind IN ('reply','delete','seen') AND NOT EXISTS (
    SELECT 1 FROM chat_rooms WHERE id=:room AND claimed_at IS NULL) THEN 'room_not_found'
  WHEN :kind='claim' AND (EXISTS (SELECT 1 FROM chat_claims WHERE owner_uid=:uid OR legacy_hash=:legacy::nullable(text))
    OR NOT EXISTS (SELECT 1 FROM chat_rooms WHERE legacy_hash=:legacy::nullable(text) AND claimed_at IS NULL AND owner_uid IS NULL))
    THEN 'claim_unavailable'
  ELSE 'pending' END,:now) ON CONFLICT DO NOTHING;
