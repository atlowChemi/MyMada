PRAGMA defer_foreign_keys=ON;

DROP TRIGGER installation_chat_access;

DROP TRIGGER activated_dispatch_permission;

CREATE TABLE users_pending_model (
  id TEXT PRIMARY KEY NOT NULL DEFAULT (lower(hex(randomblob(16)))) CHECK(length(id)=32),
  firebase_uid TEXT UNIQUE CHECK(firebase_uid IS NULL OR length(firebase_uid) BETWEEN 1 AND 128),
  state TEXT NOT NULL DEFAULT 'active' CHECK(state IN ('pending','active')),
  invited_email TEXT,
  name TEXT CHECK(name IS NULL OR length(trim(name)) BETWEEN 1 AND 200),
  email TEXT CHECK(email IS NULL OR length(trim(email)) BETWEEN 3 AND 254),
  permissions_revision TEXT NOT NULL DEFAULT '',
  CHECK((state='pending' AND firebase_uid IS NULL AND invited_email IS NOT NULL)
    OR (state='active' AND firebase_uid IS NOT NULL))
) STRICT;

INSERT INTO users_pending_model(firebase_uid,name,email,permissions_revision)
SELECT firebase_uid,name,email,permissions_revision FROM users;

DROP TABLE users;

ALTER TABLE users_pending_model RENAME TO users;

CREATE UNIQUE INDEX pending_user_email ON users(invited_email) WHERE state='pending';

CREATE TRIGGER user_identity_immutable BEFORE UPDATE OF id,firebase_uid,state ON users
WHEN NEW.id<>OLD.id OR (OLD.state='active' AND
  (NEW.state<>'active' OR NEW.firebase_uid IS NOT OLD.firebase_uid))
BEGIN SELECT RAISE(ABORT,'user_identity_immutable'); END;

CREATE TRIGGER installation_chat_access AFTER INSERT ON users
WHEN NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;

CREATE TRIGGER activated_user_chat_access AFTER UPDATE OF state ON users
WHEN OLD.state='pending' AND NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;

CREATE TRIGGER active_user_permission BEFORE INSERT ON user_permissions
WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=NEW.user_uid AND state='active')
BEGIN SELECT RAISE(ABORT,'active_user_required'); END;

CREATE TRIGGER activated_dispatch_permission
AFTER UPDATE OF activated_at ON access_requests
WHEN OLD.activated_at IS NULL AND NEW.activated_at IS NOT NULL
BEGIN
  INSERT INTO user_permissions(user_uid,permission)
  VALUES(NEW.installation_uid,'dispatch:read') ON CONFLICT DO NOTHING;
  UPDATE users SET permissions_revision=lower(hex(randomblob(16)))
  WHERE firebase_uid=NEW.installation_uid AND changes()=1;
END;

ALTER TABLE admin_invitations ADD COLUMN user_id TEXT REFERENCES users(id);

INSERT INTO users(state,invited_email,email)
SELECT DISTINCT 'pending',email,email FROM admin_invitations WHERE accepted_uid IS NULL;

UPDATE admin_invitations SET user_id=CASE
  WHEN accepted_uid IS NOT NULL THEN (SELECT id FROM users WHERE firebase_uid=accepted_uid)
  ELSE (SELECT id FROM users WHERE state='pending' AND invited_email=admin_invitations.email) END;

CREATE INDEX invitations_user ON admin_invitations(user_id,created_at,id);

-- Also supports the previous deployed INSERT during a rolling upgrade. A pending
-- identity never gets a Firebase UID or permission until token-verified acceptance.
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

CREATE TABLE user_identity_audit (
  revision TEXT PRIMARY KEY NOT NULL,
  source_id TEXT NOT NULL,
  target_id TEXT NOT NULL REFERENCES users(id),
  firebase_uid TEXT NOT NULL,
  invitation_id TEXT NOT NULL REFERENCES admin_invitations(id),
  actor_uid TEXT NOT NULL,
  changed_at INTEGER NOT NULL
) STRICT;

-- Rebuilding a referenced parent leaves SQLite's deferred DROP counters set even
-- after every key is restored. Validate the actual graph before clearing them.
CREATE TABLE pending_user_fk_check (valid INTEGER NOT NULL CHECK(valid=1));

INSERT INTO pending_user_fk_check SELECT CASE
  WHEN EXISTS (SELECT 1 FROM pragma_foreign_key_check) THEN 0 ELSE 1 END;

DROP TABLE pending_user_fk_check;

PRAGMA defer_foreign_keys=OFF;
