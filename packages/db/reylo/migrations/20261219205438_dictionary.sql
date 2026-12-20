drop trigger user_permissions_keep_prerequisite;
drop trigger user_permissions_prerequisite;
CREATE TABLE dictionary_operations (
  id TEXT PRIMARY KEY NOT NULL,
  actor_uid TEXT NOT NULL,
  input_hash TEXT NOT NULL,
  result TEXT NOT NULL,
  suggestion_id TEXT,
  revision_id TEXT,
  created_at INTEGER NOT NULL
) STRICT;
CREATE TABLE dictionary_sync_outbox (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  table_name TEXT NOT NULL CHECK(table_name IN ('dictionary_terms','dictionary_suggestions')),
  row_id TEXT NOT NULL
) STRICT;
drop trigger installation_chat_access;
drop trigger activated_user_chat_access;
drop trigger activated_dispatch_permission;
CREATE TABLE new_user_permissions (
  user_uid TEXT NOT NULL REFERENCES users(firebase_uid),
  permission TEXT NOT NULL CHECK (permission IN (
    'codes:view','codes:approve','admin_permissions:view','admin_permissions:add',
    'admin_permissions:delete','admin_permissions:invite','dispatch:read',
    'chat:view','chat:view_all','chat:reply','chat:delete','dictionary:view','dictionary:approve'
  )),
  PRIMARY KEY(user_uid,permission)
) STRICT;
insert into new_user_permissions (rowid, user_uid, permission) select rowid, user_uid, permission from user_permissions;
drop table user_permissions;
alter table new_user_permissions rename to user_permissions;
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
CREATE TRIGGER active_user_permission BEFORE INSERT ON user_permissions
WHEN NOT EXISTS (SELECT 1 FROM users WHERE firebase_uid=NEW.user_uid AND state='active')
BEGIN SELECT RAISE(ABORT,'active_user_required'); END;
CREATE TRIGGER installation_chat_access AFTER INSERT ON users
WHEN NEW.state='active'
BEGIN INSERT INTO user_permissions VALUES(NEW.firebase_uid,'chat:view'); END;
CREATE TRIGGER user_permissions_no_update BEFORE UPDATE ON user_permissions
BEGIN SELECT RAISE(ABORT,'replace_permission_with_delete_insert'); END;
create index dictionary_operations_rate ON dictionary_operations(actor_uid,created_at);
CREATE TRIGGER user_permissions_keep_prerequisite BEFORE DELETE ON user_permissions
WHEN (OLD.permission IN ('codes:view','dictionary:view') AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid
    AND permission=replace(OLD.permission,':view',':approve')
)) OR (OLD.permission='admin_permissions:view' AND EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=OLD.user_uid AND permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite')
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;
CREATE TRIGGER user_permissions_prerequisite BEFORE INSERT ON user_permissions
WHEN (NEW.permission IN ('codes:approve','dictionary:approve') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid
    AND permission=replace(NEW.permission,':approve',':view')
)) OR (NEW.permission IN ('admin_permissions:add','admin_permissions:delete','admin_permissions:invite') AND NOT EXISTS (
  SELECT 1 FROM user_permissions WHERE user_uid=NEW.user_uid AND permission='admin_permissions:view'
))
BEGIN SELECT RAISE(ABORT,'missing_permission_prerequisite'); END;
CREATE TABLE dictionary_revisions (
  id TEXT PRIMARY KEY NOT NULL,
  term_id TEXT NOT NULL REFERENCES dictionary_terms(id) DEFERRABLE INITIALLY DEFERRED,
  name TEXT NOT NULL CHECK(length(trim(name)) BETWEEN 1 AND 200),
  definition TEXT NOT NULL CHECK(length(trim(definition)) BETWEEN 1 AND 4000),
  approved_by TEXT REFERENCES users(firebase_uid),
  published_at INTEGER NOT NULL CHECK(published_at>=0),
  suggestion_id TEXT REFERENCES dictionary_suggestions(id),
  CHECK(suggestion_id IS NULL OR approved_by IS NOT NULL)
) STRICT;
CREATE TABLE dictionary_terms (
  id TEXT PRIMARY KEY NOT NULL CHECK(length(id) BETWEEN 1 AND 200),
  name TEXT NOT NULL CHECK(length(trim(name)) BETWEEN 1 AND 200),
  definition TEXT NOT NULL CHECK(length(trim(definition)) BETWEEN 1 AND 4000),
  current_revision_id TEXT NOT NULL REFERENCES dictionary_revisions(id)
) STRICT;
CREATE TABLE dictionary_suggestions (
  id TEXT PRIMARY KEY NOT NULL,
  owner_id TEXT NOT NULL REFERENCES users(firebase_uid),
  term_id TEXT REFERENCES dictionary_terms(id),
  name TEXT NOT NULL CHECK(length(trim(name)) BETWEEN 1 AND 200),
  definition TEXT NOT NULL CHECK(length(trim(definition)) BETWEEN 1 AND 4000),
  version TEXT NOT NULL,
  updated_at INTEGER NOT NULL CHECK(updated_at>=0),
  status TEXT NOT NULL DEFAULT 'pending' CHECK(status IN ('pending','approved','rejected')),
  decided_by TEXT REFERENCES users(firebase_uid),
  decided_at INTEGER,
  resolution_revision_id TEXT REFERENCES dictionary_revisions(id),
  reason TEXT CHECK(reason IN ('approved','rejected','superseded')),
  CHECK(
    (status='pending' AND decided_by IS NULL AND decided_at IS NULL AND resolution_revision_id IS NULL AND reason IS NULL)
    OR (status='approved' AND decided_by IS NOT NULL AND decided_at IS NOT NULL AND resolution_revision_id IS NOT NULL AND reason='approved')
    OR (status='rejected' AND decided_by IS NOT NULL AND decided_at IS NOT NULL AND
      ((reason='rejected' AND resolution_revision_id IS NULL) OR (reason='superseded' AND resolution_revision_id IS NOT NULL)))
  )
) STRICT;
create unique index dictionary_one_pending ON dictionary_suggestions(owner_id,term_id)
WHERE status='pending' AND term_id IS NOT NULL;
create index dictionary_pending ON dictionary_suggestions(status,id);
create index dictionary_term_history ON dictionary_revisions(term_id,published_at,id);
CREATE TRIGGER dictionary_revision_no_delete BEFORE DELETE ON dictionary_revisions
BEGIN SELECT RAISE(ABORT,'immutable_dictionary_revision'); END;
CREATE TRIGGER dictionary_revision_no_update BEFORE UPDATE ON dictionary_revisions
BEGIN SELECT RAISE(ABORT,'immutable_dictionary_revision'); END;
CREATE TRIGGER dictionary_suggestion_insert_sync AFTER INSERT ON dictionary_suggestions BEGIN
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_suggestions',NEW.id);
END;
CREATE TRIGGER dictionary_suggestion_update BEFORE UPDATE ON dictionary_suggestions
WHEN OLD.status<>'pending' OR NEW.id<>OLD.id OR NEW.owner_id<>OLD.owner_id OR NEW.term_id IS NOT OLD.term_id
BEGIN SELECT RAISE(ABORT,'immutable_dictionary_resolution'); END;
CREATE TRIGGER dictionary_suggestion_update_sync AFTER UPDATE ON dictionary_suggestions BEGIN
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_suggestions',NEW.id);
END;
CREATE TRIGGER dictionary_term_insert BEFORE INSERT ON dictionary_terms
WHEN NOT EXISTS (SELECT 1 FROM dictionary_revisions WHERE id=NEW.current_revision_id
  AND term_id=NEW.id AND name=NEW.name AND definition=NEW.definition)
