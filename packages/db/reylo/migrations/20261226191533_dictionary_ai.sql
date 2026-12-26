CREATE TABLE dictionary_ai_budget (
  singleton INTEGER PRIMARY KEY CHECK(singleton=1),
  day INTEGER NOT NULL,
  attempts INTEGER NOT NULL CHECK(attempts BETWEEN 1 AND 20)
) STRICT;
CREATE TABLE dictionary_ai_reviews (
  term_id TEXT PRIMARY KEY NOT NULL REFERENCES dictionary_terms(id),
  claim TEXT NOT NULL,
  claimed_at INTEGER NOT NULL,
  verdict TEXT CHECK(verdict IS NULL OR (json_valid(verdict) AND length(verdict)<=16000)),
  evaluated_at INTEGER,
  CHECK((verdict IS NULL)=(evaluated_at IS NULL))
) STRICT;
CREATE TRIGGER dictionary_ai_delete AFTER DELETE ON dictionary_suggestions
WHEN OLD.term_id IS NOT NULL AND OLD.status='pending' BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.term_id;
END;
CREATE TRIGGER dictionary_ai_insert AFTER INSERT ON dictionary_suggestions
WHEN NEW.term_id IS NOT NULL AND NEW.status='pending' BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=NEW.term_id;
END;
CREATE TRIGGER dictionary_ai_revision AFTER UPDATE ON dictionary_terms BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.id;
END;
CREATE TRIGGER dictionary_ai_update AFTER UPDATE ON dictionary_suggestions
WHEN OLD.term_id IS NOT NULL BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.term_id;
END;
