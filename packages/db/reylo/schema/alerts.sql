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

-- One successful manual transition per incident. A recurrence gets a new incident ID.
CREATE TABLE alert_closures (
  incident_id TEXT PRIMARY KEY NOT NULL REFERENCES alert_incidents(id) ON DELETE CASCADE,
  command_id TEXT NOT NULL UNIQUE CHECK(length(command_id)=36),
  actor_uid TEXT NOT NULL CHECK(length(actor_uid) BETWEEN 1 AND 128),
  version INTEGER NOT NULL CHECK(version>0),
  closed_at INTEGER NOT NULL,
  action TEXT NOT NULL,
  reason TEXT NOT NULL,
  CHECK((action='resolve' AND reason IN ('recovered','handled_manually')) OR
        (action='dismiss' AND reason IN ('duplicate','no_action_needed')))
) STRICT;

CREATE TRIGGER apply_alert_closure AFTER INSERT ON alert_closures
BEGIN
  UPDATE alert_incidents SET state=CASE NEW.action WHEN 'resolve' THEN 'resolved' ELSE 'dismissed' END,
    resolved_at=NEW.closed_at,notify_at=NULL
  WHERE id=NEW.incident_id AND state='open' AND occurrences=NEW.version;
  SELECT RAISE(ABORT,'stale_alert_closure') WHERE changes()<>1;
END;

-- The opaque delivery ID is also the provider idempotency / client deduplication key.
CREATE TABLE alert_deliveries (
  id TEXT PRIMARY KEY NOT NULL CHECK(length(id)=36),
  kind TEXT NOT NULL CHECK(kind IN ('incident','report','outage')),
  event_id TEXT NOT NULL CHECK(length(event_id)=36),
  channel TEXT NOT NULL CHECK(channel IN ('email','fcm')),
  destination_key TEXT NOT NULL CHECK(length(destination_key)=64),
  user_uid TEXT NOT NULL CHECK(length(user_uid) BETWEEN 1 AND 128),
  installation_id TEXT,
  created_at INTEGER NOT NULL,
  due_at INTEGER,
  lease TEXT,
  attempts INTEGER NOT NULL DEFAULT 0,
  outcome TEXT CHECK(outcome IN ('accepted','ineligible','unavailable','ambiguous','temporary','permanent','configuration')),
  finished_at INTEGER,
  CHECK((channel='email' AND installation_id IS NULL) OR
        (channel='fcm' AND installation_id IS NOT NULL AND length(installation_id)=36)),
  CHECK((due_at IS NULL)=(finished_at IS NOT NULL)),
  CHECK(finished_at IS NULL OR (outcome IS NOT NULL AND lease IS NULL)),
  UNIQUE(kind,event_id,channel,destination_key)
) STRICT;

CREATE INDEX alert_delivery_due ON alert_deliveries(channel,due_at,id) WHERE due_at IS NOT NULL;
CREATE INDEX alert_delivery_expiry ON alert_deliveries(finished_at,id) WHERE finished_at IS NOT NULL;

-- One generic dashboard hint covers a bounded group of open incidents.
CREATE TABLE alert_fanout (
  id TEXT PRIMARY KEY NOT NULL CHECK(length(id)=36),
  members TEXT NOT NULL CHECK(json_array_length(members) BETWEEN 1 AND 25),
  due_at INTEGER,
  after_uid TEXT NOT NULL DEFAULT '',
  after_installation TEXT NOT NULL DEFAULT '',
  finished_at INTEGER,
  no_recipients INTEGER NOT NULL DEFAULT 0 CHECK(no_recipients IN (0,1)),
  failed_channel TEXT CHECK(failed_channel IN ('email','fcm')),
  report_end INTEGER,
  CHECK((due_at IS NULL)=(finished_at IS NOT NULL))
) STRICT;
CREATE INDEX alert_fanout_due ON alert_fanout(due_at,id) WHERE due_at IS NOT NULL;
CREATE INDEX alert_fanout_expiry ON alert_fanout(finished_at,id) WHERE finished_at IS NOT NULL;

-- At most two rows, retained independently of individual delivery receipts.
CREATE TABLE alert_channel_health (
  channel TEXT PRIMARY KEY NOT NULL CHECK(channel IN ('email','fcm')),
  accepted_at INTEGER,
  report_at INTEGER,
  failed_at INTEGER,
  failure TEXT CHECK(failure IN ('configuration','temporary','ambiguous','permanent','unavailable')),
  outage_id TEXT,
  notice_at INTEGER
) STRICT;

CREATE TRIGGER alert_accepted AFTER UPDATE OF finished_at ON alert_deliveries
WHEN NEW.finished_at IS NOT NULL AND NEW.outcome='accepted'
BEGIN
  INSERT INTO alert_channel_health(channel,accepted_at,report_at)
  VALUES(NEW.channel,NEW.finished_at,CASE WHEN NEW.kind='report' THEN NEW.finished_at END)
  ON CONFLICT(channel) DO UPDATE SET accepted_at=excluded.accepted_at,
    report_at=coalesce(excluded.report_at,report_at),outage_id=NULL;
END;

