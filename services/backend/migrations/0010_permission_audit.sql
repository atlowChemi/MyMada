CREATE TABLE permission_audit (
  revision TEXT PRIMARY KEY NOT NULL,
  actor_uid TEXT NOT NULL,
  target_uid TEXT NOT NULL,
  previous_permissions TEXT NOT NULL,
  permissions TEXT NOT NULL,
  changed_at INTEGER NOT NULL
) STRICT;
