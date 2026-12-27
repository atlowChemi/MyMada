CREATE TABLE dictionary_terms (
  id TEXT PRIMARY KEY NOT NULL CHECK(length(id) BETWEEN 1 AND 200),
  name TEXT NOT NULL CHECK(length(trim(name)) BETWEEN 1 AND 200),
  definition TEXT NOT NULL CHECK(length(trim(definition)) BETWEEN 1 AND 4000),
  current_revision_id TEXT NOT NULL REFERENCES dictionary_revisions(id),
  retired_operation_id TEXT REFERENCES dictionary_operations(id)
) STRICT;

CREATE TABLE dictionary_revisions (
  id TEXT PRIMARY KEY NOT NULL,
  term_id TEXT NOT NULL REFERENCES dictionary_terms(id) DEFERRABLE INITIALLY DEFERRED,
  name TEXT NOT NULL CHECK(length(trim(name)) BETWEEN 1 AND 200),
  definition TEXT NOT NULL CHECK(length(trim(definition)) BETWEEN 1 AND 4000),
  approved_by TEXT REFERENCES users(firebase_uid),
  published_at INTEGER NOT NULL CHECK(published_at>=0),
  suggestion_id TEXT REFERENCES dictionary_suggestions(id),
  CHECK(suggestion_id IS NULL OR approved_by IS NOT NULL)
) STRICT;

CREATE TABLE dictionary_suggestions (
  id TEXT PRIMARY KEY NOT NULL,
  owner_id TEXT NOT NULL REFERENCES users(firebase_uid),
  term_id TEXT REFERENCES dictionary_terms(id),
  name TEXT NOT NULL CHECK(length(trim(name)) BETWEEN 1 AND 200),
  definition TEXT NOT NULL CHECK(length(trim(definition)) BETWEEN 1 AND 4000),
  version TEXT NOT NULL,
  updated_at INTEGER NOT NULL CHECK(updated_at>=0),
  status TEXT NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','approved','rejected')),
  decided_by TEXT REFERENCES users(firebase_uid),
  decided_at INTEGER,
  resolution_revision_id TEXT REFERENCES dictionary_revisions(id),
  reason TEXT CHECK(reason IN ('approved','rejected','superseded')),
  CHECK(
    (status='pending' AND decided_by IS NULL AND decided_at IS NULL AND resolution_revision_id IS NULL AND reason IS NULL)
    OR (status='approved' AND decided_by IS NOT NULL AND decided_at IS NOT NULL AND resolution_revision_id IS NOT NULL AND reason='approved')
    OR (status='rejected' AND decided_by IS NOT NULL AND decided_at IS NOT NULL AND
      ((reason='rejected' AND resolution_revision_id IS NULL) OR (reason='superseded' AND resolution_revision_id IS NOT NULL)))
  )
) STRICT;

CREATE UNIQUE INDEX dictionary_one_pending ON dictionary_suggestions(owner_id,term_id)
WHERE status='pending' AND term_id IS NOT NULL;

CREATE INDEX dictionary_pending ON dictionary_suggestions(status,id);

CREATE INDEX dictionary_suggestions_owner ON dictionary_suggestions(owner_id,status,id);
CREATE INDEX dictionary_suggestions_term ON dictionary_suggestions(term_id,status);
CREATE INDEX dictionary_suggestions_decider ON dictionary_suggestions(decided_by) WHERE decided_by IS NOT NULL;
CREATE INDEX dictionary_suggestions_resolution ON dictionary_suggestions(resolution_revision_id) WHERE resolution_revision_id IS NOT NULL;

CREATE INDEX dictionary_terms_revision ON dictionary_terms(current_revision_id);
CREATE INDEX dictionary_public ON dictionary_terms(id) WHERE retired_operation_id IS NULL;
CREATE INDEX dictionary_retired ON dictionary_terms(id) WHERE retired_operation_id IS NOT NULL;
CREATE INDEX dictionary_directory ON dictionary_terms(name COLLATE NOCASE,id) WHERE retired_operation_id IS NULL;
CREATE INDEX dictionary_directory_retired ON dictionary_terms(name COLLATE NOCASE,id) WHERE retired_operation_id IS NOT NULL;
CREATE INDEX dictionary_directory_creations ON dictionary_suggestions(name COLLATE NOCASE,id) WHERE status='pending' AND term_id IS NULL;
CREATE UNIQUE INDEX dictionary_retirement ON dictionary_terms(retired_operation_id) WHERE retired_operation_id IS NOT NULL;
CREATE INDEX dictionary_term_history ON dictionary_revisions(term_id,published_at,id);
CREATE INDEX dictionary_revisions_approver ON dictionary_revisions(approved_by) WHERE approved_by IS NOT NULL;
CREATE INDEX dictionary_revisions_suggestion ON dictionary_revisions(suggestion_id) WHERE suggestion_id IS NOT NULL;

CREATE TRIGGER dictionary_revision_no_update BEFORE UPDATE ON dictionary_revisions
BEGIN SELECT RAISE(ABORT,'immutable_dictionary_revision'); END;

