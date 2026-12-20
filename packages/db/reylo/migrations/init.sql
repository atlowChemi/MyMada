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

CREATE TABLE access_sync_outbox (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  request_id TEXT NOT NULL,
  owner_id TEXT NOT NULL,
  data TEXT NOT NULL
);

CREATE TABLE activation_credentials (
  request_id TEXT PRIMARY KEY NOT NULL REFERENCES access_requests(id),
  code_verifier TEXT NOT NULL CHECK (length(code_verifier) = 64 AND code_verifier NOT GLOB '*[^0-9a-f]*'),
  link_verifier TEXT NOT NULL UNIQUE CHECK (length(link_verifier) = 64 AND link_verifier NOT GLOB '*[^0-9a-f]*'),
  failed_attempts INTEGER NOT NULL DEFAULT 0 CHECK (failed_attempts >= 0),
  consumed_at INTEGER CHECK (consumed_at >= 0)
) STRICT;

CREATE TABLE activation_emails (
  request_id TEXT PRIMARY KEY NOT NULL REFERENCES access_requests(id),
  encrypted_payload TEXT NOT NULL,
  created_at INTEGER NOT NULL
, queued_at INTEGER NOT NULL DEFAULT 0, resend_count INTEGER NOT NULL DEFAULT 0 CHECK (resend_count BETWEEN 0 AND 3), attempts INTEGER NOT NULL DEFAULT 0, first_attempt_at INTEGER, next_attempt_at INTEGER NOT NULL DEFAULT 0, lease_until INTEGER NOT NULL DEFAULT 0, lease_id TEXT, sent_at INTEGER, provider_id TEXT, last_error TEXT) STRICT;

CREATE TABLE activation_notifications (
  request_id TEXT NOT NULL REFERENCES access_requests(id),
  installation_id TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at INTEGER NOT NULL DEFAULT 0,
  lease_until INTEGER NOT NULL DEFAULT 0,
  lease_id TEXT,
  completed_at INTEGER,
  last_error TEXT, outcome TEXT CHECK (outcome IN (
  'accepted', 'device_missing', 'unregistered_removed',
  'unregistered_preserved', 'retryable_failure'
)),
  PRIMARY KEY (request_id,installation_id)
) STRICT;

CREATE TABLE activation_resends (
  request_id TEXT NOT NULL REFERENCES access_requests(id),
  id TEXT NOT NULL,
  PRIMARY KEY (request_id,id)
) STRICT;

CREATE TABLE admin_request_generation (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  revision INTEGER NOT NULL
);

CREATE TABLE chat_import_records (
  id TEXT PRIMARY KEY NOT NULL,
  source_hash TEXT NOT NULL
) STRICT;

CREATE TABLE chat_notifications (
  message_id TEXT NOT NULL,
  installation_id TEXT NOT NULL,
  owner_uid TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at INTEGER NOT NULL DEFAULT 0,
  lease_id TEXT,
  lease_until INTEGER NOT NULL DEFAULT 0,
  completed_at INTEGER,
  outcome TEXT,
  PRIMARY KEY(message_id,installation_id)
) STRICT;

CREATE TABLE chat_operations (
  id TEXT PRIMARY KEY NOT NULL,
  actor_uid TEXT NOT NULL,
  input_hash TEXT NOT NULL,
  result TEXT NOT NULL,
  created_at INTEGER NOT NULL
) STRICT;

CREATE TABLE chat_sync_outbox (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  table_name TEXT NOT NULL,
  row_id TEXT NOT NULL
) STRICT;

CREATE TABLE permission_audit (
  revision TEXT PRIMARY KEY NOT NULL,
  actor_uid TEXT NOT NULL,
  target_uid TEXT NOT NULL,
  previous_permissions TEXT NOT NULL,
  permissions TEXT NOT NULL,
  changed_at INTEGER NOT NULL
) STRICT;

