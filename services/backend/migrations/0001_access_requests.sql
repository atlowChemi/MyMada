-- Private application tables; never expose through the synthetic Syncular schema.
-- All timestamps are UTC epoch milliseconds. Legacy unknown timestamps stay NULL.
CREATE TABLE access_requests (
  id TEXT PRIMARY KEY NOT NULL CHECK (length(id) BETWEEN 1 AND 128),
  installation_uid TEXT CHECK (length(installation_uid) BETWEEN 1 AND 128),
  name TEXT NOT NULL,
  email TEXT NOT NULL,
  reason TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('pending', 'approved', 'rejected')),
  created_at INTEGER CHECK (created_at >= 0),
  reviewed_at INTEGER,
  reviewed_by TEXT,
  decision_reason TEXT,
  issued_at INTEGER,
  expires_at INTEGER,
  activated_at INTEGER,
  legacy_key TEXT UNIQUE,
  legacy_record TEXT,
  imported_at INTEGER,
  CHECK (
    (legacy_key IS NULL AND legacy_record IS NULL AND imported_at IS NULL
      AND installation_uid IS NOT NULL AND created_at IS NOT NULL
      AND length(trim(name)) BETWEEN 1 AND 200
      AND length(trim(email)) BETWEEN 3 AND 254
      AND length(trim(reason)) BETWEEN 1 AND 2000)
    OR
    (legacy_key IS NOT NULL AND length(legacy_key) > 0
      AND legacy_record IS NOT NULL AND json_valid(legacy_record)
      AND imported_at IS NOT NULL AND imported_at >= 0
      AND installation_uid IS NULL AND status = 'rejected'
      AND reviewed_at IS NULL AND reviewed_by IS NULL)
  ),
  CHECK (
    (status = 'pending' AND reviewed_at IS NULL AND reviewed_by IS NULL AND decision_reason IS NULL)
    OR
    (status <> 'pending' AND legacy_key IS NULL AND reviewed_at IS NOT NULL
      AND reviewed_at >= created_at AND reviewed_by IS NOT NULL AND length(reviewed_by) BETWEEN 1 AND 128)
    OR legacy_key IS NOT NULL
  ),
  CHECK (
    (status IN ('pending', 'rejected') AND issued_at IS NULL AND expires_at IS NULL AND activated_at IS NULL)
    OR
    (status = 'approved' AND issued_at IS NOT NULL
      AND issued_at >= reviewed_at AND expires_at IS NOT NULL
      AND expires_at = issued_at + 259200000
      AND (activated_at IS NULL
           OR (activated_at >= issued_at AND activated_at < expires_at)))
  )
) STRICT;

CREATE INDEX access_requests_history ON access_requests(installation_uid, created_at);
CREATE INDEX access_requests_queue ON access_requests(status, created_at);

-- Expiry is derived, never persisted. This check runs inside the insert's write
-- transaction, so concurrent submissions cannot both pass it.
CREATE TRIGGER access_requests_one_active
BEFORE INSERT ON access_requests
WHEN NEW.legacy_key IS NULL AND EXISTS (
  SELECT 1 FROM access_requests
  WHERE installation_uid = NEW.installation_uid
    AND (status = 'pending'
      OR (status = 'approved' AND
        (activated_at IS NOT NULL OR expires_at > unixepoch('subsec') * 1000)))
)
BEGIN
  SELECT RAISE(ABORT, 'active_request_exists');
END;

CREATE TRIGGER access_requests_initial_state
BEFORE INSERT ON access_requests
WHEN NEW.legacy_key IS NULL AND NEW.status <> 'pending'
BEGIN
  SELECT RAISE(ABORT, 'request_must_start_pending');
END;

CREATE TRIGGER access_requests_transition
BEFORE UPDATE ON access_requests
BEGIN
  SELECT CASE WHEN
    NEW.id IS NOT OLD.id OR NEW.installation_uid IS NOT OLD.installation_uid
    OR NEW.name IS NOT OLD.name OR NEW.email IS NOT OLD.email OR NEW.reason IS NOT OLD.reason
    OR NEW.created_at IS NOT OLD.created_at OR NEW.legacy_key IS NOT OLD.legacy_key
    OR NEW.legacy_record IS NOT OLD.legacy_record OR NEW.imported_at IS NOT OLD.imported_at
    THEN RAISE(ABORT, 'request_identity_is_immutable') END;
  SELECT CASE WHEN NOT (
    (OLD.status = 'pending' AND NEW.status IN ('approved', 'rejected'))
    OR (OLD.status = 'approved' AND NEW.status = 'approved'
      AND OLD.activated_at IS NULL AND NEW.activated_at IS NOT NULL)
  ) THEN RAISE(ABORT, 'invalid_request_transition') END;
  SELECT CASE WHEN OLD.status = 'approved' AND (
    NEW.reviewed_at IS NOT OLD.reviewed_at OR NEW.reviewed_by IS NOT OLD.reviewed_by
    OR NEW.decision_reason IS NOT OLD.decision_reason
    OR NEW.issued_at IS NOT OLD.issued_at OR NEW.expires_at IS NOT OLD.expires_at
  ) THEN RAISE(ABORT, 'approval_is_immutable') END;
  SELECT CASE WHEN NEW.activated_at IS NOT NULL AND NEW.expires_at <= unixepoch('subsec') * 1000
    THEN RAISE(ABORT, 'request_expired') END;
END;

CREATE TABLE activation_credentials (
  request_id TEXT PRIMARY KEY NOT NULL REFERENCES access_requests(id),
  code_verifier TEXT NOT NULL CHECK (length(code_verifier) = 64 AND code_verifier NOT GLOB '*[^0-9a-f]*'),
  link_verifier TEXT NOT NULL UNIQUE CHECK (length(link_verifier) = 64 AND link_verifier NOT GLOB '*[^0-9a-f]*'),
  failed_attempts INTEGER NOT NULL DEFAULT 0 CHECK (failed_attempts >= 0),
  consumed_at INTEGER CHECK (consumed_at >= 0)
) STRICT;

CREATE TRIGGER activation_credentials_approved_only
BEFORE INSERT ON activation_credentials
WHEN NEW.consumed_at IS NOT NULL OR NOT EXISTS (
  SELECT 1 FROM access_requests
  WHERE id = NEW.request_id AND status = 'approved' AND activated_at IS NULL AND legacy_key IS NULL
)
BEGIN
  SELECT RAISE(ABORT, 'credentials_require_approved_request');
END;

CREATE TRIGGER activation_credentials_immutable
BEFORE UPDATE ON activation_credentials
BEGIN
  SELECT CASE WHEN NEW.request_id IS NOT OLD.request_id
    OR NEW.code_verifier IS NOT OLD.code_verifier OR NEW.link_verifier IS NOT OLD.link_verifier
    OR NEW.failed_attempts < OLD.failed_attempts OR OLD.consumed_at IS NOT NULL
    THEN RAISE(ABORT, 'invalid_credential_update') END;
  SELECT CASE WHEN NEW.consumed_at IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM access_requests
    WHERE id = NEW.request_id AND status = 'approved' AND activated_at = NEW.consumed_at
  ) THEN RAISE(ABORT, 'credential_consumption_requires_activation') END;
END;
