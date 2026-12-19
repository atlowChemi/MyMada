UPDATE dictionary_suggestions SET status=:status,decided_by=:uid,decided_at=:now,
  resolution_revision_id=:revision_id,reason=:reason
WHERE id=:suggestion_id AND EXISTS (
  SELECT 1 FROM dictionary_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
);
