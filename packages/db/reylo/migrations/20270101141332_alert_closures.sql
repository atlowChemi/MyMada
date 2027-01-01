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
