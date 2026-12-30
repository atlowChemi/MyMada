CREATE TABLE alert_channel_health (
  channel TEXT PRIMARY KEY NOT NULL CHECK(channel IN ('email','fcm')),
  accepted_at INTEGER,
  report_at INTEGER,
  failed_at INTEGER,
  failure TEXT CHECK(failure IN ('configuration','temporary','ambiguous','permanent','unavailable')),
  outage_id TEXT,
  notice_at INTEGER
) STRICT;
alter table alert_fanout add column failed_channel TEXT CHECK(failed_channel IN ('email','fcm'));
CREATE TRIGGER alert_accepted AFTER UPDATE OF finished_at ON alert_deliveries
WHEN NEW.finished_at IS NOT NULL AND NEW.outcome='accepted'
BEGIN
  INSERT INTO alert_channel_health(channel,accepted_at,report_at)
  VALUES(NEW.channel,NEW.finished_at,CASE WHEN NEW.kind='report' THEN NEW.finished_at END)
  ON CONFLICT(channel) DO UPDATE SET accepted_at=excluded.accepted_at,
    report_at=coalesce(excluded.report_at,report_at),outage_id=NULL;
END;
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
