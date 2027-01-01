alter table alert_periods add column stale_removed INTEGER NOT NULL DEFAULT 0;
alter table alert_report_clock add column cleanup_at INTEGER;
CREATE TRIGGER alert_activation_cleanup AFTER UPDATE OF completed_at ON activation_notifications
WHEN OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND NEW.outcome='unregistered_removed'
BEGIN
  INSERT INTO alert_periods(start_at,stale_removed) VALUES(NEW.completed_at/172800000*172800000,1)
  ON CONFLICT(start_at) DO UPDATE SET stale_removed=stale_removed+1;
END;
CREATE TRIGGER alert_chat_cleanup AFTER UPDATE OF completed_at ON chat_notifications
WHEN OLD.completed_at IS NULL AND NEW.completed_at IS NOT NULL AND NEW.outcome='unregistered_removed'
BEGIN
  INSERT INTO alert_periods(start_at,stale_removed) VALUES(NEW.completed_at/172800000*172800000,1)
  ON CONFLICT(start_at) DO UPDATE SET stale_removed=stale_removed+1;
END;
UPDATE alert_report_clock SET cleanup_at=CAST(unixepoch('subsec')*1000 AS INTEGER) WHERE id=1;
