alter table dictionary_terms add column retired_operation_id TEXT REFERENCES dictionary_operations(id);
create index dictionary_public ON dictionary_terms(id) WHERE retired_operation_id IS NULL;
CREATE INDEX dictionary_retired ON dictionary_terms(id) WHERE retired_operation_id IS NOT NULL;
CREATE UNIQUE INDEX dictionary_retirement ON dictionary_terms(retired_operation_id) WHERE retired_operation_id IS NOT NULL;
CREATE TRIGGER dictionary_retire AFTER UPDATE OF retired_operation_id ON dictionary_terms
WHEN NEW.retired_operation_id IS NOT NULL BEGIN
  UPDATE dictionary_suggestions SET status='rejected',reason='rejected',
    (decided_by,decided_at)=(SELECT actor_uid,created_at FROM dictionary_operations WHERE id=NEW.retired_operation_id)
    WHERE term_id=NEW.id AND status='pending';
END;
