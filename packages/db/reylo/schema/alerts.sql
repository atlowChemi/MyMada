-- Evidence outlives the delivery job. Only one unresolved incident per logical target.
CREATE TABLE alert_incidents (
  id TEXT PRIMARY KEY NOT NULL,
  environment TEXT NOT NULL CHECK(environment IN ('development','staging','production')),
  target_key TEXT NOT NULL CHECK(length(target_key)=64),
  channel TEXT NOT NULL CHECK(channel IN ('email','fcm','unknown')),
  event TEXT NOT NULL CHECK(event IN ('activation','invitation','activation_approved','chat_message','activation_request','dictionary_submission','unknown')),
  job_id TEXT CHECK(length(job_id)=36),
  installation_id TEXT CHECK(length(installation_id)=36),
  first_at INTEGER NOT NULL,
  last_at INTEGER NOT NULL,
  occurrences INTEGER NOT NULL DEFAULT 1 CHECK(occurrences>0),
  state TEXT NOT NULL DEFAULT 'open' CHECK(state IN ('open','resolved','dismissed')),
  resolved_at INTEGER,
  notify_at INTEGER,
  CHECK((state='open')=(resolved_at IS NULL)),
  CHECK(state='open' OR notify_at IS NULL),
  CHECK((event='unknown')=(job_id IS NULL))
) STRICT;

CREATE UNIQUE INDEX alert_target ON alert_incidents(environment,target_key) WHERE state='open';
CREATE INDEX alert_open ON alert_incidents(last_at,id) WHERE state='open';
CREATE INDEX alert_due ON alert_incidents(notify_at,id) WHERE notify_at IS NOT NULL;
CREATE INDEX alert_expired ON alert_incidents(resolved_at,id) WHERE resolved_at IS NOT NULL;

CREATE TABLE alert_occurrences (
  delivery_key TEXT PRIMARY KEY NOT NULL CHECK(length(delivery_key)=64),
  incident_id TEXT NOT NULL REFERENCES alert_incidents(id),
  source TEXT NOT NULL CHECK(source IN ('dlq','provider')),
  reason TEXT NOT NULL CHECK(reason IN ('unknown','malformed','exhausted','permanent','configuration')),
  occurred_at INTEGER NOT NULL,
  attempts INTEGER CHECK(attempts>0)
) STRICT;
CREATE INDEX alert_history ON alert_occurrences(incident_id,occurred_at,delivery_key);
