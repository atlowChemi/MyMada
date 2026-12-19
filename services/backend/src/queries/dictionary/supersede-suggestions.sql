UPDATE dictionary_suggestions SET status='rejected',decided_by=:uid,decided_at=:now,
  resolution_revision_id=:id,reason='superseded'
WHERE status='pending' AND id<>:suggestion_id
  AND term_id=(SELECT term_id FROM dictionary_revisions WHERE id=:id) AND EXISTS (
    SELECT 1 FROM dictionary_operations WHERE id=:id AND actor_uid=:uid AND input_hash=:hash AND result='pending'
  );
