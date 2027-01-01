CREATE TABLE admin_invitations (
  id TEXT PRIMARY KEY NOT NULL CHECK (length(id)=36),
  email TEXT NOT NULL CHECK (length(email) BETWEEN 3 AND 254),
  inviter_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  inviter_auth_time INTEGER NOT NULL,
  permissions TEXT NOT NULL CHECK (json_valid(permissions) AND json_type(permissions)='array'),
  token_verifier TEXT NOT NULL CHECK (length(token_verifier)=64),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL CHECK (expires_at >= 0),
  revision TEXT NOT NULL,
  accepted_uid TEXT REFERENCES users(firebase_uid),
  accepted_at INTEGER,
  revoked_at INTEGER
, user_id TEXT REFERENCES users(id)) STRICT;

CREATE TABLE invitation_emails (
  request_id TEXT PRIMARY KEY NOT NULL REFERENCES admin_invitations(id),
  encrypted_payload TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  queued_at INTEGER NOT NULL,
  resend_count INTEGER NOT NULL DEFAULT 0 CHECK (resend_count BETWEEN 0 AND 3),
  attempts INTEGER NOT NULL DEFAULT 0,
  first_attempt_at INTEGER,
  next_attempt_at INTEGER NOT NULL DEFAULT 0,
  lease_until INTEGER NOT NULL DEFAULT 0,
  lease_id TEXT,
  sent_at INTEGER,
  provider_id TEXT,
  last_error TEXT
) STRICT;

CREATE TRIGGER alert_invitation_accepted AFTER UPDATE OF sent_at ON invitation_emails
WHEN OLD.sent_at IS NULL AND NEW.sent_at IS NOT NULL AND NEW.provider_id IS NOT NULL
BEGIN
  INSERT INTO alert_periods(start_at,email,email_retries)
  VALUES(NEW.sent_at/172800000*172800000,1,NEW.attempts>1)
  ON CONFLICT(start_at) DO UPDATE SET email=email+1,email_retries=email_retries+excluded.email_retries;
END;

CREATE TABLE invitation_operations (
  id TEXT NOT NULL,
  invitation_id TEXT NOT NULL REFERENCES admin_invitations(id),
  actor_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  action TEXT NOT NULL CHECK (action IN ('create','resend','revoke')),
  changed_at INTEGER NOT NULL,
  PRIMARY KEY (invitation_id,id)
) STRICT;

create index admin_invitation_pending ON admin_invitations(accepted_at,revoked_at,expires_at);

create index invitations_user ON admin_invitations(user_id,created_at,id);

CREATE INDEX invitation_email_retry ON invitation_emails(sent_at,next_attempt_at,created_at)
WHERE sent_at IS NULL AND last_error IS NOT 'retry_window_elapsed';

CREATE INDEX invitation_retry_expiry ON invitation_emails(first_attempt_at,lease_until)
WHERE sent_at IS NULL AND last_error IS NOT 'retry_window_elapsed';

CREATE INDEX invitations_inviter ON admin_invitations(inviter_uid);
CREATE INDEX invitations_accepted ON admin_invitations(accepted_uid) WHERE accepted_uid IS NOT NULL;
CREATE INDEX invitation_operations_actor ON invitation_operations(actor_uid);

CREATE TRIGGER invitation_alert_prerequisite BEFORE INSERT ON admin_invitations
WHEN EXISTS (SELECT 1 FROM json_each(NEW.permissions) WHERE value='alert:resolve')
  AND NOT EXISTS (SELECT 1 FROM json_each(NEW.permissions) WHERE value='alert:view')
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;

CREATE TRIGGER invitation_permissions_immutable BEFORE UPDATE OF permissions ON admin_invitations
WHEN NEW.permissions<>OLD.permissions
BEGIN SELECT RAISE(ABORT,'invitation_permissions_immutable'); END;

CREATE TRIGGER invitation_pending_user AFTER INSERT ON admin_invitations
WHEN NEW.user_id IS NULL
BEGIN
  INSERT INTO users(state,invited_email,email)
  SELECT 'pending',NEW.email,NEW.email WHERE NEW.accepted_uid IS NULL
  ON CONFLICT DO NOTHING;
  UPDATE admin_invitations SET user_id=CASE
    WHEN NEW.accepted_uid IS NOT NULL THEN (SELECT id FROM users WHERE firebase_uid=NEW.accepted_uid)
    ELSE (SELECT id FROM users WHERE state='pending' AND invited_email=NEW.email) END WHERE id=NEW.id;
END;
