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
) STRICT;

CREATE INDEX admin_invitation_pending ON admin_invitations(accepted_at,revoked_at,expires_at);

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

CREATE TABLE invitation_operations (
  id TEXT NOT NULL,
  invitation_id TEXT NOT NULL REFERENCES admin_invitations(id),
  actor_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  action TEXT NOT NULL CHECK (action IN ('create','resend','revoke')),
  changed_at INTEGER NOT NULL,
  PRIMARY KEY (invitation_id,id)
) STRICT;
