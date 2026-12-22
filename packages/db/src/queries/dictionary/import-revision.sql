-- A colliding term without this immutable import receipt is never overwritten.
-- NULL deliberately fails the existing NOT NULL constraint, rolling back the batch.
INSERT INTO dictionary_revisions(id,term_id,name,definition,approved_by,published_at,suggestion_id)
VALUES (
  :revision_id,
  :term_id,
  CASE WHEN
    (:approved_by::nullable(text) IS NULL OR (
      EXISTS (SELECT 1 FROM user_permissions JOIN users ON firebase_uid=user_uid AND state='active'
        WHERE user_uid=:approved_by::nullable(text) AND permission='dictionary:view')
      AND EXISTS (SELECT 1 FROM user_permissions JOIN users ON firebase_uid=user_uid AND state='active'
        WHERE user_uid=:approved_by::nullable(text) AND permission='dictionary:approve')
    ))
    AND (
      NOT EXISTS (SELECT 1 FROM dictionary_terms WHERE id=:term_id)
      OR EXISTS (SELECT 1 FROM dictionary_revisions WHERE id=:revision_id)
      OR (:base_revision_id::nullable(text) IS NOT NULL AND EXISTS (
        SELECT 1 FROM dictionary_terms WHERE id=:term_id AND retired_operation_id IS NULL AND current_revision_id=:base_revision_id::nullable(text)
      ))
    )
    THEN :name ELSE NULL END,
  :definition,:approved_by::nullable(text),:published_at,NULL
)
ON CONFLICT(id) DO UPDATE SET name=excluded.name
WHERE dictionary_revisions.term_id<>excluded.term_id
  OR dictionary_revisions.name<>excluded.name
  OR dictionary_revisions.definition<>excluded.definition
  OR dictionary_revisions.approved_by IS NOT excluded.approved_by
  OR dictionary_revisions.suggestion_id IS NOT NULL;
