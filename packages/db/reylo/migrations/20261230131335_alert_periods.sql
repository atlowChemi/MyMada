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
  dismissed INTEGER NOT NULL DEFAULT 0
) STRICT;
CREATE TABLE alert_report_clock (
  id INTEGER PRIMARY KEY CHECK(id=1),
  started_at INTEGER NOT NULL
) STRICT;
INSERT INTO alert_report_clock(id,started_at) VALUES(1,CAST(unixepoch('subsec')*1000 AS INTEGER));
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
CREATE TRIGGER alert_chat_accepted AFTER UPDATE OF completed_at ON chat_notifications
WHEN OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND NEW.outcome='accepted'
BEGIN
  INSERT INTO alert_periods(start_at,fcm,fcm_retries)
  VALUES(NEW.completed_at/172800000*172800000,1,NEW.attempts>1)
  ON CONFLICT(start_at) DO UPDATE SET fcm=fcm+1,fcm_retries=fcm_retries+excluded.fcm_retries;
END;
create trigger alert_closed AFTER UPDATE OF state ON alert_incidents
WHEN OLD.state='open' AND NEW.state<>'open'
BEGIN
  INSERT INTO alert_periods(start_at,resolved,dismissed)
  VALUES(NEW.resolved_at/172800000*172800000,NEW.state='resolved',NEW.state='dismissed')
  ON CONFLICT(start_at) DO UPDATE SET resolved=resolved+excluded.resolved,dismissed=dismissed+excluded.dismissed;
END;
CREATE TRIGGER alert_invitation_accepted AFTER UPDATE OF sent_at ON invitation_emails
WHEN OLD.sent_at IS NULL AND NEW.sent_at IS NOT NULL AND NEW.provider_id IS NOT NULL
BEGIN
  INSERT INTO alert_periods(start_at,email,email_retries)
  VALUES(NEW.sent_at/172800000*172800000,1,NEW.attempts>1)
  ON CONFLICT(start_at) DO UPDATE SET email=email+1,email_retries=email_retries+excluded.email_retries;
END;
create trigger alert_observed AFTER INSERT ON alert_occurrences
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
