CREATE TABLE alert_fanout (
  id TEXT PRIMARY KEY NOT NULL CHECK(length(id)=36),
  members TEXT NOT NULL CHECK(json_array_length(members) BETWEEN 1 AND 25),
  due_at INTEGER,
  after_uid TEXT NOT NULL DEFAULT '',
  after_installation TEXT NOT NULL DEFAULT '',
  finished_at INTEGER,
  no_recipients INTEGER NOT NULL DEFAULT 0 CHECK(no_recipients IN (0,1)),
  CHECK((due_at IS NULL)=(finished_at IS NOT NULL))
) STRICT;
create index alert_fanout_due ON alert_fanout(due_at,id) WHERE due_at IS NOT NULL;
create index alert_fanout_expiry ON alert_fanout(finished_at,id) WHERE finished_at IS NOT NULL;