BEGIN SELECT RAISE(ABORT,'dictionary_snapshot_mismatch'); END;
CREATE TRIGGER dictionary_term_insert_sync AFTER INSERT ON dictionary_terms BEGIN
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_terms',NEW.id);
END;
CREATE TRIGGER dictionary_term_update BEFORE UPDATE ON dictionary_terms
WHEN NEW.id<>OLD.id OR NOT EXISTS (SELECT 1 FROM dictionary_revisions WHERE id=NEW.current_revision_id
  AND term_id=NEW.id AND name=NEW.name AND definition=NEW.definition)
BEGIN SELECT RAISE(ABORT,'dictionary_snapshot_mismatch'); END;
CREATE TRIGGER dictionary_term_update_sync AFTER UPDATE ON dictionary_terms BEGIN
  INSERT INTO dictionary_sync_outbox(table_name,row_id) VALUES('dictionary_terms',NEW.id);
END;

-- Snapshot the verified five-scope legacy-admin policy used by migration 0007.
-- Keep the approved audit identity even though the migration now has a timestamp.
-- This runs once; future users and admin provisioning retain explicit grants.
CREATE TABLE dictionary_admin_bootstrap (
  uid TEXT PRIMARY KEY NOT NULL,
  revision TEXT NOT NULL UNIQUE
) STRICT;

INSERT INTO dictionary_admin_bootstrap
SELECT user_uid,lower(hex(randomblob(16))) FROM user_permissions
JOIN users ON firebase_uid=user_uid AND state='active'
WHERE permission IN (
  'codes:view','codes:approve','admin_permissions:view','admin_permissions:add','admin_permissions:delete'
) AND NOT EXISTS (
  SELECT 1 FROM permission_audit WHERE actor_uid='migration:0013-dictionary' AND target_uid=user_uid
) AND NOT EXISTS (
  SELECT 1 FROM user_permissions AS granted WHERE granted.user_uid=users.firebase_uid
    AND granted.permission IN ('dictionary:view','dictionary:approve')
  GROUP BY granted.user_uid HAVING count(*)=2
)
GROUP BY user_uid HAVING count(*)=5;

INSERT INTO permission_audit(revision,actor_uid,target_uid,previous_permissions,permissions,changed_at)
SELECT revision,'migration:0013-dictionary',uid,
  (SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=uid),
  '[]',unixepoch()*1000 FROM dictionary_admin_bootstrap;

INSERT INTO user_permissions(user_uid,permission)
SELECT uid,'dictionary:view' FROM dictionary_admin_bootstrap WHERE true ON CONFLICT DO NOTHING;

INSERT INTO user_permissions(user_uid,permission)
SELECT uid,'dictionary:approve' FROM dictionary_admin_bootstrap WHERE true ON CONFLICT DO NOTHING;

UPDATE users SET permissions_revision=(
  SELECT revision FROM dictionary_admin_bootstrap WHERE uid=firebase_uid
) WHERE firebase_uid IN (SELECT uid FROM dictionary_admin_bootstrap);

UPDATE permission_audit SET permissions=(
  SELECT json_group_array(permission) FROM user_permissions WHERE user_uid=target_uid
) WHERE revision IN (SELECT revision FROM dictionary_admin_bootstrap);

DROP TABLE dictionary_admin_bootstrap;
