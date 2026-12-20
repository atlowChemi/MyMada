CREATE TABLE review_notifications (
  id INTEGER PRIMARY KEY,
  event TEXT NOT NULL CHECK(event IN ('admin_activation','admin_dictionary')),
  source_id TEXT NOT NULL,
  installation_id TEXT NOT NULL,
  owner_uid TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at INTEGER NOT NULL DEFAULT 0,
  lease_id TEXT,
  UNIQUE(event, source_id, installation_id)
) STRICT;

CREATE INDEX review_notifications_due ON review_notifications(event,next_attempt_at);

CREATE TRIGGER review_activation AFTER INSERT ON access_requests
WHEN NEW.status='pending' AND NEW.legacy_key IS NULL BEGIN
  INSERT INTO review_notifications(event,source_id,installation_id,owner_uid)
  SELECT 'admin_activation',NEW.id,d.installation_id,d.user_uid FROM user_devices d
  JOIN user_permissions p ON p.user_uid=d.user_uid AND p.permission='codes:view'
  JOIN users u ON u.firebase_uid=d.user_uid AND u.state='active'
  WHERE d.app='admin';
END;

CREATE TRIGGER review_dictionary AFTER INSERT ON dictionary_suggestions
WHEN NEW.status='pending' BEGIN
  INSERT INTO review_notifications(event,source_id,installation_id,owner_uid)
  SELECT 'admin_dictionary',NEW.id,d.installation_id,d.user_uid FROM user_devices d
  JOIN user_permissions p ON p.user_uid=d.user_uid AND p.permission='dictionary:view'
  JOIN users u ON u.firebase_uid=d.user_uid AND u.state='active'
  WHERE d.app='admin';
END;