CREATE TRIGGER dictionary_revision_no_delete BEFORE DELETE ON dictionary_revisions
BEGIN SELECT RAISE(ABORT,'immutable_dictionary_revision'); END;

CREATE TRIGGER dictionary_term_insert BEFORE INSERT ON dictionary_terms
WHEN NOT EXISTS (SELECT 1 FROM dictionary_revisions WHERE id=NEW.current_revision_id
  AND term_id=NEW.id AND name=NEW.name AND definition=NEW.definition)
BEGIN SELECT RAISE(ABORT,'dictionary_snapshot_mismatch'); END;

CREATE TRIGGER dictionary_term_update BEFORE UPDATE ON dictionary_terms
WHEN NEW.id<>OLD.id OR NOT EXISTS (SELECT 1 FROM dictionary_revisions WHERE id=NEW.current_revision_id
  AND term_id=NEW.id AND name=NEW.name AND definition=NEW.definition)
BEGIN SELECT RAISE(ABORT,'dictionary_snapshot_mismatch'); END;

CREATE TRIGGER dictionary_suggestion_update BEFORE UPDATE ON dictionary_suggestions
WHEN OLD.status<>'pending' OR NEW.id<>OLD.id OR NEW.owner_id<>OLD.owner_id OR NEW.term_id IS NOT OLD.term_id
BEGIN SELECT RAISE(ABORT,'immutable_dictionary_resolution'); END;

CREATE TABLE dictionary_operations (
  id TEXT PRIMARY KEY NOT NULL,
  actor_uid TEXT NOT NULL,
  input_hash TEXT NOT NULL,
  result TEXT NOT NULL,
  suggestion_id TEXT,
  revision_id TEXT,
  created_at INTEGER NOT NULL
) STRICT;

CREATE INDEX dictionary_operations_rate ON dictionary_operations(actor_uid,created_at);

CREATE TABLE dictionary_sync_outbox (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  table_name TEXT NOT NULL CHECK(table_name IN ('dictionary_terms','dictionary_suggestions')),
  row_id TEXT NOT NULL
) STRICT;

CREATE TABLE dictionary_page_generation (
  id INTEGER PRIMARY KEY CHECK(id=1),
  generation INTEGER NOT NULL
) STRICT;

CREATE TRIGGER dictionary_term_insert_sync AFTER INSERT ON dictionary_terms BEGIN
  UPDATE dictionary_page_generation SET generation=generation+1 WHERE id=1;
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_terms',NEW.id);
END;

CREATE TRIGGER dictionary_term_update_sync AFTER UPDATE ON dictionary_terms BEGIN
  UPDATE dictionary_page_generation SET generation=generation+1 WHERE id=1;
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_terms',NEW.id);
END;

CREATE TRIGGER dictionary_retire AFTER UPDATE OF retired_operation_id ON dictionary_terms
WHEN NEW.retired_operation_id IS NOT NULL BEGIN
  UPDATE dictionary_suggestions SET status='rejected',reason='rejected',
    (decided_by,decided_at)=(SELECT actor_uid,created_at FROM dictionary_operations WHERE id=NEW.retired_operation_id)
    WHERE term_id=NEW.id AND status='pending';
END;

CREATE TRIGGER dictionary_suggestion_insert_sync AFTER INSERT ON dictionary_suggestions BEGIN
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_suggestions',NEW.id);
END;

CREATE TRIGGER dictionary_suggestion_update_sync AFTER UPDATE ON dictionary_suggestions BEGIN
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_suggestions',NEW.id);
END;

-- A claim identifies exactly one snapshot. Input changes invalidate both completed
-- verdicts and in-flight writers without retaining copies of the suggestions.
CREATE TABLE dictionary_ai_reviews (
  term_id TEXT UNIQUE REFERENCES dictionary_terms(id),
  suggestion_id TEXT UNIQUE REFERENCES dictionary_suggestions(id),
  claim TEXT PRIMARY KEY NOT NULL,
  claimed_at INTEGER NOT NULL,
  duplicates TEXT CHECK(duplicates IS NULL OR (suggestion_id IS NOT NULL AND json_valid(duplicates) AND length(duplicates)<=8000)),
  verdict TEXT CHECK(verdict IS NULL OR (json_valid(verdict) AND length(verdict)<=16000)),
  evaluated_at INTEGER,
  CHECK((term_id IS NULL)<>(suggestion_id IS NULL)),
  CHECK((verdict IS NULL)=(evaluated_at IS NULL))
) STRICT;

CREATE TRIGGER dictionary_ai_insert AFTER INSERT ON dictionary_suggestions
WHEN NEW.term_id IS NOT NULL AND NEW.status='pending' BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=NEW.term_id;
END;

CREATE TRIGGER dictionary_ai_update AFTER UPDATE ON dictionary_suggestions BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.term_id OR suggestion_id=OLD.id;
END;

CREATE TRIGGER dictionary_ai_delete AFTER DELETE ON dictionary_suggestions
WHEN OLD.status='pending' BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.term_id OR suggestion_id=OLD.id;
END;

CREATE TRIGGER dictionary_ai_revision AFTER UPDATE ON dictionary_terms BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.id;
END;
