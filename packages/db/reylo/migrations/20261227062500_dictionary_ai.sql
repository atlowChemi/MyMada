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
CREATE TRIGGER dictionary_ai_delete AFTER DELETE ON dictionary_suggestions
WHEN OLD.status='pending' BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.term_id OR suggestion_id=OLD.id;
END;
CREATE TRIGGER dictionary_ai_insert AFTER INSERT ON dictionary_suggestions
WHEN NEW.term_id IS NOT NULL AND NEW.status='pending' BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=NEW.term_id;
END;
CREATE TRIGGER dictionary_ai_revision AFTER UPDATE ON dictionary_terms BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.id;
END;
CREATE TRIGGER dictionary_ai_update AFTER UPDATE ON dictionary_suggestions BEGIN
  DELETE FROM dictionary_ai_reviews WHERE term_id=OLD.term_id OR suggestion_id=OLD.id;
END;