CREATE TABLE "users" (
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

CREATE TABLE chat_claims (
  owner_uid TEXT PRIMARY KEY NOT NULL REFERENCES users(firebase_uid),
  legacy_hash TEXT NOT NULL UNIQUE,
  claimed_at INTEGER NOT NULL
) STRICT;

CREATE TABLE chat_rooms (
  id TEXT PRIMARY KEY NOT NULL,
  owner_uid TEXT UNIQUE REFERENCES users(firebase_uid),
  name TEXT,
  created_at INTEGER NOT NULL,
  last_sent_at INTEGER,
  seen_by_admin INTEGER CHECK(seen_by_admin IN (0,1)),
  legacy_hash TEXT UNIQUE,
  claimed_at INTEGER,
  CHECK(owner_uid IS NOT NULL OR legacy_hash IS NOT NULL)
) STRICT;

CREATE TABLE "chat_messages" (
  id TEXT PRIMARY KEY NOT NULL,
  room_id TEXT NOT NULL REFERENCES chat_rooms(id),
  text TEXT NOT NULL,
  sender_kind TEXT NOT NULL CHECK(sender_kind IN ('installation','admin')),
  sender_uid TEXT,
  sent_at INTEGER,
  legacy_sender TEXT,
  legacy_key TEXT,
  deleted_at INTEGER,
  deleted_by TEXT,
  CHECK((deleted_at IS NULL)=(deleted_by IS NULL)),
  CHECK(legacy_key IS NOT NULL OR (sender_uid IS NOT NULL AND sent_at IS NOT NULL))
) STRICT;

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

CREATE TABLE user_devices (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  installation_id TEXT NOT NULL CHECK (length(installation_id)=36),
  fcm_token TEXT NOT NULL UNIQUE CHECK (length(fcm_token) BETWEEN 1 AND 4096),
  updated_at INTEGER NOT NULL CHECK (updated_at >= 0),
  PRIMARY KEY (user_uid, installation_id),
  UNIQUE (installation_id)
) STRICT;

CREATE TABLE user_identity_audit (
  revision TEXT PRIMARY KEY NOT NULL,
  source_id TEXT NOT NULL,
  target_id TEXT NOT NULL REFERENCES users(id),
  firebase_uid TEXT NOT NULL,
  invitation_id TEXT NOT NULL REFERENCES admin_invitations(id),
  actor_uid TEXT NOT NULL,
  changed_at INTEGER NOT NULL
) STRICT;

CREATE TABLE "user_permissions" (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view','codes:approve','admin_permissions:view','admin_permissions:add',
    'admin_permissions:delete','admin_permissions:invite','dispatch:read',
    'chat:view','chat:view_all','chat:reply','chat:delete'
  )),
  PRIMARY KEY(user_uid,permission)
) STRICT;

create index access_requests_admin_history ON access_requests(COALESCE(created_at, 0) DESC, id DESC);

create index access_requests_history ON access_requests(installation_uid, created_at);

create index access_requests_queue ON access_requests(status, created_at);

create index activation_email_due ON activation_emails(sent_at,next_attempt_at);

create index admin_invitation_pending ON admin_invitations(accepted_at,revoked_at,expires_at);

CREATE INDEX chat_messages_deleted ON chat_messages(deleted_at) WHERE deleted_at IS NOT NULL;

create index chat_messages_room_time ON chat_messages(room_id,sent_at,id);

create index chat_notifications_due ON chat_notifications(next_attempt_at)
WHERE completed_at IS NULL AND attempts<10;

create index chat_operations_rate ON chat_operations(actor_uid,created_at);

create index invitations_user ON admin_invitations(user_id,created_at,id);

create unique index pending_user_email ON users(invited_email) WHERE state='pending';

CREATE TRIGGER access_requests_initial_state
BEFORE INSERT ON access_requests
WHEN NEW.legacy_key IS NULL AND NEW.status <> 'pending'
BEGIN
  SELECT RAISE(ABORT, 'request_must_start_pending');
END;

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

CREATE TRIGGER access_sync_insert AFTER INSERT ON access_requests
WHEN NEW.installation_uid IS NOT NULL BEGIN
  INSERT INTO access_sync_outbox(request_id,owner_id,data)
  VALUES(NEW.id,NEW.installation_uid,json_object(
    'id',NEW.id,'name',NEW.name,'email',NEW.email,'reason',NEW.reason,
    'status',NEW.status,'created_at',NEW.created_at,'reviewed_at',NEW.reviewed_at,
    'decision_reason',NEW.decision_reason,'expires_at',NEW.expires_at,'activated_at',NEW.activated_at));
END;

