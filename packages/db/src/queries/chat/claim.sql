INSERT INTO chat_claims(owner_uid,legacy_hash,claimed_at)
SELECT :uid,:legacy,:now WHERE EXISTS (
  SELECT 1 FROM chat_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