-- One notice per continuous outage, at most once per day even if service flaps.
-- The failed delivery UUID identifies the notice; its own failures cannot page.
CREATE TRIGGER alert_failed AFTER UPDATE OF finished_at ON alert_deliveries
WHEN NEW.finished_at IS NOT NULL AND NEW.outcome NOT IN ('accepted','ineligible')
BEGIN
  INSERT INTO alert_channel_health(channel,failed_at,failure)
  VALUES(NEW.channel,NEW.finished_at,NEW.outcome)
  ON CONFLICT(channel) DO UPDATE SET failed_at=excluded.failed_at,failure=excluded.failure;

  UPDATE alert_channel_health SET outage_id=NEW.id,notice_at=NEW.finished_at
  WHERE channel=NEW.channel AND NEW.kind<>'outage'
    AND NEW.outcome IN ('configuration','temporary') AND outage_id IS NULL
    AND (notice_at IS NULL OR notice_at<=NEW.finished_at-86400000);

  INSERT INTO alert_fanout(id,members,due_at,failed_channel)
  SELECT NEW.id,json_array(NEW.id),NEW.finished_at,NEW.channel WHERE changes()=1;
END;

-- UTC windows anchored at the Unix epoch. Mutable receipts can be reset or purged.
CREATE TABLE alert_report_clock (
  id INTEGER PRIMARY KEY CHECK(id=1),
  started_at INTEGER NOT NULL,
  cleanup_at INTEGER
) STRICT;

CREATE TABLE alert_reports (
  end_at INTEGER PRIMARY KEY CHECK(end_at%172800000=0),
  id TEXT NOT NULL UNIQUE CHECK(length(id)=36),
  severity TEXT NOT NULL CHECK(severity IN ('critical','attention','unavailable','healthy')),
  body TEXT NOT NULL
) STRICT;

CREATE TRIGGER alert_report_ready AFTER INSERT ON alert_reports
BEGIN
  INSERT INTO alert_fanout(id,members,due_at,report_end)
  VALUES(NEW.id,json_array(NEW.id),NEW.end_at,NEW.end_at);
END;

CREATE TABLE alert_periods (
  start_at INTEGER PRIMARY KEY CHECK(start_at%172800000=0),
  email INTEGER NOT NULL DEFAULT 0,
  email_retries INTEGER NOT NULL DEFAULT 0,
  fcm INTEGER NOT NULL DEFAULT 0,
  fcm_retries INTEGER NOT NULL DEFAULT 0,
  email_failures INTEGER NOT NULL DEFAULT 0,
  fcm_failures INTEGER NOT NULL DEFAULT 0,
  other_failures INTEGER NOT NULL DEFAULT 0,
  dlq INTEGER NOT NULL DEFAULT 0,
  resolved INTEGER NOT NULL DEFAULT 0,
  dismissed INTEGER NOT NULL DEFAULT 0,
  stale_removed INTEGER NOT NULL DEFAULT 0
) STRICT;

CREATE TRIGGER alert_activation_accepted AFTER UPDATE OF sent_at ON activation_emails
WHEN OLD.sent_at IS NULL AND NEW.sent_at IS NOT NULL AND NEW.provider_id IS NOT NULL
BEGIN
  INSERT INTO alert_periods(start_at,email,email_retries)
  VALUES(NEW.sent_at/172800000*172800000,1,NEW.attempts>1)
  ON CONFLICT(start_at) DO UPDATE SET email=email+1,email_retries=email_retries+excluded.email_retries;
END;

CREATE TRIGGER alert_activation_push_accepted AFTER UPDATE OF completed_at ON activation_notifications
WHEN OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND NEW.outcome='accepted'
BEGIN
  INSERT INTO alert_periods(start_at,fcm,fcm_retries)
  VALUES(NEW.completed_at/172800000*172800000,1,NEW.attempts>1)
  ON CONFLICT(start_at) DO UPDATE SET fcm=fcm+1,fcm_retries=fcm_retries+excluded.fcm_retries;
END;

CREATE TRIGGER alert_activation_cleanup AFTER UPDATE OF completed_at ON activation_notifications
WHEN OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND NEW.outcome='unregistered_removed'
BEGIN
  INSERT INTO alert_periods(start_at,stale_removed) VALUES(NEW.completed_at/172800000*172800000,1)
  ON CONFLICT(start_at) DO UPDATE SET stale_removed=stale_removed+1;
END;

CREATE TRIGGER alert_observed AFTER INSERT ON alert_occurrences
BEGIN
  INSERT INTO alert_periods(start_at,email_failures,fcm_failures,other_failures,dlq)
  SELECT NEW.occurred_at/172800000*172800000,
    NEW.source='provider' AND channel='email',NEW.source='provider' AND channel='fcm',
    NEW.source='provider' AND channel='unknown',NEW.source='dlq'
  FROM alert_incidents WHERE id=NEW.incident_id
  ON CONFLICT(start_at) DO UPDATE SET email_failures=email_failures+excluded.email_failures,
    fcm_failures=fcm_failures+excluded.fcm_failures,other_failures=other_failures+excluded.other_failures,
    dlq=dlq+excluded.dlq;
END;

CREATE TRIGGER alert_closed AFTER UPDATE OF state ON alert_incidents
WHEN OLD.state='open' AND NEW.state<>'open'
BEGIN
  INSERT INTO alert_periods(start_at,resolved,dismissed)
  VALUES(NEW.resolved_at/172800000*172800000,NEW.state='resolved',NEW.state='dismissed')
  ON CONFLICT(start_at) DO UPDATE SET resolved=resolved+excluded.resolved,dismissed=dismissed+excluded.dismissed;
END;