CREATE TRIGGER access_sync_update AFTER UPDATE ON access_requests
WHEN NEW.installation_uid IS NOT NULL BEGIN
  INSERT INTO access_sync_outbox(request_id,owner_id,data)
  VALUES(NEW.id,NEW.installation_uid,json_object(
    'id',NEW.id,'name',NEW.name,'email',NEW.email,'reason',NEW.reason,
    'status',NEW.status,'created_at',NEW.created_at,'reviewed_at',NEW.reviewed_at,
    'decision_reason',NEW.decision_reason,'expires_at',NEW.expires_at,'activated_at',NEW.activated_at));
END;

CREATE TRIGGER activated_dispatch_permission
AFTER UPDATE OF activated_at ON access_requests
WHEN OLD.activated_at IS NULL AND NEW.activated_at IS NOT NULL
BEGIN
  INSERT INTO user_permissions(user_uid,permission)
  VALUES(NEW.installation_uid,'dispatch:read') ON CONFLICT DO NOTHING;
  UPDATE users SET permissions_revision=lower(hex(randomblob(16)))
  WHERE firebase_uid=NEW.installation_uid AND changes()=1;
END;

CREATE TRIGGER activated_user_chat_access AFTER UPDATE OF state ON users
WHEN OLD.state='pending' AND NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;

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

CREATE TRIGGER active_user_permission BEFORE INSERT ON user_permissions
WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=NEW.user_uid AND state='active')
BEGIN SELECT RAISE(ABORT,'active_user_required'); END;

CREATE TRIGGER admin_request_delete AFTER DELETE ON access_requests BEGIN
  UPDATE admin_request_generation SET revision=revision+1 WHERE id=1;
END;

CREATE TRIGGER admin_request_insert AFTER INSERT ON access_requests BEGIN
  UPDATE admin_request_generation SET revision=revision+1 WHERE id=1;
END;

CREATE TRIGGER admin_request_update AFTER UPDATE ON access_requests BEGIN
  UPDATE admin_request_generation SET revision=revision+1 WHERE id=1;
END;

CREATE TRIGGER chat_import_immutable BEFORE UPDATE ON chat_import_records
WHEN OLD.source_hash<>NEW.source_hash
BEGIN SELECT RAISE(ABORT,'legacy_source_changed'); END;

CREATE TRIGGER chat_message_delete AFTER DELETE ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',OLD.id);
END;

CREATE TRIGGER chat_message_insert AFTER INSERT ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',NEW.id);
END;

CREATE TRIGGER chat_message_update AFTER UPDATE ON chat_messages BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_messages',NEW.id);
END;

create trigger chat_reply_notification AFTER INSERT ON chat_messages
WHEN NEW.sender_kind='admin' AND NEW.legacy_key IS NULL BEGIN
  INSERT INTO chat_notifications(message_id,installation_id,owner_uid)
  SELECT NEW.id,d.installation_id,d.user_uid FROM user_devices d
  JOIN chat_rooms r ON r.owner_uid=d.user_uid WHERE r.id=NEW.room_id;
END;

CREATE TRIGGER chat_room_insert AFTER INSERT ON chat_rooms BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_rooms',NEW.id);
END;

CREATE TRIGGER chat_room_update AFTER UPDATE ON chat_rooms BEGIN
  INSERT INTO chat_sync_outbox(table_name,row_id) VALUES('chat_rooms',NEW.id);
END;

CREATE TRIGGER installation_chat_access AFTER INSERT ON users
WHEN NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;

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

CREATE TRIGGER user_identity_immutable BEFORE UPDATE OF id,firebase_uid,state ON users
WHEN NEW.id<>OLD.id OR (OLD.state='active' AND
  (NEW.state<>'active' OR NEW.firebase_uid IS NOT OLD.firebase_uid))
BEGIN SELECT RAISE(ABORT,'user_identity_immutable'); END;

CREATE TRIGGER user_permissions_keep_prerequisite BEFORE DELETE ON user_permissions
WHEN (OLD.permission='codes:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission='codes:approve'
)) OR (OLD.permission='admin_permissions:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite')
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;

CREATE TRIGGER user_permissions_no_update BEFORE UPDATE ON user_permissions
BEGIN SELECT RAISE(ABORT,'replace_permission_with_delete_insert'); END;

CREATE TRIGGER user_permissions_prerequisite BEFORE INSERT ON user_permissions
WHEN (NEW.permission='codes:approve' AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='codes:view'
)) OR (NEW.permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='admin_permissions:view'
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;
