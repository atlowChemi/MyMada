-- One explicit grant set per administrator lets additions/removals validate atomically.
CREATE TABLE admin_permissions (
  firebase_uid TEXT PRIMARY KEY NOT NULL CHECK (length(firebase_uid) BETWEEN 1 AND 128),
  grants TEXT NOT NULL CHECK (json_valid(grants) AND json_type(grants) = 'array')
) STRICT;

CREATE TRIGGER admin_permissions_validate_insert
BEFORE INSERT ON admin_permissions
BEGIN
  SELECT CASE WHEN EXISTS (
    SELECT 1 FROM json_each(NEW.grants)
    WHERE type <> 'text' OR value NOT IN (
      'codes:view', 'codes:approve', 'admin_permissions:view',
      'admin_permissions:add', 'admin_permissions:delete'
    )
  ) OR (SELECT count(*) FROM json_each(NEW.grants)) <>
       (SELECT count(DISTINCT value) FROM json_each(NEW.grants))
    THEN RAISE(ABORT, 'invalid_permissions') END;
  SELECT CASE WHEN (
    EXISTS (SELECT 1 FROM json_each(NEW.grants) WHERE value = 'codes:approve')
    AND NOT EXISTS (SELECT 1 FROM json_each(NEW.grants) WHERE value = 'codes:view')
  ) OR (
    EXISTS (SELECT 1 FROM json_each(NEW.grants) WHERE value IN ('admin_permissions:add', 'admin_permissions:delete'))
    AND NOT EXISTS (SELECT 1 FROM json_each(NEW.grants) WHERE value = 'admin_permissions:view')
  ) THEN RAISE(ABORT, 'missing_permission_prerequisite') END;
END;

CREATE TRIGGER admin_permissions_validate_update
BEFORE UPDATE ON admin_permissions
BEGIN
  SELECT CASE WHEN NEW.firebase_uid IS NOT OLD.firebase_uid
    THEN RAISE(ABORT, 'immutable_admin_identity') END;
  SELECT CASE WHEN EXISTS (
    SELECT 1 FROM json_each(NEW.grants)
    WHERE type <> 'text' OR value NOT IN (
      'codes:view', 'codes:approve', 'admin_permissions:view',
      'admin_permissions:add', 'admin_permissions:delete'
    )
  ) OR (SELECT count(*) FROM json_each(NEW.grants)) <>
       (SELECT count(DISTINCT value) FROM json_each(NEW.grants))
    THEN RAISE(ABORT, 'invalid_permissions') END;
  SELECT CASE WHEN (
    EXISTS (SELECT 1 FROM json_each(NEW.grants) WHERE value = 'codes:approve')
    AND NOT EXISTS (SELECT 1 FROM json_each(NEW.grants) WHERE value = 'codes:view')
  ) OR (
    EXISTS (SELECT 1 FROM json_each(NEW.grants) WHERE value IN ('admin_permissions:add', 'admin_permissions:delete'))
    AND NOT EXISTS (SELECT 1 FROM json_each(NEW.grants) WHERE value = 'admin_permissions:view')
  ) THEN RAISE(ABORT, 'missing_permission_prerequisite') END;
END;

-- Ciphertext only: credential issuance and review commit with a retryable intent.
-- Delivery/attempt tracking and the provider integration follow in #299.
CREATE TABLE activation_emails (
  request_id TEXT PRIMARY KEY NOT NULL REFERENCES access_requests(id),
  encrypted_payload TEXT NOT NULL,
  created_at INTEGER NOT NULL
) STRICT;
