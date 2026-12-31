alter table alert_fanout add column report_end INTEGER;
CREATE TABLE alert_reports (
  end_at INTEGER PRIMARY KEY CHECK(end_at%172800000=0),
  id TEXT NOT NULL UNIQUE CHECK(length(id)=36),
  severity TEXT NOT NULL CHECK(severity IN ('critical','attention','unavailable','healthy')),
  body TEXT NOT NULL
) STRICT;
create trigger alert_report_ready AFTER INSERT ON alert_reports
BEGIN
  INSERT INTO alert_fanout(id,members,due_at,report_end)
  VALUES(NEW.id,json_array(NEW.id),NEW.end_at,NEW.end_at);
END;
