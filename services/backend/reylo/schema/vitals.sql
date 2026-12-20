CREATE TABLE vitals_revisions (
  revision INTEGER PRIMARY KEY CHECK(revision > 0),
  ranges TEXT NOT NULL CHECK(json_valid(ranges)),
  published_by TEXT REFERENCES users(firebase_uid),
  published_at INTEGER NOT NULL CHECK(published_at >= 0),
  CHECK(published_by IS NOT NULL OR revision = 1)
) STRICT;

CREATE INDEX vitals_publisher ON vitals_revisions(published_by) WHERE published_by IS NOT NULL;

CREATE TRIGGER vitals_no_update BEFORE UPDATE ON vitals_revisions
BEGIN SELECT RAISE(ABORT,'immutable_vitals_revision'); END;

CREATE TRIGGER vitals_no_delete BEFORE DELETE ON vitals_revisions
BEGIN SELECT RAISE(ABORT,'immutable_vitals_revision'); END;
